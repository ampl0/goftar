package dev.goftar.app;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * The queue on disk: one directory per job with
 *
 * <pre>
 *   job.json       state, settings, progress
 *   audio.pcm      16 kHz mono PCM16 of the whole source (streamed while decoding)
 *   segments.json  the cut plan, so a resumed run segments identically
 *   words.jsonl    one line per finished segment: {"seg":n,"words":[...]}
 * </pre>
 *
 * Nothing is kept in memory between steps, which is what makes a two-hour file
 * as safe as a two-minute one.
 */
public final class JobStore {

    private static final String TAG = "tinyasr";

    public static final String JOB = "job.json";
    public static final String AUDIO = "audio.pcm";
    public static final String SEGMENTS = "segments.json";
    public static final String WORDS = "words.jsonl";

    private JobStore() {
    }

    public static File root(Context context) {
        File dir = new File(context.getFilesDir(), "jobs");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            Log.w(TAG, "cannot create " + dir);
        }
        return dir;
    }

    public static File dir(Context context, String id) {
        return new File(root(context), id);
    }

    public static File audioFile(Context context, String id) {
        return new File(dir(context, id), AUDIO);
    }

    public static File wordsFile(Context context, String id) {
        return new File(dir(context, id), WORDS);
    }

    public static File segmentsFile(Context context, String id) {
        return new File(dir(context, id), SEGMENTS);
    }

    public static Job create(Context context, String name, String uri, String packPath,
                             String lang, int beam, int segmentSec) {
        Job job = new Job();
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        job.id = stamp + "-" + Math.abs((name + uri + System.nanoTime()).hashCode() % 1000);
        job.name = name;
        job.uri = uri;
        job.packPath = packPath;
        job.lang = lang;
        job.beam = beam;
        job.segmentSec = segmentSec;
        job.createdAt = System.currentTimeMillis();
        job.state = Job.QUEUED;
        File d = dir(context, job.id);
        if (!d.isDirectory() && !d.mkdirs()) {
            Log.w(TAG, "cannot create job dir " + d);
        }
        save(context, job);
        return job;
    }

    public static void save(Context context, Job job) {
        File d = dir(context, job.id);
        if (!d.isDirectory() && !d.mkdirs()) {
            Log.w(TAG, "cannot create job dir " + d);
            return;
        }
        File tmp = new File(d, JOB + ".part");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            w.write(job.toJson().toString());
        } catch (IOException e) {
            Log.w(TAG, "cannot save " + job.id, e);
            return;
        }
        File out = new File(d, JOB);
        //noinspection ResultOfMethodCallIgnored
        out.delete();
        if (!tmp.renameTo(out)) {
            Log.w(TAG, "cannot rename " + tmp);
        }
    }

    public static Job load(Context context, String id) {
        File f = new File(dir(context, id), JOB);
        if (!f.isFile()) {
            return null;
        }
        try {
            String json = readText(f);
            return Job.fromJson(new JSONObject(json));
        } catch (Exception e) {
            Log.w(TAG, "cannot read " + f, e);
            return null;
        }
    }

    public static List<Job> list(Context context) {
        List<Job> out = new ArrayList<>();
        File[] dirs = root(context).listFiles();
        if (dirs == null) {
            return out;
        }
        for (File d : dirs) {
            if (!d.isDirectory()) {
                continue;
            }
            Job j = load(context, d.getName());
            if (j != null) {
                out.add(j);
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(b.createdAt, a.createdAt));
        return out;
    }

    /** The oldest job that has not started yet, or null. */
    public static Job nextQueued(Context context) {
        Job best = null;
        for (Job j : list(context)) {
            if (Job.QUEUED.equals(j.state)) {
                if (best == null || j.createdAt < best.createdAt) {
                    best = j;
                }
            }
        }
        return best;
    }

    public static void delete(Context context, String id) {
        File dir = dir(context, id);
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
        //noinspection ResultOfMethodCallIgnored
        dir.delete();
    }

    /** Keeps only jobs that are still queued or running (used by "clear finished"). */
    public static void clearFinished(Context context) {
        for (Job j : list(context)) {
            if (j.isFinished()) {
                delete(context, j.id);
            }
        }
    }

    // --- words ---------------------------------------------------------------

    public static void appendWords(Context context, String id, int seg, JSONArray words) {
        if (words == null || words.length() == 0) {
            return;
        }
        File f = wordsFile(context, id);
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8)) {
            JSONObject line = new JSONObject();
            line.put("seg", seg);
            line.put("words", words);
            w.write(line.toString());
            w.write('\n');
        } catch (Exception e) {
            Log.w(TAG, "cannot append words", e);
        }
    }

    public static List<Captions.Word> readWords(Context context, String id) {
        List<Captions.Word> out = new ArrayList<>();
        File f = wordsFile(context, id);
        if (!f.isFile()) {
            return out;
        }
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().isEmpty()) {
                    continue;
                }
                try {
                    JSONObject o = new JSONObject(line);
                    int seg = o.optInt("seg", 0);
                    JSONArray arr = o.optJSONArray("words");
                    if (arr == null) {
                        continue;
                    }
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject w = arr.optJSONObject(i);
                        if (w == null) {
                            continue;
                        }
                        String t = w.optString("text", "");
                        if (t.isEmpty()) {
                            continue;
                        }
                        out.add(new Captions.Word(t, w.optDouble("start", 0),
                                w.optDouble("end", 0), w.optBoolean("join", false), seg));
                    }
                } catch (Exception ignored) {
                    // a torn last line after a kill: skip it
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "cannot read words", e);
        }
        return out;
    }

    public static String text(Context context, String id) {
        return Captions.text(readWords(context, id));
    }

    /** Drops words of segments at or after {@code seg} (resume after a kill). */
    public static void truncateFromSegment(Context context, String id, int seg) {
        File f = wordsFile(context, id);
        if (!f.isFile()) {
            return;
        }
        List<String> keep = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().isEmpty()) {
                    continue;
                }
                try {
                    if (new JSONObject(line).optInt("seg", 0) < seg) {
                        keep.add(line);
                    }
                } catch (Exception ignored) {
                    // torn line
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "cannot read words for truncate", e);
            return;
        }
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
            for (String line : keep) {
                w.write(line);
                w.write('\n');
            }
        } catch (IOException e) {
            Log.w(TAG, "cannot rewrite words", e);
        }
    }

    // --- helpers -------------------------------------------------------------

    public static String displayName(Context context, Uri uri) {
        try (Cursor cur = context.getContentResolver()
                .query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                String name = cur.getString(0);
                if (name != null && !name.trim().isEmpty()) {
                    return name;
                }
            }
        } catch (Exception ignored) {
            // fall through
        }
        String last = uri.getLastPathSegment();
        return last == null ? "audio" : last;
    }

    public static String readText(File f) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            char[] buf = new char[8192];
            int n;
            while ((n = r.read(buf)) > 0) {
                sb.append(buf, 0, n);
            }
        }
        return sb.toString();
    }
}
