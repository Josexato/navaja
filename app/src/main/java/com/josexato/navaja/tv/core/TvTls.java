package com.josexato.navaja.tv.core;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Locale;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * La conexión cifrada con el televisor. El televisor no tiene un certificado emitido por nadie: se presenta con uno
 * propio, así que no se lo puede comprobar como a un sitio web. Lo que se hace es:
 *
 * <ul>
 * <li>al emparejar, se acepta el que presente, y el código que muestra en pantalla prueba que es ese televisor (el
 *     código se calcula con su certificado y el del teléfono);</li>
 * <li>después, se recuerda su huella y no se acepta otro.</li>
 * </ul>
 */
final class TvTls {

    static final int CONNECT_MS = 5000;

    private TvTls() { }

    /** Comprueba el certificado del televisor contra la huella guardada, o lo anota si todavía no hay ninguna. */
    static final class Pin implements X509TrustManager {
        private final String expected;
        volatile X509Certificate seen;
        volatile boolean mismatch;

        Pin(String expected) {
            this.expected = expected == null ? "" : expected;
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            if (chain == null || chain.length == 0) throw new CertificateException("el televisor no presentó certificado");
            seen = chain[0];
            if (!expected.isEmpty() && !expected.equals(fingerprint(chain[0]))) {
                mismatch = true;
                throw new CertificateException("el televisor presentó otro certificado");
            }
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException("no se aceptan clientes");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    /** La huella SHA-256 de un certificado, en hexadecimal. */
    static String fingerprint(X509Certificate c) throws CertificateException {
        try {
            StringBuilder sb = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(c.getEncoded())) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString();
        } catch (GeneralSecurityException e) {
            throw new CertificateException(e);
        }
    }

    static SSLSocket open(TvIdentity identity, String host, int port, Pin pin, int readTimeoutMs) throws IOException, GeneralSecurityException {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(identity.keyManagers(), new TrustManager[]{pin}, null);
        Socket plain = new Socket();
        try {
            plain.connect(new InetSocketAddress(host, port), CONNECT_MS);
            plain.setTcpNoDelay(true); // cada tecla sale al instante
            SSLSocket s = (SSLSocket) context.getSocketFactory().createSocket(plain, host, port, true);
            s.setSoTimeout(readTimeoutMs);
            s.startHandshake();
            return s;
        } catch (IOException | RuntimeException e) {
            try {
                plain.close();
            } catch (IOException ignored) {
                // ya se va a informar el primer error
            }
            throw e;
        }
    }
}
