package com.josexato.navaja.tv.core;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Un televisor de mentira para las pruebas: habla TLS de verdad en esta misma máquina y se comporta como uno real
 * en lo que el control usa. Empareja con un código en pantalla, recuerda qué teléfonos emparejó, saluda, pregunta
 * «¿sigues ahí?», recibe teclas y lleva un campo de texto donde se escribe y se borra.
 */
final class FakeTv implements Closeable {

    final TvIdentity identity;
    /** El código que este televisor «muestra en pantalla». */
    String code = "";
    /** Los teléfonos emparejados, por la huella de su certificado. */
    final List<String> paired = new CopyOnWriteArrayList<>();
    final List<Integer> keys = Collections.synchronizedList(new ArrayList<>());
    final List<String> links = new CopyOnWriteArrayList<>();
    final StringBuilder field = new StringBuilder();
    volatile String clientName = "";
    volatile int clientFeatures = -1;
    volatile int pings, pongs;
    /** Lo que este televisor dice que admite. */
    volatile int features = 1 | 2 | 4 | 32 | 64 | 512;
    volatile boolean sendStart = true, announceField = true, silent;
    volatile int pingEveryMs = 200;

    private final SSLServerSocket pairing, remote;
    private volatile boolean closed;
    private final List<SSLSocket> open = new CopyOnWriteArrayList<>();

