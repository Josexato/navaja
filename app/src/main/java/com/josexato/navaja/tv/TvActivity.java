package com.josexato.navaja.tv;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.josexato.navaja.tv.core.TvDevice;
import com.josexato.navaja.tv.core.TvException;
import com.josexato.navaja.tv.core.TvKeys;
import com.josexato.navaja.tv.core.TvPairing;
import com.josexato.navaja.tv.core.TvRemote;
import com.josexato.navaja.tv.core.TvText;
import com.josexato.navaja.ui.NavajaUi;
import com.josexato.navaja.ui.Palette;

import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Control remoto para Android TV y Google TV (Xiaomi TV Box, Mi Box, Mi TV Stick y otros): flechas y teclas, un
 * teclado numérico, y sobre todo escribir en el televisor con el teclado del teléfono.
 *
 * <p>Habla directo con el televisor por la red Wi‑Fi: no pasa por internet ni por ningún servidor. Lo que se escribe
 * para el televisor no se guarda ni se anota en ningún registro.
 */
public final class TvActivity extends Activity {

    private static final String TAG = "TvRemoto";
    private static final int LIST = 0, CODE = 1, REMOTE = 2;
    /** Cuántas veces seguidas se reintenta una conexión caída antes de dejar de insistir. */
    private static final int RETRIES = 6;
    /** Enlaces que abren una app en el televisor, si la tiene instalada. */
    private static final String[][] APPS = {
            {"YouTube", "https://www.youtube.com"},
            {"Netflix", "https://www.netflix.com/title"},
            {"Prime Video", "https://app.primevideo.com"},
            {"Disney+", "https://www.disneyplus.com"},
    };

    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private NavajaUi.Screen screen;
    private Button switchTv;
    private TextView status;
    private TvDiscovery discovery;
    private final List<TvDevice> found = new ArrayList<>();
    private LinearLayout foundBox;

    private int mode = LIST, tab, attempts;
    /** Cada intento de conexión lleva su número: los avisos de un intento viejo se descartan. */
    private int generation;
    private boolean started, connecting, needsPairing;
    private TvDevice current;
    private TvPairing pairing;
    private TvRemote remote;

