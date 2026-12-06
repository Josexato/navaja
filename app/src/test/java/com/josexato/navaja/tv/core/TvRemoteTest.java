package com.josexato.navaja.tv.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/** El control remoto contra un televisor de mentira que habla TLS de verdad en esta máquina. */
public class TvRemoteTest {

    private static TvIdentity phone;
    private FakeTv tv;
    private final List<String> events = new CopyOnWriteArrayList<>();
    private final TvRemote.Listener listener = new TvRemote.Listener() {
        @Override public void onLost(TvException why) { events.add("perdido: " + why.getMessage()); }
        @Override public void onField(TvRemote.Field f) { events.add("campo: " + f.app + " «" + f.value + "»"); }
        @Override public void onVolume(int level, int max, boolean muted) { events.add("volumen " + level + "/" + max); }
        @Override public void onPower(boolean on) { events.add("encendido " + on); }
    };

    @BeforeClass
    public static void identity() throws Exception {
        phone = TvIdentity.create("Navaja");
    }

    @Before
    public void start() throws Exception {
        tv = new FakeTv();
    }

    @After
    public void stop() throws Exception {
        tv.close();
    }

    private static void until(String what, Callable<Boolean> ok) throws Exception {
        for (int i = 0; i < 300; i++) {
            if (ok.call()) return;
            Thread.sleep(10);
        }
        fail("no pasó a tiempo: " + what);
    }

    private static String message(Callable<?> c) throws Exception {
        try {
            c.call();
        } catch (TvException e) {
            return e.getMessage();
        }
        fail("se esperaba un error");
        return null;
    }

    private void pair() throws Exception {
        TvPairing p = TvPairing.start(phone, "127.0.0.1", tv.pairingPort(), "Navaja de prueba");
        p.finish(tv.code);
    }

    private TvRemote connect() throws Exception {
        return TvRemote.connect(phone, "127.0.0.1", tv.remotePort(), "", listener);
    }

    // ------------------------------------------------------------------ identidad y mensajes

    @Test
    public void theCertificateIsRealAndSurvivesBeingSaved() throws Exception {
        phone.certificate.verify(phone.certificate.getPublicKey()); // firmado por su propia llave
        phone.certificate.checkValidity();
        assertEquals("CN=Navaja", phone.certificate.getSubjectX500Principal().getName());
        assertEquals(3, phone.certificate.getVersion());
        TvIdentity again = TvIdentity.load(phone.export());
        assertEquals(phone.certificate, again.certificate);
        assertArrayEquals(phone.key.getEncoded(), again.key.getEncoded());
        assertNotEquals(phone.certificate, TvIdentity.create("Navaja").certificate); // cada teléfono, la suya
        try {
            TvIdentity.load(new byte[]{0, 0, 0, 9, 1});
            fail();
        } catch (java.security.GeneralSecurityException expected) {
            // una identidad dañada no se carga a medias
        }
    }

