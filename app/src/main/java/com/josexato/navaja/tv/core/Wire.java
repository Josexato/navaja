package com.josexato.navaja.tv.core;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lo mínimo de Protocol Buffers que hace falta para hablar con un Android TV: números (varint), textos, bytes y
 * mensajes anidados. Se escribe a mano para no agregarle a Navaja la librería de protobuf por dos docenas de campos.
 *
 * <p>Cada mensaje viaja precedido por su largo, también como varint.
 */
public final class Wire {

    /** Un mensaje más grande que esto no es del protocolo: se corta la conexión en vez de reservar memoria. */
    static final int MAX_MESSAGE = 1 << 20;

    private Wire() { }

    /** Arma un mensaje campo por campo. */
    public static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        public Writer num(int field, long value) {
            varint(out, ((long) field << 3));
            varint(out, value);
            return this;
        }

        public Writer bytes(int field, byte[] value) {
            varint(out, ((long) field << 3) | 2);
            varint(out, value.length);
            out.write(value, 0, value.length);
            return this;
        }

        public Writer text(int field, String value) {
            return bytes(field, value.getBytes(StandardCharsets.UTF_8));
        }

        public Writer msg(int field, Writer inner) {
            return bytes(field, inner.toBytes());
        }

        public byte[] toBytes() {
            return out.toByteArray();
        }
    }

    /** Un mensaje leído: por cada número de campo, sus valores en orden (Long para números, byte[] para lo demás). */
    public static final class Message {
        private final Map<Integer, List<Object>> fields = new LinkedHashMap<>();

        public boolean has(int field) {
            return fields.containsKey(field);
        }

        /** El número del campo, o {@code fallback} si no vino. */
        public long num(int field, long fallback) {
            List<Object> v = fields.get(field);
            return v != null && v.get(v.size() - 1) instanceof Long ? (Long) v.get(v.size() - 1) : fallback;
        }

        public int integer(int field) {
            return (int) num(field, 0);
        }

        public byte[] bytes(int field) {
            List<Object> v = fields.get(field);
            return v != null && v.get(v.size() - 1) instanceof byte[] ? (byte[]) v.get(v.size() - 1) : new byte[0];
        }

        public String text(int field) {
            return new String(bytes(field), StandardCharsets.UTF_8);
        }

        /** El mensaje anidado en ese campo; vacío si no vino. */
        public Message msg(int field) throws IOException {
            return parse(bytes(field));
        }

        /** Todos los mensajes anidados de un campo repetido. */
        public List<Message> msgs(int field) throws IOException {
            List<Message> out = new ArrayList<>();
            List<Object> v = fields.get(field);
            if (v != null) for (Object o : v) if (o instanceof byte[]) out.add(parse((byte[]) o));
            return out;
        }
    }

    public static Message parse(byte[] data) throws IOException {
        Message m = new Message();
        int[] pos = {0};
        while (pos[0] < data.length) {
            long key = varint(data, pos);
            int field = (int) (key >>> 3), type = (int) (key & 7);
            Object value;
            switch (type) {
                case 0:
                    value = varint(data, pos);
                    break;
                case 1:
                    value = fixed(data, pos, 8);
                    break;
                case 2:
                    long len = varint(data, pos);
                    if (len < 0 || len > data.length - pos[0]) throw new IOException("mensaje cortado");
                    byte[] b = new byte[(int) len];
                    System.arraycopy(data, pos[0], b, 0, b.length);
                    pos[0] += b.length;
                    value = b;
                    break;
                case 5:
                    value = fixed(data, pos, 4);
                    break;
                default:
                    throw new IOException("tipo de campo desconocido: " + type);
            }
            if (field <= 0) throw new IOException("campo no válido");
            List<Object> list = m.fields.get(field);
            if (list == null) m.fields.put(field, list = new ArrayList<>());
            list.add(value);
        }
        return m;
    }

    private static long fixed(byte[] data, int[] pos, int n) throws IOException {
        if (data.length - pos[0] < n) throw new IOException("mensaje cortado");
        long v = 0;
        for (int i = 0; i < n; i++) v |= (data[pos[0] + i] & 0xFFL) << (8 * i);
        pos[0] += n;
        return v;
    }

    private static long varint(byte[] data, int[] pos) throws IOException {
        long v = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            if (pos[0] >= data.length) throw new IOException("mensaje cortado");
            byte b = data[pos[0]++];
            v |= (long) (b & 0x7F) << shift;
            if (b >= 0) return v;
        }
        throw new IOException("número mal formado");
    }

    static void varint(OutputStream out, long value) {
        try {
            long v = value;
            while ((v & ~0x7FL) != 0) {
                out.write((int) ((v & 0x7F) | 0x80));
                v >>>= 7;
            }
            out.write((int) v);
        } catch (IOException e) {
            throw new IllegalStateException(e); // sólo se usa con ByteArrayOutputStream
        }
    }

    /** Manda un mensaje con su largo delante, en una sola escritura. */
    public static void send(OutputStream out, Writer message) throws IOException {
        byte[] body = message.toBytes();
        ByteArrayOutputStream framed = new ByteArrayOutputStream(body.length + 5);
        varint(framed, body.length);
        framed.write(body, 0, body.length);
        out.write(framed.toByteArray());
        out.flush();
    }

    /** Lee el próximo mensaje. Lanza EOFException si el otro lado cerró la conexión. */
    public static Message receive(InputStream in) throws IOException {
        long len = 0;
        int shift = 0;
        while (true) {
            int b = in.read();
            if (b < 0) throw new EOFException("conexión cerrada");
            len |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
            if (shift > 28) throw new IOException("largo de mensaje mal formado");
        }
        if (len > MAX_MESSAGE) throw new IOException("mensaje demasiado grande");
        byte[] body = new byte[(int) len];
        int got = 0;
        while (got < body.length) {
            int n = in.read(body, got, body.length - got);
            if (n < 0) throw new EOFException("conexión cerrada");
            got += n;
        }
        return parse(body);
    }
}