    FakeTv() throws Exception {
        identity = TvIdentity.create("tele de mentira");
        SSLContext context = SSLContext.getInstance("TLS");
        // Como un televisor real: pide el certificado del teléfono y lo acepta sin más; quién es se decide después.
        context.init(identity.keyManagers(), new TrustManager[]{new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) { }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) { }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }}, null);
        pairing = (SSLServerSocket) context.getServerSocketFactory().createServerSocket(0, 5, InetAddress.getLoopbackAddress());
        remote = (SSLServerSocket) context.getServerSocketFactory().createServerSocket(0, 5, InetAddress.getLoopbackAddress());
        pairing.setNeedClientAuth(true);
        remote.setNeedClientAuth(true);
        serve(pairing, true);
        serve(remote, false);
    }

    int pairingPort() { return pairing.getLocalPort(); }

    int remotePort() { return remote.getLocalPort(); }

    String fingerprint() throws Exception { return TvTls.fingerprint(identity.certificate); }

    private void serve(SSLServerSocket server, boolean isPairing) {
        Thread t = new Thread(() -> {
            while (!closed) {
                try {
                    SSLSocket s = (SSLSocket) server.accept();
                    open.add(s);
                    Thread c = new Thread(() -> {
                        try {
                            s.startHandshake();
                            X509Certificate client = (X509Certificate) s.getSession().getPeerCertificates()[0];
                            if (isPairing) pair(s, client); else control(s, client);
                        } catch (Exception ignored) {
                            // el teléfono cortó, o la prueba terminó
                        } finally {
                            close(s);
                        }
                    });
                    c.setDaemon(true);
                    c.start();
                } catch (IOException e) {
                    return;
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private static Wire.Writer outer(int status) {
        return new Wire.Writer().num(1, 2).num(2, status);
    }

    private void pair(SSLSocket s, X509Certificate client) throws Exception {
        OutputStream out = s.getOutputStream();
        while (true) {
            Wire.Message m = Wire.receive(s.getInputStream());
            if (m.has(10)) {
                if (!"atvremote".equals(m.msg(10).text(1))) {
                    Wire.send(out, outer(400));
                    return;
                }
                clientName = m.msg(10).text(2);
                Wire.send(out, outer(200).msg(11, new Wire.Writer().text(1, "Tele de mentira")));
            } else if (m.has(20)) {
                Wire.Writer hex = new Wire.Writer().num(1, 3).num(2, 6);
                Wire.send(out, outer(200).msg(20, new Wire.Writer().msg(1, hex).msg(2, hex).num(3, 2)));
            } else if (m.has(30)) {
                code = codeFor(client);
                Wire.send(out, outer(200).msg(31, new Wire.Writer()));
            } else if (m.has(40)) {
                byte[] expected = TvPairing.secret(client, identity.certificate, code);
                if (java.util.Arrays.equals(expected, m.msg(40).bytes(1))) {
                    paired.add(TvTls.fingerprint(client));
                    Wire.send(out, outer(200).msg(41, new Wire.Writer().bytes(1, expected)));
                } else {
                    Wire.send(out, outer(402));
                }
                return;
            }
        }
    }

    /** Un código válido para este par de certificados: sus dos primeros caracteres son la comprobación. */
    String codeFor(X509Certificate client) throws Exception {
        for (int n = 0; n < 65536; n++) {
            String tail = String.format("%04X", n);
            for (int first = 0; first < 256; first++) {
                String candidate = String.format("%02X", first) + tail;
                try {
                    TvPairing.secret(client, identity.certificate, candidate);
                    return candidate;
                } catch (TvException e) {
                    // esa comprobación no da: se prueba la siguiente
                }
            }
        }
        throw new IllegalStateException();
    }

    private void control(SSLSocket s, X509Certificate client) throws Exception {
        if (!paired.contains(TvTls.fingerprint(client))) return; // no lo conoce: corta, como el real
        OutputStream out = s.getOutputStream();
        Wire.Writer info = new Wire.Writer().text(1, "Mi Box").text(2, "Xiaomi").num(3, 1).text(4, "12").text(5, "com.google.android.tv.remote.service").text(6, "5.2");
        send(out, new Wire.Writer().msg(1, new Wire.Writer().num(1, features).msg(2, info)));
        Thread pinger = null;
        while (true) {
            Wire.Message m = Wire.receive(s.getInputStream());
            if (m.has(1)) {
                clientFeatures = m.msg(1).integer(1);
                send(out, new Wire.Writer().msg(2, new Wire.Writer().num(1, features)));
            } else if (m.has(2)) {
                if (sendStart) send(out, new Wire.Writer().msg(40, new Wire.Writer().num(1, 1)));
                send(out, new Wire.Writer().msg(50, new Wire.Writer().num(6, 15).num(7, 6).num(8, 0)));
                if (announceField) announce(out);
                pinger = new Thread(() -> {
                    try {
                        for (int n = 1; !closed && !s.isClosed(); n++) {
                            Thread.sleep(pingEveryMs);
                            if (silent) continue;
                            pings++;
                            send(out, new Wire.Writer().msg(8, new Wire.Writer().num(1, n)));
                        }
                    } catch (Exception ignored) {
                        // se cerró
                    }
                });
                pinger.setDaemon(true);
                pinger.start();
            } else if (m.has(9)) {
                pongs++;
            } else if (m.has(10)) {
                int key = m.msg(10).integer(1);
                keys.add(key);
                synchronized (field) {
                    if (key == TvKeys.DELETE && field.length() > 0) {
                        field.setLength(field.offsetByCodePoints(field.length(), -1));
                    } else if (key >= TvKeys.DIGIT_0 && key <= TvKeys.DIGIT_0 + 9) {
                        field.append((char) ('0' + key - TvKeys.DIGIT_0));
                    }
                }
            } else if (m.has(21)) {
                Wire.Message batch = m.msg(21);
                if (batch.integer(1) != 7 || batch.integer(2) != 3) continue; // contadores de otro campo: se ignora
                synchronized (field) {
                    for (Wire.Message edit : batch.msgs(3)) field.append(edit.msg(2).text(3));
                }
            } else if (m.has(90)) {
                links.add(m.msg(90).text(1));
            }
        }
    }

    /** Avisa del campo de texto que hay en pantalla, con sus contadores. */
    private void announce(OutputStream out) throws IOException {
        Wire.Writer appInfo = new Wire.Writer().num(1, 7).text(12, "com.google.android.youtube.tv");
        Wire.Writer status = new Wire.Writer().num(1, 3).text(2, "").num(3, 0).num(4, 0);
        send(out, new Wire.Writer().msg(20, new Wire.Writer().msg(1, appInfo).msg(2, status)));
    }

    private synchronized void send(OutputStream out, Wire.Writer m) throws IOException {
        Wire.send(out, m);
    }

    String text() {
        synchronized (field) {
            return field.toString();
        }
    }

    /** Corta todas las conexiones abiertas, como cuando se cae el Wi‑Fi. */
    void drop() {
        for (SSLSocket s : open) close(s);
    }

    private void close(SSLSocket s) {
        open.remove(s);
        try {
            s.close();
        } catch (IOException ignored) {
            // ya estaba cerrada
        }
    }

    @Override
    public void close() throws IOException {
        closed = true;
        drop();
        pairing.close();
        remote.close();
    }
}
