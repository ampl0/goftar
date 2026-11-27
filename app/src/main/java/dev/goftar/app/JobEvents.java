package dev.goftar.app;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A one-line event bus between the queue service (which runs on its own
 * thread) and whatever screen is open. Screens poll on resume as well, so a
 * missed event only costs a redraw, never state.
 */
public final class JobEvents {

    private static final CopyOnWriteArrayList<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private JobEvents() {
    }

    public static void add(Runnable listener) {
        LISTENERS.add(listener);
    }

    public static void remove(Runnable listener) {
        LISTENERS.remove(listener);
    }

    /** Any thread. Listeners run on the main thread. */
    public static void post() {
        MAIN.post(() -> {
            for (Runnable r : LISTENERS) {
                try {
                    r.run();
                } catch (Throwable ignored) {
                    // a dead screen must not stop the queue
                }
            }
        });
    }
}
