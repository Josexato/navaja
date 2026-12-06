package com.josexato.navaja.tv.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;

/**
 * La identidad de este teléfono frente a los televisores: una llave RSA y un certificado firmado por ella misma. El
 * televisor recuerda el certificado al emparejar, y después sólo acepta conexiones que lo presenten.
 *
 * <p>El certificado se arma aquí, byte por byte, porque Android no trae una forma pública de crear uno y no vale la
 * pena sumar una librería de criptografía para esto.
 */
public final class TvIdentity {

    public final PrivateKey key;
    public final X509Certificate certificate;

    private TvIdentity(PrivateKey key, X509Certificate certificate) {
        this.key = key;
        this.certificate = certificate;
    }

    /** Crea una identidad nueva. {@code name} queda como nombre del certificado; no identifica a la persona. */
    public static TvIdentity create(String name) throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair pair = g.generateKeyPair();

        byte[] algorithm = seq(oid(0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x0B), new byte[]{5, 0}); // sha256WithRSA
        byte[] who = seq(set(seq(oid(0x55, 0x04, 0x03), tlv(0x0C, name.getBytes(StandardCharsets.UTF_8))))); // CN=name
        Calendar now = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        now.add(Calendar.DAY_OF_YEAR, -1); // un día de margen por si el reloj del televisor atrasa
        byte[] from = time(now);
        now.add(Calendar.YEAR, 20);
        byte[] to = time(now);
        byte[] serial = new BigInteger(63, new SecureRandom()).add(BigInteger.ONE).toByteArray();
        byte[] body = seq(
                tlv(0xA0, tlv(0x02, new byte[]{2})),     // versión 3
                tlv(0x02, serial),
                algorithm,
                who,                                     // emisor
                seq(from, to),
                who,                                     // sujeto: el mismo
                pair.getPublic().getEncoded());          // la llave pública, ya en su forma estándar
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(pair.getPrivate());
        s.update(body);
        byte[] signature = s.sign();
        byte[] bits = new byte[signature.length + 1]; // BIT STRING: un byte de «bits sin usar» y la firma
        System.arraycopy(signature, 0, bits, 1, signature.length);
        byte[] der = seq(body, algorithm, tlv(0x03, bits));
        return new TvIdentity(pair.getPrivate(), parse(der));
    }

    /** La identidad en bytes, para guardarla. Lleva la llave privada: quien la guarde tiene que cifrarla. */
    public byte[] export() throws GeneralSecurityException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(out);
            byte[] k = key.getEncoded(), c = certificate.getEncoded();
            d.writeInt(k.length);
            d.write(k);
            d.writeInt(c.length);
            d.write(c);
            return out.toByteArray();
        } catch (IOException e) {
            throw new GeneralSecurityException(e);
        }
    }

    public static TvIdentity load(byte[] data) throws GeneralSecurityException {
        try {
            DataInputStream d = new DataInputStream(new ByteArrayInputStream(data));
            byte[] k = new byte[check(d.readInt(), data.length)];
            d.readFully(k);
            byte[] c = new byte[check(d.readInt(), data.length)];
            d.readFully(c);
            return new TvIdentity(KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(k)), parse(c));
        } catch (IOException e) {
            throw new GeneralSecurityException(e);
        }
    }

    private static int check(int n, int max) throws IOException {
        if (n <= 0 || n > max) throw new IOException("identidad dañada");
        return n;
    }

    /** Lo que la conexión TLS necesita para presentar este certificado. */
    public KeyManager[] keyManagers() throws GeneralSecurityException {
        try {
            KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
            store.load(null, null);
            store.setKeyEntry("navaja", key, new char[0], new java.security.cert.Certificate[]{certificate});
            KeyManagerFactory f = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            f.init(store, new char[0]);
            return f.getKeyManagers();
        } catch (IOException e) {
            throw new GeneralSecurityException(e);
        }
    }

    private static X509Certificate parse(byte[] der) throws GeneralSecurityException {
        return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
    }

    // ------------------------------------------------------------------ DER

    private static byte[] tlv(int tag, byte[] value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        if (value.length < 128) {
            out.write(value.length);
        } else {
            int bytes = value.length < 256 ? 1 : value.length < 65536 ? 2 : 3;
            out.write(0x80 | bytes);
            for (int i = bytes - 1; i >= 0; i--) out.write(value.length >> (8 * i));
        }
        out.write(value, 0, value.length);
        return out.toByteArray();
    }

    private static byte[] join(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }

    private static byte[] seq(byte[]... parts) {
        return tlv(0x30, join(parts));
    }

    private static byte[] set(byte[]... parts) {
        return tlv(0x31, join(parts));
    }

    private static byte[] oid(int... bytes) {
        byte[] b = new byte[bytes.length];
        for (int i = 0; i < b.length; i++) b[i] = (byte) bytes[i];
        return tlv(0x06, b);
    }

    /** Una fecha como la pide un certificado: con el año en dos cifras hasta 2049 y en cuatro después. */
    private static byte[] time(Calendar c) {
        int year = c.get(Calendar.YEAR);
        String rest = String.format(Locale.ROOT, "%02d%02d%02d%02d%02dZ", c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH),
                c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND));
        return year < 2050
                ? tlv(0x17, (String.format(Locale.ROOT, "%02d", year % 100) + rest).getBytes(StandardCharsets.US_ASCII))
                : tlv(0x18, (String.format(Locale.ROOT, "%04d", year) + rest).getBytes(StandardCharsets.US_ASCII));
    }
}
