package dev.goftar.app;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ImageButton;
import android.widget.TextView;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A Google style voice keyboard: opening it starts listening, words stream into
 * the focused field as you speak, and one icon hands the screen back to the
 * keyboard the user came from.
 *
 * The engine is called from one dedicated thread only (the C API requires it);
 * microphone chunks are handed to that thread, and every text update is posted
 * back to the main thread that owns the input connection.
 */
public class VoiceIme extends InputMethodService {

    private static final String TAG = "tinyasr";

    private View keyboard;
    private TextView state;
    private ImageButton mic;
    private ImageButton back;
    private ImageButton gear;
    private WaveView level;
    private ImageButton undo;
    private ImageButton delword;
    private ImageButton cont;

    /** Hands-free: a new take starts by itself after each sentence. */
    private boolean continuous;
    /** Characters this sheet inserted since the field was opened. */
    private int insertedChars;

    private Prefs prefs;
    private HandlerThread engineThread;
    private Handler engine;
    private Handler main;
    private final AtomicInteger pending = new AtomicInteger();

    // engine thread only
    private long models;
    private String loadedPack;
    private long session;
    private final StringBuilder committed = new StringBuilder();
    private String partial = "";
    private String composed = "";

    // main thread only
    private MicCapture micCapture;
    private volatile boolean listening;
    private boolean committedOnce;
    private long downAt;
    private long lastLevelAt;
    private final Runnable autoStop = () -> {
        if (listening) {
            stopListening();
        }
    };
    private final Runnable autoStart = () -> {
        if (!listening) {
            startListening();
        }
    };
    private boolean switchingAway;
    /** The field this sheet was opened in must not get the microphone. */
    private boolean fieldBlocked;

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = new Prefs(this);
        main = new Handler(getMainLooper());
        engineThread = new HandlerThread("tinyasr-ime");
        engineThread.start();
        engine = new Handler(engineThread.getLooper());
    }

    @Override
    public View onCreateInputView() {
        keyboard = getLayoutInflater().inflate(R.layout.ime_keyboard, null);
        state = keyboard.findViewById(R.id.state);
        mic = keyboard.findViewById(R.id.mic);
        level = keyboard.findViewById(R.id.level);
        back = keyboard.findViewById(R.id.back);
        gear = keyboard.findViewById(R.id.gear);
        undo = keyboard.findViewById(R.id.undo);
        delword = keyboard.findViewById(R.id.delword);
        cont = keyboard.findViewById(R.id.cont);
        if (back != null) {
            back.setOnClickListener(v -> goBack());
        }
        if (gear != null) {
            gear.setOnClickListener(v -> openApp());
        }
        if (undo != null) {
            undo.setOnClickListener(v -> undoInsert());
        }
        if (delword != null) {
            delword.setOnClickListener(v -> deleteWord());
        }
        if (cont != null) {
            continuous = prefs.imeContinuous();
            cont.setOnClickListener(v -> toggleContinuous());
        }
        wireMic();
        updateExtraVisual();
        showIdle();
        return keyboard;
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        committedOnce = false;
        switchingAway = false;
        insertedChars = 0;
        showIdle();
        main.removeCallbacks(autoStart);
        // A password or a "do not learn" field never gets the microphone:
        // dictating a PIN would put it in the field and in this app's state.
        fieldBlocked = blockedField(info);
        if (fieldBlocked) {
            state.setText(R.string.ime_field_blocked);
            return;
        }
        // Google voice typing is listening the moment it appears; a keyboard
        // that switched to us with its mic key expects exactly that.
        main.postDelayed(autoStart, 140);
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        stopAll();
        super.onFinishInputView(finishingInput);
    }

    @Override
    public void onFinishInput() {
        stopAll();
        super.onFinishInput();
    }

    @Override
    public void onDestroy() {
        stopAll();
        final Handler h = engine;
        engine = null;
        if (h != null) {
            h.post(() -> {
                if (session != 0) {
                    TinyAsr.nativeSessionFree(session);
                    session = 0;
                }
                if (models != 0) {
                    TinyAsr.nativeFree(models);
                    models = 0;
                }
            });
        }
        if (engineThread != null) {
            engineThread.quitSafely();
            engineThread = null;
        }
        super.onDestroy();
    }

    // --- microphone ----------------------------------------------------------

    private void wireMic() {
        mic.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (listening) {
                        // A second tap ends a hands-free take.
                        stopListening();
                    } else {
                        downAt = SystemClock.elapsedRealtime();
                        startListening();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (listening && SystemClock.elapsedRealtime() - downAt > 650) {
                        // Held: release to finish. A quick tap keeps going.
                        stopListening();
                    }
                    return true;
                default:
                    return false;
            }
        });
    }

    private void startListening() {
        if (listening) {
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            state.setText(R.string.ime_permission);
            return;
        }
        final MicCapture capture = new MicCapture();
        try {
            capture.start((pcm, length, lvl) -> {
                push(pcm, length);
                showLevel(lvl);
            });
        } catch (Throwable t) {
            Log.e(TAG, "mic", t);
            state.setText(R.string.ime_no_model);
            capture.stop();
            return;
        }
        micCapture = capture;
        listening = true;
        updateMicVisual();
        if (level != null) {
            level.clear();
        }
        state.setText(R.string.ime_loading);
        committedOnce = false;
        lastLevelAt = 0;
        main.removeCallbacks(autoStop);
        // A forgotten hands-free take stops by itself instead of growing
        // without bound.
        main.postDelayed(autoStop, 60_000);
        startSession();
    }

    private void stopListening() {
        if (!listening) {
            return;
        }
        listening = false;
        main.removeCallbacks(autoStop);
        updateMicVisual();
        state.setText(R.string.transcribing);
        if (level != null) {
            level.clear();
        }
        final MicCapture capture = micCapture;
        micCapture = null;
        // MicCapture.stop joins its thread; keep that off the UI thread.
        new Thread(() -> {
            if (capture != null) {
                capture.stop();
            }
            Handler h = engine;
            if (h != null) {
                h.post(this::finishSession);
            }
        }, "tinyasr-ime-stop").start();
    }

    private void stopAll() {
        if (main != null) {
            main.removeCallbacks(autoStop);
            main.removeCallbacks(autoStart);
        }
        if (mic == null) {
            listening = false;
            return;
        }
        if (listening) {
            listening = false;
            final MicCapture capture = micCapture;
            micCapture = null;
            new Thread(() -> {
                if (capture != null) {
                    capture.stop();
                }
                Handler h = engine;
                if (h != null) {
                    h.post(this::abortSession);
                }
            }, "tinyasr-ime-abort").start();
        }
        updateMicVisual();
        if (level != null) {
            level.clear();
        }
    }

    /** The meter is cosmetic: one UI update every few microphone chunks. */
    private void showLevel(float lvl) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastLevelAt < 60) {
            return;
        }
        lastLevelAt = now;
        final float v = Math.max(0f, Math.min(1f, lvl));
        main.post(() -> {
            if (level != null) {
                level.push(v);
            }
        });
    }

    private void push(byte[] pcm, int length) {
        if (pending.get() > 4) {
            return; // the recognizer is behind; dropping is better than a backlog
        }
        final float[] f = Engine.pcm16ToFloat(pcm, length);
        pending.incrementAndGet();
        Handler h = engine;
        if (h == null) {
            pending.decrementAndGet();
            return;
        }
        h.post(() -> {
            try {
                if (session != 0) {
                    apply(TinyAsr.nativeSessionPush(session, f, f.length));
                }
            } catch (Throwable t) {
                Log.e(TAG, "push", t);
            } finally {
                pending.decrementAndGet();
            }
        });
    }

    // --- engine thread -------------------------------------------------------

    private void startSession() {
        Handler h = engine;
        if (h == null) {
            return;
        }
        h.post(() -> {
            try {
                if (!ensureModels()) {
                    main.post(() -> {
                        state.setText(R.string.ime_no_model);
                        stopAll();
                    });
                    return;
                }
                committed.setLength(0);
                partial = "";
                composed = "";
                String lang = pinnedLang();
                // Both the pinned language and the phone's own one: a Persian
                // sentence with an English product name is the normal case.
                String langs = lang;
                String second = systemLang();
                if (lang != null && second != null && !second.equals(lang)) {
                    langs = lang + "," + second;
                }
                session = TinyAsr.nativeSessionNew(models, langs, lang, 1);
                if (session == 0) {
                    main.post(() -> state.setText(R.string.err_session));
                    return;
                }
                main.post(() -> state.setText(R.string.ime_talking));
            } catch (Throwable t) {
                Log.e(TAG, "session", t);
                main.post(() -> state.setText(R.string.err_session));
            }
        });
    }

    private boolean ensureModels() {
        // Runs on the engine worker thread; the bundled pack is copied after
        // process start, so give that copy a moment before reporting "no model".
        ModelStore.awaitBundled(10_000);
        String packPath = prefs.imePack();
        File pack = packPath.isEmpty() ? null : new File(packPath);
        if (pack == null || !pack.isFile()) {
            List<File> packs = ModelStore.packs(this);
            pack = packs.isEmpty() ? null : packs.get(0);
        }
        if (pack == null || !ModelStore.hasVad(this)) {
            return false;
        }
        if (models != 0 && pack.getAbsolutePath().equals(loadedPack)) {
            return true;
        }
        if (models != 0) {
            TinyAsr.nativeFree(models);
            models = 0;
        }
        TinyAsr.nativePinFast();
        models = TinyAsr.nativeLoadPaths(pack.getAbsolutePath(),
                ModelStore.vad(this).getAbsolutePath(), 0);
        loadedPack = pack.getAbsolutePath();
        return models != 0;
    }

    /**
     * The language a take is decoded in: the one pinned in the app, else the
     * phone's own language so a Persian phone dictates Persian, else the
     * pack's first language.
     */
    private String pinnedLang() {
        String lang = prefs.imeLang();
        if (lang != null && !lang.isEmpty() && !"auto".equals(lang)) {
            return lang;
        }
        String system = systemLang();
        if (system != null) {
            return system;
        }
        int n = TinyAsr.nativeLangCount(models);
        return n > 0 ? TinyAsr.nativeLang(models, 0) : null;
    }

    /** The pack language that matches Locale.getDefault(), if it has one. */
    private String systemLang() {
        String code = Locale.getDefault().getLanguage();
        if (code == null || code.isEmpty()) {
            return null;
        }
        code = code.toLowerCase(Locale.ROOT);
        int n = TinyAsr.nativeLangCount(models);
        String loose = null;
        for (int i = 0; i < n; i++) {
            String c = TinyAsr.nativeLang(models, i);
            if (c == null || c.isEmpty()) {
                continue;
            }
            String lc = c.toLowerCase(Locale.ROOT).replace('_', '-');
            if (lc.equals(code)) {
                return c;
            }
            if (loose == null && (lc.startsWith(code + "-") || lc.startsWith(code))) {
                loose = c;
            }
        }
        return loose;
    }

    private void apply(String json) {
        if (json == null || json.length() <= 2) {
            return;
        }
        try {
            Transcript.dispatch(json, new Transcript.Sink() {
                @Override
                public void commit(String text) {
                    if (committed.length() > 0) {
                        committed.append(' ');
                    }
                    committed.append(text);
                }

                @Override
                public void partial(String text) {
                    partial = text;
                }

                @Override
                public void language(String l) {
                    // the pinned language wins; nothing to do
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "events", t);
        }
        String next = committed + partial;
        if (!next.equals(composed)) {
            composed = next;
            main.post(() -> showComposing(composed));
        }
    }

    private void finishSession() {
        if (session == 0) {
            return;
        }
        String text;
        try {
            apply(TinyAsr.nativeSessionFinish(session));
            text = (committed + partial).trim();
        } catch (Throwable t) {
            Log.w(TAG, "finish", t);
            text = (committed + partial).trim();
        } finally {
            TinyAsr.nativeSessionFree(session);
            session = 0;
        }
        committed.setLength(0);
        partial = "";
        composed = "";
        final String finalText = text;
        main.post(() -> commitFinal(finalText));
    }

    private void abortSession() {
        if (session != 0) {
            TinyAsr.nativeSessionFree(session);
            session = 0;
        }
        committed.setLength(0);
        partial = "";
        composed = "";
        main.post(() -> {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) {
                ic.finishComposingText();
            }
            showIdle();
        });
    }

    // --- main thread ---------------------------------------------------------

    private void showComposing(String text) {
        if (!listening && text.isEmpty()) {
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        ic.setComposingText(text, 1);
    }

    private void commitFinal(String text) {
        // Punctuation, spoken commands and the user's vocabulary are applied
        // here, so the field receives ready-to-send text.
        String polished = PostProcess.polish(text, prefs.replacements());
        InputConnection ic = getCurrentInputConnection();
        boolean inserted = ic != null && !polished.isEmpty();
        if (inserted) {
            ic.setComposingText(polished, 1);
            ic.finishComposingText();
            ic.commitText(" ", 1);
            insertedChars += polished.length() + 1;
        } else if (ic != null) {
            ic.finishComposingText();
        }
        updateMicVisual();
        if (level != null) {
            level.clear();
        }
        // Like Google's sheet: the words are in the field, the mic stays ready
        // for the next sentence and nothing closes on its own. The arrow is
        // the only way out. In continuous mode there is not even a tap.
        if (continuous && !fieldBlocked) {
            state.setText(R.string.ime_talking);
            main.postDelayed(autoStart, 260);
        } else {
            state.setText(inserted ? R.string.ime_again : R.string.ime_speak_now);
        }
    }

    // --- correcting without leaving the sheet --------------------------------

    /** Removes exactly what the last take inserted, or one character if none. */
    private void undoInsert() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        if (insertedChars > 0) {
            ic.deleteSurroundingText(insertedChars, 0);
            insertedChars = 0;
            state.setText(R.string.ime_undone);
            return;
        }
        sendDelete();
    }

    /** Deletes the word before the cursor: the fix for one wrong word. */
    private void deleteWord() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        CharSequence before = ic.getTextBeforeCursor(64, 0);
        int n = 0;
        if (before != null) {
            String s = before.toString();
            int i = s.length();
            while (i > 0 && Character.isWhitespace(s.charAt(i - 1))) {
                i--;
            }
            while (i > 0 && !Character.isWhitespace(s.charAt(i - 1))) {
                i--;
            }
            n = s.length() - i;
        }
        if (n > 0) {
            ic.deleteSurroundingText(n, 0);
            insertedChars = Math.max(0, insertedChars - n);
        } else {
            sendDelete();
        }
    }

    private void sendDelete() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL));
        ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL));
    }

    /** Hands-free dictation: each take ends on silence and the next one starts. */
    private void toggleContinuous() {
        continuous = !continuous;
        prefs.setImeContinuous(continuous);
        updateExtraVisual();
        if (!continuous) {
            main.removeCallbacks(autoStart);
            if (!listening) {
                state.setText(R.string.ime_again);
            }
        } else if (!listening) {
            startListening();
        }
    }

    private void updateExtraVisual() {
        if (cont != null) {
            cont.setAlpha(continuous ? 1f : 0.45f);
        }
        if (undo != null) {
            undo.setAlpha(insertedChars > 0 ? 1f : 0.45f);
        }
    }

    /**
     * Fields the microphone must never open in: passwords, "do not learn"
     * inputs, and non-text editors.
     */
    private boolean blockedField(EditorInfo info) {
        if (info == null) {
            return true;
        }
        int cls = info.inputType & android.text.InputType.TYPE_MASK_CLASS;
        int variation = info.inputType & android.text.InputType.TYPE_MASK_VARIATION;
        if (cls == android.text.InputType.TYPE_NULL) {
            return true;
        }
        if (cls == android.text.InputType.TYPE_CLASS_TEXT
                && (variation == android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                || variation == android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                || variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) {
            return true;
        }
        if (cls == android.text.InputType.TYPE_CLASS_NUMBER
                && variation == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD) {
            return true;
        }
        return (info.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0;
    }

    // --- leaving -------------------------------------------------------------

    // (goBack / goBackToKeyboard follow)

    /** The arrow: leave the sheet. A running take is finished, not thrown away. */
    private void goBack() {
        if (listening) {
            // Insert what was said, then the next tap on the arrow leaves.
            stopListening();
            return;
        }
        goBackToKeyboard();
    }

    /** Hand the screen back to the keyboard the user came from. */
    private void goBackToKeyboard() {
        if (switchingAway) {
            return;
        }
        stopAll();
        if (!otherImeAvailable()) {
            // This is the only keyboard on the phone, so there is nothing to
            // switch to and a picker with one entry is pointless: hide.
            try {
                requestHideSelf(0);
            } catch (Throwable t) {
                Log.w(TAG, "hide", t);
            }
            return;
        }
        switchingAway = true;
        try {
            // The framework remembers which input method was in use before
            // this one, which is the keyboard whose voice key switched to us.
            switchToPreviousInputMethod();
        } catch (Throwable t) {
            Log.w(TAG, "previous ime", t);
        }
        if (main != null) {
            main.postDelayed(this::nudgeNextIme, 450);
        }
    }

    private boolean otherImeAvailable() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm == null) {
                return false;
            }
            List<InputMethodInfo> imes = imm.getEnabledInputMethodList();
            return imes != null && imes.size() > 1;
        } catch (Throwable t) {
            return false;
        }
    }

    /** The gear: the app, where the pack, the language and the queue live. */
    private void openApp() {
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            Log.w(TAG, "open app", t);
        }
    }

    /** Hardware back does what the arrow does, when there is somewhere to go. */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && otherImeAvailable()) {
            goBack();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private boolean weAreCurrentIme() {
        try {
            String cur = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.DEFAULT_INPUT_METHOD);
            return cur != null && cur.startsWith(getPackageName() + "/");
        } catch (Throwable t) {
            return false;
        }
    }

    /** Nothing recorded as previous: cycle instead of leaving the user stuck. */
    private void nudgeNextIme() {
        if (!weAreCurrentIme()) {
            return;
        }
        try {
            switchToNextInputMethod(false);
        } catch (Throwable t) {
            Log.w(TAG, "next ime", t);
        }
        if (main != null) {
            main.postDelayed(this::askForIme, 450);
        }
    }

    private void askForIme() {
        if (!weAreCurrentIme()) {
            return;
        }
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showInputMethodPicker();
            }
        } catch (Throwable t) {
            Log.w(TAG, "picker", t);
        }
    }

    private void updateMicVisual() {
        if (mic == null) {
            return;
        }
        mic.setBackgroundResource(listening ? R.drawable.bg_ime_mic_on : R.drawable.bg_ime_mic);
        mic.setImageTintList(ColorStateList.valueOf(
                listening ? 0xFFFFFFFF : getColor(R.color.brand)));
    }

    private void showIdle() {
        if (state == null) {
            return;
        }
        if (!ModelStore.hasVad(this)) {
            state.setText(R.string.ime_no_model);
        } else if (ModelStore.packs(this).isEmpty()) {
            state.setText(R.string.ime_no_model);
        } else {
            state.setText(R.string.ime_speak_now);
        }
    }

}
