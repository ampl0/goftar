package dev.goftar.app;

import android.app.Application;

/**
 * Copies a built-in model pack into the app's private storage before any
 * screen, service or keyboard can ask for it.
 *
 * Only the "bundled" flavor ships files in assets/models; the other flavors
 * finish this step immediately, so the app behaves exactly as before.
 */
public class GoftarApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        ModelStore.dir(this);
        ModelStore.startBundled(this);
    }
}
