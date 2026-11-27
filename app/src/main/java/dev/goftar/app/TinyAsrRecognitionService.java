package dev.goftar.app;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Exposes the engine as the phone's speech recognizer, so any app that uses
 * {@code SpeechRecognizer} (keyboards, search boxes, assistants) can dictate
 * offline. The user selects it in Settings → System → Languages → Speech.
 *
 * One session runs on one HandlerThread, and every native call for its models,
 * session and microphone chunks happens there — the C API is not thread-safe
 * per object, and microphone callbacks arrive on their own thread.
 */
public class TinyAsrRecognitionService extends RecognitionService {

    private static final String TAG = "tinyasr";
    private static final long MAX_MS = 60_000;
    private static final long STOP_AFTER_SILENCE_MS = 4_000;

    private volatile Session active;

    @Override
    public void onCreate() {
        super.onCreate();
        ModelStore.dir(this);
    }

    @Override
    protected void onStartListening(Intent recognizerIntent, Callback callback) {
        final String lang = pickLanguage(recognizerIntent);
        final Session session = new Session(callback);
        active = session;
        new Thread(() -> session.run(lang), "tinyasr-stt").start();
    }

    @Override
    protected void onStopListening(Callback callback) {
        Session s = active;
        if (s != null) {
            s.stop = true;
        }
    }

    @Override
    protected void onCancel(Callback callback) {
        Session s = active;
        if (s != null) {
            s.discard = true;
            s.stop = true;
        }
        active = null;
    }

