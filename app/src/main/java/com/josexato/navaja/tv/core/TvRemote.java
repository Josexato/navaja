package com.josexato.navaja.tv.core;

import java.io.IOException;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.security.GeneralSecurityException;
import java.security.cert.CertificateException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SSLSocket;

/**
 * El control remoto de un Android TV ya emparejado (puerto 6466): manda teclas y texto, y escucha lo que el televisor
 * avisa (si está encendido, el volumen, si hay un campo de texto en pantalla).
 *
 * <p>{@link #connect} bloquea hasta que el televisor está listo: hay que llamarlo fuera del hilo de la pantalla. Las
 * órdenes ({@link #key}, {@link #text}) vuelven al instante y salen en orden por un hilo propio. Los avisos del
 * {@link Listener} llegan desde el hilo que lee: quien los reciba tiene que pasarlos al hilo de la pantalla.
 */
public final class TvRemote {

    public static final int PORT = 6466;

    /** Lo que este control sabe hacer; el televisor contesta con lo que él admite y se usa lo que tienen en común. */
    static final int PING = 1, KEY = 2, IME = 4, POWER = 32, VOLUME = 64, APP_LINK = 512;
    /** El televisor pregunta cada 5 segundos si seguimos ahí. Si pasa este tiempo sin oírlo, la conexión se cayó. */
    static final int SILENCE_MS = 16_000;
    private static final int START_MS = 10_000;

    public interface Listener {
        /** Se perdió la conexión sin que nadie la cerrara. */
        void onLost(TvException why);

        /** El televisor avisó de un campo de texto, o de que cambió lo que tiene escrito. */
        void onField(Field field);

        void onVolume(int level, int max, boolean muted);

        void onPower(boolean on);
    }

    /** Lo que el televisor contó del campo de texto que tiene en pantalla. */
    public static final class Field {
        /** La app que está al frente en el televisor (su nombre de paquete); vacío si no lo dijo. */
        public final String app;
        /** Lo que hay escrito en el campo, según el televisor. */
        public final String value;

        Field(String app, String value) {
            this.app = app;
            this.value = value;
        }
    }

    private final SSLSocket socket;
    private final Listener listener;
    private final String pin;
    private final ExecutorService sender = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tv-envio");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile int features = PING | KEY | IME | POWER | VOLUME | APP_LINK;
    private volatile int imeCounter, fieldCounter;
    private volatile boolean hasImeCounter, hasFieldCounter, fieldSeen;
    private volatile String app = "", model = "", vendor = "";

    private TvRemote(SSLSocket socket, Listener listener, String pin) {
        this.socket = socket;
        this.listener = listener;
        this.pin = pin;
    }

    /**
     * Se conecta a un televisor emparejado y espera a que esté listo.
     *
     * @param pin la huella del certificado del televisor guardada de la vez anterior; vacía la primera vez, y
     *            entonces se acepta el que presente (ver {@link #pin})
     */
    public static TvRemote connect(TvIdentity identity, String host, int port, String pin, Listener listener) throws TvException {
        TvTls.Pin trust = new TvTls.Pin(pin);
        SSLSocket socket;
        try {
            socket = TvTls.open(identity, host, port, trust, START_MS);
        } catch (IOException | GeneralSecurityException e) {
            if (trust.mismatch) {
                throw new TvException("El televisor se presentó con otro certificado que el de la última vez. Si se lo "
                        + "restableció de fábrica, hay que emparejarlo de nuevo.", true);
            }
            if (e instanceof javax.net.ssl.SSLException) {
                throw new TvException("El televisor no aceptó a este teléfono. Hay que emparejarlo.", true);
            }
            throw new TvException("No se pudo llegar al televisor. Revisar que esté encendido y en la misma red Wi‑Fi.");
        }
        TvRemote r;
        try {
            r = new TvRemote(socket, listener, TvTls.fingerprint(trust.seen));
        } catch (CertificateException e) {
            throw new TvException("No se pudo leer el certificado del televisor.");
        }
        try {
            // El saludo: el televisor dice qué admite, pregunta qué se va a usar y avisa que ya se puede empezar.
            boolean configured = false, active = false;
            long deadline = System.nanoTime() + START_MS * 1_000_000L;
            while (true) {
                Wire.Message m;
                try {
                    m = Wire.receive(socket.getInputStream());
                } catch (SocketTimeoutException e) {
                    if (configured && active) break; // hay televisores que no mandan el último aviso
                    throw e;
                }
                configured |= m.has(1);
                active |= m.has(2);
                boolean started = m.has(40);
                r.handle(m);
                if (started || (configured && active && System.nanoTime() > deadline)) break;
                if (System.nanoTime() > deadline) throw new SocketTimeoutException();
            }
            if (!configured) throw new IOException("sin saludo");
            socket.setSoTimeout(SILENCE_MS);
        } catch (IOException e) {
            r.shut();
            // Un televisor que no reconoce el certificado del teléfono corta acá, antes de saludar.
            throw new TvException("El televisor cerró la conexión antes de empezar. Si es la primera vez, o se borraron "
                    + "sus datos, hay que emparejarlo.", true);
        }
        Thread reader = new Thread(r::read, "tv-lectura");
        reader.setDaemon(true);
        reader.start();
        return r;
    }

    /** La huella del certificado con que se presentó el televisor: se guarda para exigir el mismo la próxima vez. */
    public String pin() {
        return pin;
    }

