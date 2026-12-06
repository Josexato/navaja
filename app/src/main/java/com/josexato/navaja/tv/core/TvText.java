package com.josexato.navaja.tv.core;

/**
 * Cómo llevar al televisor lo que cambia en la caja de texto del teléfono mientras se escribe. El televisor recibe
 * dos cosas: «borrar un carácter» y «agregar este texto donde está el cursor». Entonces cada cambio se traduce a:
 * cuántos caracteres del final hay que borrar y qué texto hay que agregar.
 *
 * <p>Sirve para todo lo que hace un teclado: escribir, borrar, la autocorrección que reemplaza la última palabra y
 * pegar. Supone que el cursor del televisor está al final de lo escrito.
 */
public final class TvText {

    /** Un cambio: primero se borran {@code deletes} caracteres del final y después se agrega {@code insert}. */
    public static final class Edit {
        public final int deletes;
        public final String insert;

        Edit(int deletes, String insert) {
            this.deletes = deletes;
            this.insert = insert;
        }

        public boolean empty() {
            return deletes == 0 && insert.isEmpty();
        }
    }

    private TvText() { }

    public static Edit diff(String before, String after) {
        String a = before == null ? "" : before, b = after == null ? "" : after;
        int same = 0, max = Math.min(a.length(), b.length());
        while (same < max && a.charAt(same) == b.charAt(same)) same++;
        // Un emoji ocupa dos lugares: no se lo parte por la mitad.
        if (same > 0 && Character.isHighSurrogate(a.charAt(same - 1))
                && (same < a.length() || same < b.length())) same--;
        // Se cuenta en caracteres como los ve la persona, que es lo que borra cada pulsación en el televisor.
        return new Edit(a.codePointCount(same, a.length()), b.substring(same));
    }
}
