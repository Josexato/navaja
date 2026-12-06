package com.josexato.navaja.tv.core;

import java.io.Closeable;
import java.io.IOException;
import java.math.BigInteger;
import java.net.SocketTimeoutException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;

import javax.net.ssl.SSLSocket;

/**
 * El emparejamiento con un Android TV (puerto 6467). El teléfono se presenta, el televisor muestra un código de seis
 * caracteres en pantalla, y el teléfono le devuelve un número calculado con ese código y los certificados de los dos.
 * Así el televisor sabe que quien pide el control está viendo su pantalla, y el teléfono sabe que habla con ese
 * televisor y no con otro equipo de la red.
 *
 * <p>Uso: {@link #start} (el televisor muestra el código) y después {@link #finish} con lo que escribió la persona.
 */
public final class TvPairing implements Closeable {

    public static final int PORT = 6467;
    private static final int TIMEOUT_MS = 10_000;
    private static final int STATUS_OK = 200, STATUS_BAD_SECRET = 402;
    private static final int HEXADECIMAL = 3, ROLE_INPUT = 1, CODE_LENGTH = 6;

    private final TvIdentity identity;
    private final SSLSocket socket;
    private final X509Certificate server;
    /** El nombre con que el televisor se presentó; puede venir vacío. */
    public String serverName = "";

    private TvPairing(TvIdentity identity, SSLSocket socket, X509Certificate server) {
        this.identity = identity;
        this.socket = socket;
        this.server = server;
    }

    private static Wire.Writer outer() {
        return new Wire.Writer().num(1, 2).num(2, STATUS_OK);
    }

    /**
     * Empieza a emparejar. Cuando vuelve, el televisor está mostrando el código.
     *
     * @param clientName el nombre con que este teléfono aparece en el televisor
     */
    public static TvPairing start(TvIdentity identity, String host, int port, String clientName) throws TvException {
        TvTls.Pin pin = new TvTls.Pin(null);
        SSLSocket socket;
        try {
            socket = TvTls.open(identity, host, port, pin, TIMEOUT_MS);
        } catch (IOException | GeneralSecurityException e) {
            throw new TvException("No se pudo llegar al televisor. Revisar que esté encendido y en la misma red Wi‑Fi.");
        }
        TvPairing p = new TvPairing(identity, socket, pin.seen);
        try {
            if (!(p.server.getPublicKey() instanceof RSAPublicKey)) {
                throw new TvException("Ese equipo no usa el emparejamiento de Android TV.");
            }
            Wire.send(socket.getOutputStream(), outer().msg(10, new Wire.Writer().text(1, "atvremote").text(2, clientName)));
            Wire.Writer encoding = new Wire.Writer().num(1, HEXADECIMAL).num(2, CODE_LENGTH);
            while (true) {
                Wire.Message m = p.receive();
                if (m.has(11)) { // se presentó: se le dice cómo se quiere el código
                    p.serverName = m.msg(11).text(1);
                    Wire.send(socket.getOutputStream(), outer().msg(20, new Wire.Writer().msg(1, encoding).num(3, ROLE_INPUT)));
                } else if (m.has(20)) { // dijo qué admite: se confirma
                    Wire.send(socket.getOutputStream(), outer().msg(30, new Wire.Writer().msg(1, encoding).num(2, ROLE_INPUT)));
                } else if (m.has(31)) { // de acuerdo: ya está mostrando el código
                    socket.setSoTimeout(0);
                    return p;
                } else {
                    throw new TvException("El televisor respondió algo inesperado al emparejar.");
                }
            }
        } catch (TvException e) {
            p.close();
            throw e;
        } catch (IOException e) {
            p.close();
            throw new TvException("El televisor no respondió al pedido de emparejar.");
        }
    }

    private Wire.Message receive() throws IOException, TvException {
        Wire.Message m = Wire.receive(socket.getInputStream());
        long status = m.num(2, 0);
        if (status == STATUS_BAD_SECRET) throw new TvException("El televisor no aceptó el código.");
        if (status != STATUS_OK) throw new TvException("El televisor rechazó el emparejamiento (estado " + status + ").");
        return m;
    }

    /** Lo que se le manda al televisor para probar que se vio su código. */
    static byte[] secret(X509Certificate client, X509Certificate server, String code) throws TvException {
        String c = code == null ? "" : code.trim();
        if (!c.matches("[0-9a-fA-F]{6}")) throw new TvException("El código tiene seis caracteres: cifras y letras de la A a la F.");
        try {
            MessageDigest h = MessageDigest.getInstance("SHA-256");
            for (X509Certificate cert : new X509Certificate[]{client, server}) {
                RSAPublicKey k = (RSAPublicKey) cert.getPublicKey();
                h.update(unsigned(k.getModulus()));
                h.update(unsigned(k.getPublicExponent()));
            }
            h.update(new byte[]{(byte) Integer.parseInt(c.substring(2, 4), 16), (byte) Integer.parseInt(c.substring(4, 6), 16)});
            byte[] secret = h.digest();
            // Los dos primeros caracteres del código son una comprobación: si no dan, se escribió mal.
            if ((secret[0] & 0xFF) != Integer.parseInt(c.substring(0, 2), 16)) {
                throw new TvException("Ese no es el código que muestra el televisor. Revisarlo y escribirlo de nuevo.");
            }
            return secret;
        } catch (GeneralSecurityException | ClassCastException e) {
            throw new TvException("No se pudo calcular la respuesta para el televisor.");
        }
    }

    /** El número sin el byte de signo que agrega Java. */
    private static byte[] unsigned(BigInteger n) {
        byte[] b = n.toByteArray();
        if (b.length > 1 && b[0] == 0) {
            byte[] trimmed = new byte[b.length - 1];
            System.arraycopy(b, 1, trimmed, 0, trimmed.length);
            return trimmed;
        }
        return b;
    }

    /**
     * Termina de emparejar con el código que la persona leyó en el televisor. Si el código está mal escrito, lo dice
     * y se puede volver a intentar con el mismo emparejamiento; si el televisor lo rechaza, hay que empezar de nuevo.
     */
    public void finish(String code) throws TvException {
        byte[] secret = secret(identity.certificate, server, code); // un código mal escrito no llega al televisor
        try {
            socket.setSoTimeout(TIMEOUT_MS);
            Wire.send(socket.getOutputStream(), outer().msg(40, new Wire.Writer().bytes(1, secret)));
            Wire.Message m = receive();
            if (!m.has(41)) throw new TvException("El televisor respondió algo inesperado al código.");
        } catch (SocketTimeoutException e) {
            close();
            throw new TvException("El televisor no respondió al código. Empezar de nuevo.");
        } catch (IOException e) {
            close();
            throw new TvException("El televisor cerró el emparejamiento (pasa si se tarda en escribir el código). Empezar de nuevo.");
        } catch (TvException e) {
            close();
            throw e;
        }
        close();
    }

    /** Si el emparejamiento sigue en pie; si no, hay que pedirle otro código al televisor. */
    public boolean open() {
        return !socket.isClosed();
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // no hay nada más que hacer con una conexión que ya no sirve
        }
    }
}