    /** Marca y modelo, como los informa el televisor; puede venir vacío. */
    public String model() {
        return (vendor + " " + model).trim();
    }

    /** Si el televisor avisó, en esta conexión, de algún campo de texto donde escribir. */
    public boolean fieldSeen() {
        return fieldSeen;
    }

    public boolean canType() {
        return (features & IME) != 0;
    }

    // ------------------------------------------------------------------ órdenes

    /** Un toque de tecla (ver {@link TvKeys}). */
    public void key(int code) {
        key(code, TvKeys.PRESS);
    }

    public void key(int code, int press) {
        send(new Wire.Writer().msg(10, new Wire.Writer().num(1, code).num(2, press)));
    }

    /** Agrega texto donde está el cursor del televisor. No hace nada con un texto vacío. */
    public void text(String text) {
        if (text == null || text.isEmpty()) return;
        // La posición del cursor después de escribir se cuenta como lo hace Android: en unidades de 16 bits.
        Wire.Writer value = new Wire.Writer().num(1, text.length()).num(2, text.length()).text(3, text);
        Wire.Writer edit = new Wire.Writer().num(1, 1).msg(2, value);
        send(new Wire.Writer().msg(21, new Wire.Writer().num(1, imeCounter).num(2, fieldCounter).msg(3, edit)));
    }

    /** Lleva al televisor un cambio hecho en la caja de texto del teléfono. */
    public void edit(TvText.Edit edit) {
        for (int i = 0; i < edit.deletes; i++) key(TvKeys.DELETE);
        text(edit.insert);
    }

    /** Abre en el televisor el enlace de una app (por ejemplo, el de un video). */
    public void launch(String link) {
        send(new Wire.Writer().msg(90, new Wire.Writer().text(1, link)));
    }

    public void close() {
        if (closed.compareAndSet(false, true)) shut();
    }

    private void shut() {
        closed.set(true);
        sender.shutdownNow();
        try {
            socket.close();
        } catch (IOException ignored) {
            // no hay nada más que hacer con una conexión que ya no sirve
        }
    }

    private void send(Wire.Writer message) {
        if (closed.get()) return;
        try {
            sender.execute(() -> write(message));
        } catch (RejectedExecutionException ignored) {
            // se cerró mientras tanto
        }
    }

    private void write(Wire.Writer message) {
        try {
            OutputStream out = socket.getOutputStream();
            synchronized (this) {
                Wire.send(out, message);
            }
        } catch (IOException e) {
            lost("Se perdió la conexión con el televisor.");
        }
    }

    private void lost(String why) {
        if (closed.compareAndSet(false, true)) {
            shut();
            listener.onLost(new TvException(why));
        }
    }

    // ------------------------------------------------------------------ lo que dice el televisor

    private void read() {
        try {
            while (!closed.get()) handle(Wire.receive(socket.getInputStream()));
        } catch (SocketTimeoutException e) {
            lost("El televisor dejó de responder.");
        } catch (IOException e) {
            lost("Se perdió la conexión con el televisor.");
        }
    }

    private void handle(Wire.Message m) throws IOException {
        if (m.has(1)) { // qué admite el televisor: se le contesta con lo que se va a usar
            Wire.Message configure = m.msg(1), info = configure.msg(2);
            model = info.text(1);
            vendor = info.text(2);
            features &= configure.integer(1);
            Wire.Writer me = new Wire.Writer().num(3, 1).text(4, "1").text(5, "atvremote").text(6, "1.0.0");
            reply(new Wire.Writer().msg(1, new Wire.Writer().num(1, features).msg(2, me)));
        } else if (m.has(2)) {
            reply(new Wire.Writer().msg(2, new Wire.Writer().num(1, features)));
        } else if (m.has(8)) { // «¿sigues ahí?»
            reply(new Wire.Writer().msg(9, new Wire.Writer().num(1, m.msg(8).integer(1))));
        } else if (m.has(20)) { // cambió lo que hay al frente o el campo de texto
            Wire.Message inject = m.msg(20), status = inject.msg(2);
            app = inject.msg(1).text(12);
            imeCounter = inject.msg(1).integer(1);
            fieldCounter = status.integer(1);
            hasImeCounter = imeCounter != 0;
            hasFieldCounter = fieldCounter != 0;
            if (inject.has(2)) field(status.text(2));
        } else if (m.has(22)) { // el televisor abrió su teclado
            Wire.Message show = m.msg(22);
            if (show.has(2)) {
                fieldCounter = show.msg(2).integer(1);
                hasFieldCounter = true;
                field(show.msg(2).text(2));
            }
        } else if (m.has(21)) {
            Wire.Message batch = m.msg(21);
            if (!hasImeCounter) imeCounter = batch.integer(1);
            if (!hasFieldCounter) fieldCounter = batch.integer(2);
        } else if (m.has(50)) {
            Wire.Message v = m.msg(50);
            listener.onVolume(v.integer(7), v.integer(6), v.num(8, 0) != 0);
        } else if (m.has(40)) {
            listener.onPower(m.msg(40).num(1, 0) != 0);
        }
        // Lo demás (errores, voz, mensajes que este control no usa) se deja pasar.
    }

    private void field(String value) {
        fieldSeen = true;
        listener.onField(new Field(app, value));
    }

    /** Las respuestas del saludo y del «¿sigues ahí?» salen por la misma cola que las órdenes, para no mezclarse. */
    private void reply(Wire.Writer message) {
        send(message);
    }
}
