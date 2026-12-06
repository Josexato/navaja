package com.josexato.navaja.tv.core;

/** Las teclas que Navaja le manda al televisor: los mismos códigos de tecla de Android. */
public final class TvKeys {
    public static final int HOME = 3, BACK = 4, DIGIT_0 = 7;
    public static final int UP = 19, DOWN = 20, LEFT = 21, RIGHT = 22, OK = 23;
    public static final int VOLUME_UP = 24, VOLUME_DOWN = 25, POWER = 26;
    public static final int ENTER = 66, DELETE = 67, MENU = 82, SEARCH = 84;
    public static final int PLAY_PAUSE = 85, REWIND = 89, FAST_FORWARD = 90, MUTE = 164;

    /** Cómo se aprieta: de un toque, o dejando apretado (empieza) y soltando (termina). */
    public static final int PRESS_START = 1, PRESS_END = 2, PRESS = 3;

    private TvKeys() { }

    /** El código de tecla de una cifra del 0 al 9. */
    public static int digit(int n) {
        if (n < 0 || n > 9) throw new IllegalArgumentException("cifra fuera de rango: " + n);
        return DIGIT_0 + n;
    }
}
