package com.josexato.navaja.tv.core;

/** Algo salió mal al hablar con el televisor, dicho en palabras que se le pueden mostrar a la persona. */
public final class TvException extends Exception {
    private static final long serialVersionUID = 1L;

    /** Si el televisor ya no reconoce a este teléfono y hay que emparejar de nuevo. */
    public final boolean needsPairing;

    public TvException(String message) {
        this(message, false);
    }

    public TvException(String message, boolean needsPairing) {
        super(message);
        this.needsPairing = needsPairing;
    }
}
