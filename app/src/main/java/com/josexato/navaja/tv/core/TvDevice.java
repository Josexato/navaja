package com.josexato.navaja.tv.core;

import com.josexato.navaja.pantonera.core.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Un televisor que Navaja conoce: dónde está y, si ya se emparejó, la huella de su certificado. */
public final class TvDevice {

    public String name = "", host = "";
    public int port = TvRemote.PORT;
    /** Si ya se emparejó con este teléfono. */
    public boolean paired;
    /** La huella del certificado con que se presentó la última vez; vacía hasta la primera conexión. */
    public String pin = "";

    public TvDevice() { }

    public TvDevice(String name, String host, int port) {
        this.name = name;
        this.host = host;
        this.port = port;
    }

    /** Una dirección escrita a mano, limpia: una IP o un nombre de equipo, sin puerto ni «http://». */
    public static String cleanHost(String typed) throws TvException {
        String h = typed == null ? "" : typed.trim().toLowerCase(java.util.Locale.ROOT);
        if (h.isEmpty()) throw new TvException("Falta la dirección del televisor.");
        if (!h.matches("[a-z0-9.:\\-]{1,253}") || h.contains("..")) {
            throw new TvException("La dirección no es válida. Escribir sólo la IP, por ejemplo 192.168.1.50.");
        }
        return h;
    }

    public String label() {
        return name.isEmpty() ? host : name;
    }

    public static String toText(List<TvDevice> devices) {
        List<Object> list = new ArrayList<>();
        for (TvDevice d : devices) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("nombre", d.name);
            m.put("equipo", d.host);
            m.put("puerto", d.port);
            m.put("emparejado", d.paired);
            m.put("huella", d.pin);
            list.add(m);
        }
        return Json.writeCompact(list);
    }

    public static List<TvDevice> fromText(String text) {
        List<TvDevice> out = new ArrayList<>();
        try {
            Object o = Json.parse(text == null || text.isEmpty() ? "[]" : text);
            if (!(o instanceof List)) return out;
            for (Object item : (List<?>) o) {
                if (!(item instanceof Map)) continue;
                Map<?, ?> m = (Map<?, ?>) item;
                TvDevice d = new TvDevice();
                d.name = m.get("nombre") instanceof String ? (String) m.get("nombre") : "";
                d.host = m.get("equipo") instanceof String ? (String) m.get("equipo") : "";
                d.port = m.get("puerto") instanceof Number ? ((Number) m.get("puerto")).intValue() : TvRemote.PORT;
                d.paired = Boolean.TRUE.equals(m.get("emparejado"));
                d.pin = m.get("huella") instanceof String ? (String) m.get("huella") : "";
                if (!d.host.isEmpty()) out.add(d);
            }
        } catch (Json.ParseException | RuntimeException e) {
            // una lista dañada se trata como vacía: se vuelve a emparejar
        }
        return out;
    }
}