    @Test
    public void messagesRoundTrip() throws Exception {
        Wire.Writer w = new Wire.Writer().num(1, 300).text(2, "señal ñ 😀").msg(3, new Wire.Writer().num(1, -1)).msg(4, new Wire.Writer())
                .msg(5, new Wire.Writer().num(1, 1)).msg(5, new Wire.Writer().num(1, 2));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Wire.send(out, w);
        Wire.send(out, new Wire.Writer().num(9, 1));
        ByteArrayInputStream in = new ByteArrayInputStream(out.toByteArray());
        Wire.Message m = Wire.receive(in);
        assertEquals(300, m.integer(1));
        assertEquals("señal ñ 😀", m.text(2));
        assertEquals(-1, m.msg(3).integer(1));
        assertTrue(m.has(4));            // un mensaje vacío igual cuenta como presente
        assertFalse(m.has(6));
        assertEquals(2, m.msgs(5).size());
        assertEquals(1, Wire.receive(in).integer(9));
        try {
            Wire.receive(in);
            fail();
        } catch (java.io.EOFException expected) {
            // se acabó
        }
        try {
            Wire.receive(new ByteArrayInputStream(new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0x7F}));
            fail();
        } catch (java.io.IOException expected) {
            // no reserva 256 MB porque alguien lo pida
        }
    }

    // ------------------------------------------------------------------ emparejar

    @Test
    public void pairsWithTheCodeOnTheScreen() throws Exception {
        TvPairing p = TvPairing.start(phone, "127.0.0.1", tv.pairingPort(), "Navaja de prueba");
        assertEquals("Tele de mentira", p.serverName);
        assertEquals("Navaja de prueba", tv.clientName);
        assertEquals(6, tv.code.length());
        // Un código mal escrito se detecta en el teléfono y se puede corregir sin empezar de nuevo.
        String wrong = (tv.code.charAt(0) == '0' ? "1" : "0") + tv.code.substring(1);
        assertTrue(message(() -> { p.finish(wrong); return null; }).startsWith("Ese no es el código"));
        assertTrue(message(() -> { p.finish("12345"); return null; }).startsWith("El código tiene seis"));
        assertTrue(tv.paired.isEmpty());
        p.finish(" " + tv.code.toLowerCase() + " ");
        assertEquals(Arrays.asList(TvTls.fingerprint(phone.certificate)), tv.paired);
    }

    @Test
    public void aTvThatIsOffIsExplained() throws Exception {
        int port = tv.pairingPort();
        tv.close();
        assertTrue(message(() -> TvPairing.start(phone, "127.0.0.1", port, "x")).startsWith("No se pudo llegar"));
    }

    // ------------------------------------------------------------------ controlar

    @Test
    public void anUnpairedPhoneIsToldToPair() throws Exception {
        try {
            connect();
            fail();
        } catch (TvException e) {
            assertTrue(e.needsPairing);
        }
    }

    @Test
    public void connectsAndSendsKeys() throws Exception {
        pair();
        TvRemote r = connect();
        assertEquals(tv.fingerprint(), r.pin());
        assertEquals("Xiaomi Mi Box", r.model());
        assertEquals(tv.features, tv.clientFeatures);
        assertTrue(events.contains("encendido true"));
        r.key(TvKeys.HOME);
        r.key(TvKeys.UP);
        r.key(TvKeys.OK);
        r.key(TvKeys.digit(4));
        r.key(TvKeys.digit(0));
        r.launch("https://www.youtube.com");
        until("llegan las teclas", () -> tv.keys.size() == 5 && tv.links.size() == 1);
        assertEquals(Arrays.asList(3, 19, 23, 11, 7), new ArrayList<>(tv.keys));
        assertEquals("40", tv.text());
        until("llega el volumen", () -> events.contains("volumen 6/15"));
        r.close();
        Thread.sleep(100);
        for (String e : events) assertFalse(e, e.startsWith("perdido")); // cerrar a propósito no es perder la conexión
    }

    @Test
    public void usesOnlyWhatTheTvSupports() throws Exception {
        pair();
        tv.features = 1 | 2; // un televisor que no admite escribir
        TvRemote r = connect();
        assertEquals(3, tv.clientFeatures);
        assertFalse(r.canType());
        r.close();
    }

    @Test
    public void typesTextAsThePersonEdits() throws Exception {
        pair();
        TvRemote r = connect();
        until("el televisor avisa del campo", r::fieldSeen);
        assertTrue(events.contains("campo: com.google.android.youtube.tv «»"));
        String[] typed = {"", "c", "ca", "can", "canc", "cancio", "canción", "canción de", "canción del año 😀", "canción del año", ""};
        for (int i = 1; i < typed.length; i++) {
            r.edit(TvText.diff(typed[i - 1], typed[i]));
            final String want = typed[i];
            until("queda «" + want + "»", () -> tv.text().equals(want));
        }
        r.text("https://youtu.be/dQw4w9WgXcQ?t=42&x=ñ"); // pegar una dirección entera
        until("llega el texto pegado", () -> tv.text().equals("https://youtu.be/dQw4w9WgXcQ?t=42&x=ñ"));
        r.text("");                                       // nada que mandar: no manda nada
        r.close();
    }

    @Test
    public void staysConnectedByAnsweringPings() throws Exception {
        pair();
        TvRemote r = connect();
        until("contesta los «¿sigues ahí?»", () -> tv.pongs >= 3);
        assertTrue(events.toString(), events.stream().noneMatch(e -> e.startsWith("perdido")));
        r.close();
    }

    @Test
    public void aDroppedConnectionIsReportedOnceAndCanReconnect() throws Exception {
        pair();
        TvRemote r = connect();
        tv.drop();
        until("avisa que se perdió", () -> events.stream().anyMatch(e -> e.startsWith("perdido")));
        r.key(TvKeys.OK); // una orden después de perder la conexión no rompe nada
        Thread.sleep(50);
        assertEquals(1, events.stream().filter(e -> e.startsWith("perdido")).count());
        TvRemote again = TvRemote.connect(phone, "127.0.0.1", tv.remotePort(), r.pin(), listener); // sin volver a emparejar
        again.key(TvKeys.BACK);
        until("la tecla llega por la conexión nueva", () -> tv.keys.contains(TvKeys.BACK));
        again.close();
    }

    @Test
    public void aDifferentCertificateIsRefused() throws Exception {
        pair();
        try {
            TvRemote.connect(phone, "127.0.0.1", tv.remotePort(), "00ff", listener);
            fail();
        } catch (TvException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("otro certificado"));
            assertTrue(e.needsPairing);
        }
        assertTrue(tv.keys.isEmpty());
    }

    @Test
    public void aTvThatNeverSaysStartStillWorks() throws Exception {
        pair();
        tv.sendStart = false;
        tv.pingEveryMs = 100;
        long t0 = System.currentTimeMillis();
        TvRemote r = connect();
        assertTrue(System.currentTimeMillis() - t0 >= 9000); // esperó el aviso lo que dura el plazo, y siguió
        r.key(TvKeys.OK);
        until("la tecla llega", () -> tv.keys.contains(TvKeys.OK));
        r.close();
    }

    // ------------------------------------------------------------------ texto y equipos

    @Test
    public void editsBecomeDeletesAndInserts() {
        assertEdit("hola", "hola ", 0, " ");
        assertEdit("hola", "hol", 1, "");
        assertEdit("hola", "hola", 0, "");
        assertEdit("", "pegado entero", 0, "pegado entero");
        assertEdit("que tal", "qué tal", 5, "é tal");          // la autocorrección cambia una letra del medio
        assertEdit("año", "", 3, "");                          // borrar todo: tres caracteres, aunque ñ pese más
        assertEdit("a😀", "a", 1, "");                          // un emoji es un solo carácter
        assertEdit("a😀", "a😁", 1, "😁");                      // no se parte un emoji por la mitad
        assertEdit(null, null, 0, "");
        assertTrue(TvText.diff("x", "x").empty());
    }

    private static void assertEdit(String before, String after, int deletes, String insert) {
        TvText.Edit e = TvText.diff(before, after);
        assertEquals(before + " → " + after, deletes, e.deletes);
        assertEquals(before + " → " + after, insert, e.insert);
    }

    @Test
    public void devicesAreSavedAndAddressesChecked() throws Exception {
        TvDevice d = new TvDevice("Xiaomi TV Box \"sala\"", "192.168.1.50", 6466);
        d.paired = true;
        d.pin = "ab12";
        List<TvDevice> back = TvDevice.fromText(TvDevice.toText(Arrays.asList(d, new TvDevice("", "tele.local", 6466))));
        assertEquals(2, back.size());
        assertEquals("Xiaomi TV Box \"sala\"", back.get(0).label());
        assertTrue(back.get(0).paired);
        assertEquals("ab12", back.get(0).pin);
        assertEquals("tele.local", back.get(1).label());
        assertTrue(TvDevice.fromText("esto no es una lista").isEmpty());
        assertTrue(TvDevice.fromText(null).isEmpty());
        assertEquals("192.168.1.50", TvDevice.cleanHost("  192.168.1.50 "));
        for (String bad : new String[]{"", "http://192.168.1.50", "192.168.1.50/x", "a b", "tele..local"}) {
            assertTrue(bad, message(() -> TvDevice.cleanHost(bad)) != null);
        }
        assertEquals(TvKeys.DIGIT_0 + 9, TvKeys.digit(9));
    }
}