    // La pestaña de texto
    private boolean direct = true, quiet;
    /** Lo que ya se llevó al televisor de lo que hay en la caja de texto. */
    private String sent = "";
    private EditText box;
    private TextView fieldNote, volumeNote;
    private String tvField;
    private int volume = -1, volumeMax;
    private boolean muted;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        switchTv = NavajaUi.headerAction(this, "Televisores", v -> toList());
        screen = NavajaUi.screen(this, "Control remoto TV", "", switchTv, true);
        setContentView(screen.root);
        discovery = new TvDiscovery(this, d -> runOnUiThread(() -> onFound(d)));
        current = TvStore.last(this);
        mode = current != null ? REMOTE : LIST;
        render();
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        if (mode == LIST) discovery.start();
        if (mode == REMOTE && remote == null) connect();
    }

    @Override
    protected void onStop() {
        // Al salir de la pantalla se suelta el televisor: no queda una conexión abierta en segundo plano.
        started = false;
        discovery.stop();
        handler.removeCallbacksAndMessages(null);
        generation++;
        connecting = false;
        closeRemote();
        if (pairing != null) {
            closePairing();
            mode = LIST;
            render();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        work.shutdownNow();
        super.onDestroy();
    }

    private void closeRemote() {
        final TvRemote r = remote;
        remote = null;
        if (r != null) r.close();
    }

    private void closePairing() {
        final TvPairing p = pairing;
        pairing = null;
        if (p != null) work.execute(p::close);
    }

    // ================================================================= lo que se ve

    private void render() {
        LinearLayout root = screen.content;
        root.removeAllViews();
        box = null;
        fieldNote = null;
        volumeNote = null;
        foundBox = null;
        switchTv.setVisibility(mode == LIST ? View.GONE : View.VISIBLE);
        status = NavajaUi.text(this, "", NavajaUi.Style.SECONDARY);
        if (mode == LIST) {
            screen.setSubtitle("elegir televisor");
            renderList(root);
        } else if (mode == CODE) {
            screen.setSubtitle(current.label());
            renderCode(root);
        } else {
            screen.setSubtitle(current.label() + (remote != null ? " · conectado" : " · sin conexión"));
            renderRemote(root);
        }
        gap(status, 12);
        root.addView(status);
    }

    private void say(String text, boolean error) {
        if (status == null) return;
        status.setText(text);
        status.setTextColor(error ? Palette.BAD : Palette.TEXT_2);
    }

    private void gap(View v, int dp) {
        ViewGroup.LayoutParams p = v.getLayoutParams();
        if (!(p instanceof ViewGroup.MarginLayoutParams)) {
            p = new LinearLayout.LayoutParams(-1, -2);
            v.setLayoutParams(p);
        }
        ((ViewGroup.MarginLayoutParams) p).topMargin = NavajaUi.dp(this, dp);
    }

    private EditText field(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(type);
        e.setTextColor(Palette.TEXT);
        e.setHintTextColor(Palette.TEXT_3);
        e.setTextSize(16);
        e.setSaveEnabled(false); // lo escrito no se guarda con el estado de la pantalla
        return e;
    }

    // ----------------------------------------------------------------- elegir televisor

    private void renderList(LinearLayout root) {
        List<TvDevice> saved = TvStore.devices(this);
        if (!saved.isEmpty()) {
            LinearLayout card = NavajaUi.card(this);
            card.addView(NavajaUi.text(this, "Televisores guardados", NavajaUi.Style.LABEL));
            for (final TvDevice d : saved) {
                Button open = NavajaUi.secondary(this, d.label() + (d.paired ? "" : " · sin emparejar"), v -> choose(d));
                Button forget = NavajaUi.secondary(this, "Olvidar", v -> {
                    TvStore.forget(this, d);
                    render();
                });
                LinearLayout row = NavajaUi.buttonRow(this, open, forget);
                ((LinearLayout.LayoutParams) open.getLayoutParams()).weight = 3f;
                card.addView(row);
                TextView where = NavajaUi.text(this, d.host, NavajaUi.Style.MUTED);
                card.addView(where);
            }
            root.addView(card);
        }

        LinearLayout near = NavajaUi.card(this);
        gap(near, 12);
        near.addView(NavajaUi.text(this, "En esta red Wi‑Fi", NavajaUi.Style.LABEL));
        foundBox = new LinearLayout(this);
        foundBox.setOrientation(LinearLayout.VERTICAL);
        near.addView(foundBox);
        root.addView(near);
        renderFound();

        LinearLayout manual = NavajaUi.card(this);
        gap(manual, 12);
        manual.addView(NavajaUi.text(this, "Por dirección", NavajaUi.Style.LABEL));
        manual.addView(NavajaUi.text(this, "Si el televisor no aparece arriba, escribe su dirección IP. Está en sus ajustes, "
                + "en Red o en Acerca de.", NavajaUi.Style.MUTED));
        final EditText ip = field("192.168.1.50", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        ip.setSingleLine(true);
        manual.addView(ip);
        Button go = NavajaUi.primary(this, "Conectar", v -> {
            try {
                choose(new TvDevice("", TvDevice.cleanHost(ip.getText().toString()), TvRemote.PORT));
            } catch (TvException e) {
                say(e.getMessage(), true);
            }
        });
        gap(go, 8);
        manual.addView(go);
        root.addView(manual);

        TextView note = NavajaUi.text(this, "El control habla directo con el televisor por tu red Wi‑Fi. No pasa por "
                + "internet, y lo que escribas para el televisor no se guarda.", NavajaUi.Style.MUTED);
        gap(note, 12);
        root.addView(note);
    }

    private void onFound(TvDevice d) {
        for (TvDevice f : found) if (f.host.equals(d.host)) return;
        found.add(d);
        renderFound();
    }

    private void renderFound() {
        if (foundBox == null) return;
        foundBox.removeAllViews();
        List<TvDevice> saved = TvStore.devices(this);
        int shown = 0;
        for (final TvDevice d : found) {
            boolean known = false;
            for (TvDevice s : saved) known |= s.host.equals(d.host);
            if (known) continue;
            Button b = NavajaUi.secondary(this, d.label() + " · " + d.host, v -> choose(d));
            gap(b, 6);
            foundBox.addView(b);
            shown++;
        }
        if (shown == 0) {
            foundBox.addView(NavajaUi.text(this, found.isEmpty() ? "Buscando televisores… Tienen que estar encendidos y en "
                    + "la misma red Wi‑Fi que el teléfono." : "No hay otros televisores además de los guardados.", NavajaUi.Style.SECONDARY));
        }
    }

    private void toList() {
        handler.removeCallbacksAndMessages(null);
        generation++;
        connecting = false;
        closeRemote();
        closePairing();
        mode = LIST;
        render();
        if (started) discovery.start();
    }

    private void choose(TvDevice d) {
        discovery.stop();
        current = d;
        attempts = 0;
        needsPairing = false;
        if (d.paired) {
            mode = REMOTE;
            render();
            connect();
        } else {
            startPairing();
        }
    }

    // ----------------------------------------------------------------- emparejar

    private void renderCode(LinearLayout root) {
        LinearLayout card = NavajaUi.card(this);
        card.addView(NavajaUi.text(this, "Emparejar", NavajaUi.Style.LABEL));
        card.addView(NavajaUi.text(this, "El televisor muestra un código de seis caracteres. Escríbelo aquí. Se hace una "
                + "sola vez: después Navaja se conecta sola.", NavajaUi.Style.SECONDARY));
        final EditText code = field("A1B2C3", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        code.setSingleLine(true);
        code.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6), new InputFilter.AllCaps()});
        card.addView(code);
        Button ok = NavajaUi.primary(this, "Emparejar", v -> finishPairing(code.getText().toString()));
        gap(ok, 8);
        card.addView(ok);
        Button again = NavajaUi.secondary(this, "Pedir otro código", v -> startPairing());
        gap(again, 8);
        card.addView(again);
        root.addView(card);
    }

    private void startPairing() {
        closePairing();
        mode = CODE;
        render();
        say("Pidiendo el código al televisor…", false);
        final TvDevice d = current;
        final int gen = ++generation;
        work.execute(() -> {
            TvPairing p = null;
            String problem = null;
            try {
                p = TvPairing.start(TvStore.identity(this), d.host, TvPairing.PORT, "Navaja");
            } catch (TvException e) {
                problem = e.getMessage();
            } catch (GeneralSecurityException | RuntimeException e) {
                Log.w(TAG, "emparejar", e);
                problem = "No se pudo preparar la identidad de este teléfono.";
            }
            final TvPairing got = p;
            final String error = problem;
            runOnUiThread(() -> {
                if (gen != generation || !started || mode != CODE) {
                    if (got != null) work.execute(got::close);
                    return;
                }
                if (got == null) {
                    say(error, true);
                    return;
                }
                pairing = got;
                if (d.name.isEmpty() && !got.serverName.isEmpty()) d.name = got.serverName;
                screen.setSubtitle(d.label());
                say("Mira el televisor: tiene que estar mostrando el código.", false);
            });
        });
    }

    private void finishPairing(final String code) {
        final TvPairing p = pairing;
        if (p == null) {
            say("Todavía no hay un código pedido. Tocar «Pedir otro código».", true);
            return;
        }
        say("Comprobando el código…", false);
        final TvDevice d = current;
        work.execute(() -> {
            String problem = null;
            try {
                p.finish(code);
            } catch (TvException e) {
                problem = e.getMessage();
            }
            final String error = problem;
            runOnUiThread(() -> {
                if (pairing != p || isFinishing()) return;
                if (error != null) {
                    if (!p.open()) pairing = null; // ese código ya no sirve: hay que pedir otro
                    say(error, true);
                    return;
                }
                pairing = null;
                d.paired = true;
                d.pin = "";
                TvStore.remember(this, d);
                attempts = 0;
                needsPairing = false;
                mode = REMOTE;
                render();
                connect();
            });
        });
    }

    // ----------------------------------------------------------------- conectar

    private void connect() {
        if (connecting || remote != null || !started || mode != REMOTE) return;
        connecting = true;
        needsPairing = false;
        say("Conectando con el televisor…", false);
        final TvDevice d = current;
        final int gen = ++generation;
        work.execute(() -> {
            TvRemote r = null;
            TvException problem = null;
            try {
                r = TvRemote.connect(TvStore.identity(this), d.host, d.port, d.pin, listener(gen));
            } catch (TvException e) {
                problem = e;
            } catch (GeneralSecurityException | RuntimeException e) {
                Log.w(TAG, "conectar", e);
                problem = new TvException("No se pudo preparar la identidad de este teléfono.");
            }
            final TvRemote got = r;
            final TvException error = problem;
            runOnUiThread(() -> {
                if (gen != generation || !started || mode != REMOTE) {
                    if (got != null) got.close();
                    return;
                }
                connecting = false;
                if (got == null) {
                    if (error.needsPairing) {
                        needsPairing = true;
                        render();
                        say(error.getMessage(), true);
                    } else {
                        retryLater(error.getMessage());
                    }
                    return;
                }
                remote = got;
                attempts = 0;
                sent = "";
                tvField = null;
                if (d.pin.isEmpty()) d.pin = got.pin(); // desde ahora se exige el mismo certificado
                TvStore.remember(this, d);
                render();
            });
        });
    }

    private void retryLater(String why) {
        if (attempts >= RETRIES) {
            render();
            say(why + " Se dejó de reintentar.", true);
            return;
        }
        long delay = Math.min(8000L, 1000L << attempts);
        attempts++;
        render();
        say(why + " Reintentando…", true);
        handler.postDelayed(this::connect, delay);
    }

    private TvRemote.Listener listener(final int gen) {
        return new TvRemote.Listener() {
            @Override
            public void onLost(TvException why) {
                runOnUiThread(() -> {
                    if (gen != generation) return;
                    remote = null;
                    if (started && mode == REMOTE) retryLater(why.getMessage());
                });
            }

            @Override
            public void onField(TvRemote.Field f) {
                runOnUiThread(() -> {
                    if (gen != generation) return;
                    tvField = f.value;
                    showField();
                });
            }

            @Override
            public void onVolume(int level, int max, boolean isMuted) {
                runOnUiThread(() -> {
                    if (gen != generation) return;
                    volume = level;
                    volumeMax = max;
                    muted = isMuted;
                    showVolume();
                });
            }

            @Override
            public void onPower(boolean on) {
                // El televisor avisa si está encendido; por ahora no cambia nada en la pantalla.
            }
        };
    }

    // ----------------------------------------------------------------- el control

    private void renderRemote(LinearLayout root) {
        if (remote == null) {
            LinearLayout card = NavajaUi.card(this);
            card.addView(NavajaUi.text(this, needsPairing ? "Hay que emparejar" : "Sin conexión", NavajaUi.Style.LABEL));
            card.addView(NavajaUi.text(this, needsPairing
                    ? "El televisor no reconoce a este teléfono. Pasa la primera vez, o si se borraron los datos del televisor."
                    : "El televisor tiene que estar encendido y en la misma red Wi‑Fi que el teléfono.", NavajaUi.Style.SECONDARY));
            if (needsPairing) {
                Button pair = NavajaUi.primary(this, "Emparejar", v -> {
                    current.paired = false;
                    current.pin = "";
                    startPairing();
                });
                gap(pair, 8);
                card.addView(pair);
            }
            Button retry = NavajaUi.secondary(this, "Reintentar", v -> {
                handler.removeCallbacksAndMessages(null);
                attempts = 0;
                connect();
            });
            gap(retry, 8);
            card.addView(retry);
            root.addView(card);
            return;
        }
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        NavajaUi.tabs(tabs, new String[]{"Control", "Numérico", "Texto"}, tab, i -> {
            tab = i;
            render();
        });
        root.addView(tabs, new LinearLayout.LayoutParams(-1, -2));
        if (tab == 0) renderControl(root);
        else if (tab == 1) renderNumbers(root);
        else renderText(root);
    }

    /** Un botón que manda una tecla al televisor. */
    private Button key(String label, final int code, boolean big) {
        Button b = NavajaUi.secondary(this, label, v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (remote != null) remote.key(code);
        });
        b.setMinHeight(NavajaUi.dp(this, big ? 64 : 52));
        b.setMinimumHeight(NavajaUi.dp(this, big ? 64 : 52));
        b.setTextSize(big ? 22 : 15);
        return b;
    }

    private View blank() {
        return new View(this);
    }

    private void renderControl(LinearLayout root) {
        LinearLayout top = NavajaUi.buttonRow(this, key("Encender", TvKeys.POWER, false), key("Inicio", TvKeys.HOME, false),
                key("Atrás", TvKeys.BACK, false));
        gap(top, 12);
        root.addView(top);

        LinearLayout pad = NavajaUi.card(this);
        gap(pad, 12);
        Button up = key("▲", TvKeys.UP, true), down = key("▼", TvKeys.DOWN, true), left = key("◀", TvKeys.LEFT, true),
                right = key("▶", TvKeys.RIGHT, true), ok = key("OK", TvKeys.OK, true);
        up.setContentDescription("Arriba");
        down.setContentDescription("Abajo");
        left.setContentDescription("Izquierda");
        right.setContentDescription("Derecha");
        pad.addView(NavajaUi.buttonRow(this, blank(), up, blank()));
        pad.addView(NavajaUi.buttonRow(this, left, ok, right));
        pad.addView(NavajaUi.buttonRow(this, blank(), down, blank()));
        root.addView(pad);

        LinearLayout vol = NavajaUi.buttonRow(this, key("Vol −", TvKeys.VOLUME_DOWN, false), key("Silencio", TvKeys.MUTE, false),
                key("Vol +", TvKeys.VOLUME_UP, false));
        gap(vol, 12);
        root.addView(vol);
        volumeNote = NavajaUi.text(this, "", NavajaUi.Style.MUTED);
        root.addView(volumeNote);
        showVolume();

        Button rew = key("⏪", TvKeys.REWIND, false), play = key("⏯", TvKeys.PLAY_PAUSE, false), ff = key("⏩", TvKeys.FAST_FORWARD, false);
        rew.setContentDescription("Retroceder");
        play.setContentDescription("Reproducir o pausar");
        ff.setContentDescription("Adelantar");
        root.addView(NavajaUi.buttonRow(this, rew, play, ff));
        root.addView(NavajaUi.buttonRow(this, key("Menú", TvKeys.MENU, false), key("Buscar", TvKeys.SEARCH, false)));

        TextView apps = NavajaUi.text(this, "Abrir una app", NavajaUi.Style.LABEL);
        gap(apps, 14);
        root.addView(apps);
        LinearLayout row = new LinearLayout(this);
        android.widget.HorizontalScrollView scroll = new android.widget.HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(row);
        for (final String[] app : APPS) {
            row.addView(NavajaUi.chip(this, app[0], false, v -> {
                if (remote != null) remote.launch(app[1]);
            }));
        }
        gap(scroll, 6);
        root.addView(scroll);
    }

    private void showVolume() {
        if (volumeNote == null) return;
        volumeNote.setText(volume < 0 ? "" : muted ? "En silencio" : "Volumen " + volume + " de " + volumeMax);
    }

    private void renderNumbers(LinearLayout root) {
        LinearLayout pad = NavajaUi.card(this);
        gap(pad, 12);
        for (int row = 0; row < 3; row++) {
            int n = row * 3 + 1;
            pad.addView(NavajaUi.buttonRow(this, key(String.valueOf(n), TvKeys.digit(n), true), key(String.valueOf(n + 1), TvKeys.digit(n + 1), true),
                    key(String.valueOf(n + 2), TvKeys.digit(n + 2), true)));
        }
        Button del = key("Borrar", TvKeys.DELETE, true), ok = key("OK", TvKeys.ENTER, true);
        del.setTextSize(16);
        pad.addView(NavajaUi.buttonRow(this, del, key("0", TvKeys.digit(0), true), ok));
        root.addView(pad);
        TextView note = NavajaUi.text(this, "Cada número sale al televisor apenas lo tocas.", NavajaUi.Style.MUTED);
        gap(note, 8);
        root.addView(note);
    }

    // ----------------------------------------------------------------- escribir

    private void renderText(LinearLayout root) {
        LinearLayout card = NavajaUi.card(this);
        gap(card, 12);
        LinearLayout modes = new LinearLayout(this);
        modes.setOrientation(LinearLayout.HORIZONTAL);
        NavajaUi.tabs(modes, new String[]{"Al escribir", "Al enviar"}, direct ? 0 : 1, i -> {
            direct = i == 0;
            render(); // se empieza con la caja vacía: lo ya escrito no se manda dos veces
        });
        card.addView(modes, new LinearLayout.LayoutParams(-1, -2));
        TextView how = NavajaUi.text(this, direct
                ? "Cada letra llega al televisor mientras escribes, con sus correcciones y borrados."
                : "Escribe o pega el texto completo y tócalo «Enviar texto» cuando esté listo.", NavajaUi.Style.MUTED);
        gap(how, 6);
        card.addView(how);

        sent = "";
        box = field("Escribe aquí", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        box.setMinLines(2);
        box.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }

            @Override
            public void afterTextChanged(Editable s) {
                if (!direct || quiet || remote == null) return;
                String now = s.toString();
                TvText.Edit edit = TvText.diff(sent, now);
                sent = now;
                if (!edit.empty()) remote.edit(edit);
            }
        });
        card.addView(box);

        if (!direct) {
            Button send = NavajaUi.primary(this, "Enviar texto", v -> {
                String text = box.getText().toString();
                if (text.isEmpty() || remote == null) return;
                remote.text(text);
                setBox("");
                say("Texto enviado.", false);
            });
            gap(send, 8);
            card.addView(send);
        }
        Button del = NavajaUi.secondary(this, "Borrar", v -> {
            if (remote == null) return;
            String text = box.getText().toString();
            if (direct && !text.isEmpty()) {
                box.setText(text.substring(0, text.offsetByCodePoints(text.length(), -1))); // el cambio viaja solo
                box.setSelection(box.length());
            } else {
                remote.key(TvKeys.DELETE);
            }
        });
        Button enter = NavajaUi.secondary(this, "Enter", v -> {
            if (remote == null) return;
            remote.key(TvKeys.ENTER);
            setBox(""); // lo escrito ya se usó: la próxima búsqueda empieza de cero
        });
        Button search = NavajaUi.secondary(this, "Buscar", v -> {
            if (remote != null) remote.key(TvKeys.SEARCH);
        });
        Button clear = NavajaUi.secondary(this, "Limpiar", v -> {
            box.setText(""); // escribiendo en directo, también borra lo que hay en el televisor
        });
        LinearLayout row = NavajaUi.buttonRow(this, del, enter, search, clear);
        gap(row, 8);
        card.addView(row);
        root.addView(card);

        fieldNote = NavajaUi.text(this, "", NavajaUi.Style.MUTED);
        gap(fieldNote, 10);
        root.addView(fieldNote);
        showField();

        box.requestFocus();
        box.post(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && box != null) imm.showSoftInput(box, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    /** Cambia lo que hay en la caja sin mandarle nada al televisor. */
    private void setBox(String text) {
        quiet = true;
        box.setText(text);
        box.setSelection(box.length());
        quiet = false;
        sent = text;
    }

    private void showField() {
        if (fieldNote == null || remote == null) return;
        if (!remote.canType()) {
            fieldNote.setText("Este televisor no admite recibir texto desde un control. Se puede usar el teclado numérico y las flechas.");
        } else if (!remote.fieldSeen()) {
            fieldNote.setText("El televisor todavía no avisó de un cuadro de texto. Abre una búsqueda en el televisor antes de "
                    + "escribir. Algunas apps usan su propio teclado y no reciben texto de esta forma.");
        } else {
            fieldNote.setText(tvField == null || tvField.isEmpty() ? "El televisor tiene un cuadro de texto listo."
                    : "En el televisor: «" + tvField + "»");
        }
    }
}
