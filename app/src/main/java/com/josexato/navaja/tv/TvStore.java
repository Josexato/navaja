package com.josexato.navaja.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import com.josexato.navaja.tv.core.TvDevice;
import com.josexato.navaja.tv.core.TvIdentity;

import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Lo que Navaja guarda del control remoto: la identidad de este teléfono frente a los televisores y la lista de
 * televisores conocidos. La identidad lleva una llave privada, así que se guarda cifrada con una llave del Keystore
 * de Android, que no sale del teléfono. Nada de lo que se escribe para el televisor se guarda.
 */
final class TvStore {

    private static final String TAG = "TvRemoto", PREFS = "tv", ALIAS = "navaja_tv";

    private TvStore() { }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * La identidad de este teléfono. Se crea la primera vez. Si la guardada no se puede leer (pasa al restaurar la
     * app en otro teléfono, porque la llave no viaja), se crea otra y los televisores quedan por emparejar de nuevo.
     */
    static synchronized TvIdentity identity(Context c) throws GeneralSecurityException {
        String blob = prefs(c).getString("identidad", "");
        if (!blob.isEmpty()) {
            try {
                byte[] raw = Base64.decode(blob, Base64.NO_WRAP);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Arrays.copyOf(raw, 12)));
                return TvIdentity.load(cipher.doFinal(raw, 12, raw.length - 12));
            } catch (GeneralSecurityException | RuntimeException e) {
                Log.w(TAG, "no se pudo leer la identidad guardada; se crea otra", e);
                List<TvDevice> all = devices(c);
                for (TvDevice d : all) {
                    d.paired = false;
                    d.pin = "";
                }
                saveDevices(c, all);
            }
        }
        TvIdentity fresh = TvIdentity.create("Navaja");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] iv = cipher.getIV(), enc = cipher.doFinal(fresh.export());
        byte[] raw = Arrays.copyOf(iv, iv.length + enc.length);
        System.arraycopy(enc, 0, raw, iv.length, enc.length);
        prefs(c).edit().putString("identidad", Base64.encodeToString(raw, Base64.NO_WRAP)).apply();
        return fresh;
    }

    static List<TvDevice> devices(Context c) {
        return TvDevice.fromText(prefs(c).getString("equipos", ""));
    }

    static void saveDevices(Context c, List<TvDevice> devices) {
        prefs(c).edit().putString("equipos", TvDevice.toText(devices)).apply();
    }

    /** Guarda un televisor (o lo actualiza, si ya había uno con esa dirección) y lo anota como el último usado. */
    static void remember(Context c, TvDevice device) {
        List<TvDevice> all = devices(c);
        for (int i = all.size() - 1; i >= 0; i--) if (all.get(i).host.equals(device.host)) all.remove(i);
        all.add(0, device);
        saveDevices(c, all);
        prefs(c).edit().putString("ultimo", device.host).apply();
    }

    static void forget(Context c, TvDevice device) {
        List<TvDevice> all = devices(c);
        for (int i = all.size() - 1; i >= 0; i--) if (all.get(i).host.equals(device.host)) all.remove(i);
        saveDevices(c, all);
        if (device.host.equals(prefs(c).getString("ultimo", ""))) prefs(c).edit().remove("ultimo").apply();
    }

    /** El último televisor usado, si sigue emparejado; null si no hay. */
    static TvDevice last(Context c) {
        String host = prefs(c).getString("ultimo", "");
        for (TvDevice d : devices(c)) if (d.host.equals(host) && d.paired) return d;
        return null;
    }

    private static Key key() throws GeneralSecurityException {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        try {
            ks.load(null);
        } catch (java.io.IOException e) {
            throw new GeneralSecurityException(e);
        }
        if (!ks.containsAlias(ALIAS)) {
            KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build());
            g.generateKey();
        }
        return ks.getKey(ALIAS, null);
    }
}
