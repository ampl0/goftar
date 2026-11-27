package dev.goftar.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The remote list of model packs.
 *
 * Packs are published as GitHub release assets next to a small
 * {@code model-catalog.json} that names them. The app fetches that JSON (or a
 * URL the user pastes in Settings) and shows the packs it describes; nothing
 * is downloaded until the user taps one, and a pack is only accepted after its
 * size and, when the catalog pins one, its SHA-256 match.
 *
 * The catalog format is documented in docs/MODELS.md:
 *
 * <pre>
 * { "version": 1,
 *   "packs": [ { "name": "Persian", "file": "fa.tzf", "langs": "fa",
 *                "size": 34619123, "sha256": "…", "url": "https://…/fa.tzf" } ],
 *   "components": [ { "name": "Voice activity detector", "file": "silero_vad.onnx",
 *                     "size": 2327524, "sha256": "…", "url": "https://…" } ] }
 * </pre>
 */
public final class ModelCatalog {

    /**
     * The repository that publishes the packs. Change this one line after
     * creating your own fork — it is the only place the app knows where model
     * packs live.
     */
    public static final String REPO = "ampl0/goftar";

    /** Read with a plain GET so raw.githubusercontent.com works too. */
    public static final String DEFAULT_URL =
            "https://raw.githubusercontent.com/" + REPO + "/main/model-catalog.json";

    private ModelCatalog() {
    }

    /** One downloadable file plus the words the UI uses to describe it. */
    public static final class Entry {
        public final String name;
        public final String file;
        public final String langs;
        public final String sha256;
        public final String url;
        public final long bytes;
        public final boolean vad;

        Entry(String name, String file, String langs, String sha256, String url,
              long bytes, boolean vad) {
            this.name = name;
            this.file = file;
            this.langs = langs;
            this.sha256 = sha256;
            this.url = url;
            this.bytes = bytes;
            this.vad = vad;
        }

        public String sizeLabel() {
            if (bytes <= 0) {
                return "";
            }
            return String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0);
        }
    }

    /** Fetches and parses the catalog at {@code url}. Blocking: call off the UI thread. */
    public static List<Entry> fetch(String url) throws IOException {
        String json = get(url);
        List<Entry> out = new ArrayList<>();
        try {
            JSONObject root = new JSONObject(json);
            read(root.optJSONArray("packs"), out, false);
            read(root.optJSONArray("components"), out, true);
        } catch (Exception e) {
            throw new IOException("the catalog is not valid JSON: " + e.getMessage());
        }
        if (out.isEmpty()) {
            throw new IOException("the catalog lists no files");
        }
        return out;
    }

    private static void read(JSONArray array, List<Entry> out, boolean components) {
        if (array == null) {
            return;
        }
        for (int i = 0; i < array.length(); i++) {
            JSONObject o = array.optJSONObject(i);
            if (o == null) {
                continue;
            }
            String file = o.optString("file", "");
            String link = o.optString("url", "");
            if (file.isEmpty() || link.isEmpty()) {
                continue;
            }
            boolean vad = components || ModelStore.VAD.equals(file) || ModelStore.LID.equals(file);
            out.add(new Entry(
                    o.optString("name", file),
                    file,
                    o.optString("langs", ""),
                    o.optString("sha256", ""),
                    link,
                    o.optLong("size", 0),
                    vad));
        }
    }

    /** Plain GET with redirects followed (GitHub releases redirect to S3). */
    public static String get(String url) throws IOException {
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) {
                buf.write(b, 0, n);
            }
            return buf.toString(StandardCharsets.UTF_8.name());
        } finally {
            c.disconnect();
        }
    }

    static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20_000);
        c.setReadTimeout(30_000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("Accept", "application/json, application/octet-stream");
        c.setRequestProperty("User-Agent", "goftar-android");
        int code = c.getResponseCode();
        if (code < 200 || code >= 300) {
            c.disconnect();
            throw new IOException("HTTP " + code + " for " + url);
        }
        return c;
    }

    /** The URL the app should use: the user's override, else the default. */
    public static String url(Context context) {
        String custom = new Prefs(context).catalogUrl();
        return custom == null || custom.trim().isEmpty() ? DEFAULT_URL : custom.trim();
    }
}