    private static String pickLanguage(Intent intent) {
        String tag = intent == null ? null : intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE);
        if (tag == null) {
            return "";
        }
        int dash = tag.indexOf('-');
        if (dash > 0) {
            tag = tag.substring(0, dash);
        }
        int underscore = tag.indexOf('_');
        if (underscore > 0) {
            tag = tag.substring(0, underscore);
        }
        return tag.toLowerCase(Locale.ROOT);
    }

    private final class Session {
        final Callback callback;
        volatile boolean stop;
        volatile boolean discard;
        volatile long lastActivity;
        volatile long models;
        volatile long session;
        volatile String committed = "";
        volatile String partial = "";

        Session(Callback callback) {
            this.callback = callback;
        }

        void run(String lang) {
            HandlerThread engineThread = new HandlerThread("tinyasr-stt-engine");
            engineThread.start();
            Handler engine = new Handler(engineThread.getLooper());
            MicCapture mic = new MicCapture();
            CountDownLatch init = new CountDownLatch(1);
            try {
                engine.post(() -> {
                    try {
                        ModelStore.awaitBundled(10_000);
                        File pack = firstPack();
                        if (pack == null || !ModelStore.hasVad(TinyAsrRecognitionService.this)) {
                            return;
                        }
                        models = TinyAsr.load(pack.getAbsolutePath(),
                                ModelStore.vad(TinyAsrRecognitionService.this).getAbsolutePath());
                        if (models == 0) {
                            return;
                        }
                        boolean fixed = !lang.isEmpty() && hasLang(models, lang);
                        session = TinyAsr.nativeSessionNew(models, fixed ? lang : null,
                                fixed ? lang : null, 1);
                    } catch (Throwable t) {
                        Log.e(TAG, "init", t);
                    } finally {
                        init.countDown();
                    }
                });
                init.await(60, TimeUnit.SECONDS);
                if (session == 0) {
                    callback.error(SpeechRecognizer.ERROR_SERVER);
                    return;
                }
                callback.readyForSpeech(new Bundle());
                callback.beginningOfSpeech();
                lastActivity = SystemClock.elapsedRealtime();

                mic.start((pcm, length, level) -> {
                    if (stop || session == 0) {
                        return;
                    }
                    final float[] f = Engine.pcm16ToFloat(pcm, length);
                    engine.post(() -> {
                        try {
                            if (session != 0 && !discard) {
                                if (apply(TinyAsr.nativeSessionPush(session, f, f.length))) {
                                    lastActivity = SystemClock.elapsedRealtime();
                                    emitPartial();
                                }
                            }
                        } catch (Throwable t) {
                            Log.e(TAG, "push", t);
                        }
                    });
                });

                long start = SystemClock.elapsedRealtime();
                while (!stop) {
                    if (SystemClock.elapsedRealtime() - start > MAX_MS) {
                        break;
                    }
                    if (SystemClock.elapsedRealtime() - lastActivity > STOP_AFTER_SILENCE_MS) {
                        break;
                    }
                    Thread.sleep(100);
                }
                mic.stop();
                if (discard) {
                    return;
                }
                CountDownLatch fin = new CountDownLatch(1);
                engine.post(() -> {
                    try {
                        if (session != 0) {
                            apply(TinyAsr.nativeSessionFinish(session));
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "finish", t);
                    } finally {
                        fin.countDown();
                    }
                });
                fin.await(30, TimeUnit.SECONDS);

                Bundle result = new Bundle();
                ArrayList<String> list = new ArrayList<>();
                String text = (committed + " " + partial).trim();
                list.add(text);
                result.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, list);
                result.putFloatArray(SpeechRecognizer.CONFIDENCE_SCORES,
                        new float[]{text.isEmpty() ? 0f : 1f});
                callback.results(result);
                callback.endOfSpeech();
            } catch (Throwable t) {
                Log.e(TAG, "recognition failed", t);
                if (!discard) {
                    try {
                        callback.error(SpeechRecognizer.ERROR_CLIENT);
                    } catch (Throwable ignored) {
                        // the client is gone
                    }
                }
            } finally {
                mic.stop();
                CountDownLatch free = new CountDownLatch(1);
                engine.post(() -> {
                    try {
                        if (session != 0) {
                            TinyAsr.nativeSessionFree(session);
                            session = 0;
                        }
                        if (models != 0) {
                            TinyAsr.nativeFree(models);
                            models = 0;
                        }
                    } finally {
                        free.countDown();
                    }
                });
                try {
                    free.await(20, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                engineThread.quitSafely();
                active = null;
            }
        }

        private void emitPartial() {
            String p = partial;
            if (p.isEmpty()) {
                return;
            }
            Bundle b = new Bundle();
            b.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,
                    new ArrayList<>(List.of((committed + " " + p).trim())));
            try {
                callback.partialResults(b);
            } catch (Throwable t) {
                Log.w(TAG, "partial", t);
            }
        }

        private boolean apply(String json) throws Exception {
            if (json == null || json.length() <= 2) {
                return false;
            }
            final boolean[] changed = {false};
            final StringBuilder c = new StringBuilder(committed);
            final String[] p = {partial};
            Transcript.dispatch(json, new Transcript.Sink() {
                @Override
                public void commit(String text) {
                    if (c.length() > 0) {
                        c.append(' ');
                    }
                    c.append(text);
                    changed[0] = true;
                }

                @Override
                public void partial(String text) {
                    if (!text.equals(p[0])) {
                        changed[0] = true;
                    }
                    p[0] = text;
                }

                @Override
                public void language(String l) {
                    // the pinned language stays
                }
            });
            committed = c.toString();
            partial = p[0];
            return changed[0];
        }
    }

    private static boolean hasLang(long models, String code) {
        int n = TinyAsr.nativeLangCount(models);
        for (int i = 0; i < n; i++) {
            String c = TinyAsr.nativeLang(models, i);
            if (c != null && c.equalsIgnoreCase(code)) {
                return true;
            }
        }
        return false;
    }

    private File firstPack() {
        List<File> packs = ModelStore.packs(this);
        return packs.isEmpty() ? null : packs.get(0);
    }

    /** Convenience used by MainActivity to describe the current selection. */
    public static String describe(Context context) {
        List<File> packs = ModelStore.packs(context);
        return packs.isEmpty() ? "no packs" : packs.get(0).getName();
    }
}
