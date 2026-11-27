package dev.goftar.app;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.security.MessageDigest;

/**
 * Downloads one catalog entry into the model directory.
 *
 * The file lands as {@code <name>.part} and is only renamed into place after
 * the byte count (and the SHA-256, when the catalog pins one) matches, so a
 * cancelled or interrupted download can never leave a pack that looks
 * installed but fails to load. {@link ModelStore#adopt} repeats the container
 * check on the finished file.
 */
public final class ModelDownloader {

    private static final String TAG = "goftar";

    public interface Listener {
        void progress(long done, long total);

        void done(File file);

        void error(String message);
    }

    private final Thread thread;
    private volatile boolean cancelled;
    private volatile HttpURLConnection connection;

    private ModelDownloader(Thread thread) {
        this.thread = thread;
    }

    public static ModelDownloader start(final Context context, final ModelCatalog.Entry entry,
                                        final Listener listener) {
        final ModelDownloader d = new ModelDownloader(null);
        Thread t = new Thread(() -> d.run(context.getApplicationContext(), entry, listener),
                "goftar-download");
        t.start();
        return d;
    }

    public void cancel() {
        cancelled = true;
        HttpURLConnection c = connection;
        if (c != null) {
            try {
                c.disconnect();
            } catch (Throwable ignored) {
                // the read loop notices the flag anyway
            }
        }
        thread.interrupt();
    }

    private void run(Context context, ModelCatalog.Entry entry, Listener listener) {
        File dir = ModelStore.dir(context);
        File part = new File(dir, entry.file + ".part");
        File out = new File(dir, entry.file);
        //noinspection ResultOfMethodCallIgnored
        part.delete();
        ModelStore.log(context, "download " + entry.file + " from " + entry.url);
        try {
            connection = ModelCatalog.open(entry.url);
            long total = connection.getContentLengthLong();
            if (total <= 0 && entry.bytes > 0) {
                total = entry.bytes;
            }
            MessageDigest md = entry.sha256.isEmpty() ? null : MessageDigest.getInstance("SHA-256");
            long done = 0;
            long lastReport = 0;
            try (InputStream in = connection.getInputStream();
                 OutputStream os = new FileOutputStream(part)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelled) {
                        throw new InterruptedException();
                    }
                    os.write(buf, 0, n);
                    if (md != null) {
                        md.update(buf, 0, n);
                    }
                    done += n;
                    long now = System.currentTimeMillis();
                    if (now - lastReport > 250) {
                        lastReport = now;
                        listener.progress(done, total);
                    }
                }
                os.flush();
            }
            if (cancelled) {
                throw new InterruptedException();
            }
            listener.progress(done, total > 0 ? total : done);
            if (entry.bytes > 0 && done != entry.bytes) {
                throw new IOException("expected " + entry.bytes + " bytes, got " + done);
            }
            if (md != null) {
                String actual = hex(md.digest());
                if (!actual.equalsIgnoreCase(entry.sha256)) {
                    throw new IOException("checksum mismatch: the download is corrupt");
                }
            }
            File installed = ModelStore.adopt(context, part, entry.file);
            ModelStore.log(context, "downloaded " + entry.file + " (" + installed.length() + " bytes)");
            listener.done(installed);
        } catch (InterruptedException e) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            ModelStore.log(context, "download cancelled " + entry.file);
        } catch (Throwable t) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            Log.w(TAG, "download failed", t);
            ModelStore.log(context, "download failed " + entry.file + ": " + t.getMessage());
            listener.error(t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
        } finally {
            HttpURLConnection c = connection;
            connection = null;
            if (c != null) {
                c.disconnect();
            }
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xf, 16));
            sb.append(Character.forDigit(b & 0xf, 16));
        }
        return sb.toString();
    }
}
