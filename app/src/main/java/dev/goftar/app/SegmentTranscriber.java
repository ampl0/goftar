package dev.goftar.app;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.List;

/**
 * Runs the recognizer over the cut plan, one bounded window at a time.
 *
 * Everything here runs on the service's single engine thread: the tinyasr C
 * API is not thread-safe per models object, and the whole design keeps that
 * promise in one place. Results are handed to a {@link Sink}, which persists
 * them, so a killed process loses at most the segment in flight.
 */
public final class SegmentTranscriber {

    private static final String TAG = "tinyasr";
    private static final int RATE = 16000;

    public interface Sink {
        /** Final words of segment {@code seg}, with absolute timestamps. */
        void words(int seg, JSONArray words);

        /** Progress after a piece, so the UI can move without waiting. */
        void progress(int doneSegments, int totalSegments, long processedMs);

        boolean cancelled();
    }

    public static final class Stats {
        public int processed;
        public long audioMs;
        public String warning;
    }

    public static final class CancelledException extends Exception {
        CancelledException() {
            super("cancelled");
        }
    }

    private SegmentTranscriber() {
    }

    public static Stats transcribe(long models, File pcm, List<Segmenter.Segment> segments,
                                   String langs, int beam, int startSeg, Sink sink)
            throws Exception {
        Stats stats = new Stats();
        int total = segments.size();
        int warnings = 0;
        StringBuilder warning = new StringBuilder();
        for (int i = Math.max(0, startSeg); i < total; i++) {
            if (sink.cancelled()) {
                throw new CancelledException();
            }
            Segmenter.Segment raw = segments.get(i);
            if (raw.silent || raw.frames < RATE / 4) {
                // Nothing to recognize; still counts as progress, and keeps
                // the timeline intact for the next segment.
                sink.words(i, new JSONArray());
                sink.progress(i + 1, total, processedAudio(segments, i + 1));
                continue;
            }
            Segmenter.Segment seg = Segmenter.trim(pcm, raw);
            try {
                JSONArray words = pass(models, pcm, seg, langs, beam, 0);
                sink.words(i, words);
                stats.processed++;
            } catch (CancelledException e) {
                throw e;
            } catch (Throwable t) {
                // A window that the engine cannot finish is split and retried;
                // if it still fails, the job goes on. One bad minute must not
                // throw away an hour of work.
                Log.w(TAG, "segment " + i + " failed, retrying smaller", t);
                try {
                    JSONArray words = splitPass(models, pcm, seg, langs, beam, 1);
                    sink.words(i, words);
                    stats.processed++;
                    warnings++;
                } catch (CancelledException e) {
                    throw e;
                } catch (Throwable t2) {
                    Log.e(TAG, "segment " + i + " skipped", t2);
                    warnings++;
                    if (warning.length() > 0) {
                        warning.append("; ");
                    }
                    warning.append("segment ").append(i + 1).append(" skipped");
                    sink.words(i, new JSONArray());
                }
            }
            stats.audioMs = processedAudio(segments, i + 1);
            sink.progress(i + 1, total, stats.audioMs);
        }
        if (warnings > 0) {
            stats.warning = warnings == 1 ? warning.toString()
                    : warnings + " segments had trouble (" + warning + ")";
        }
        return stats;
    }

    private static long processedAudio(List<Segmenter.Segment> segments, int done) {
        long frames = 0;
        for (int i = 0; i < done && i < segments.size(); i++) {
            frames += segments.get(i).frames;
        }
        return frames * 1000L / RATE;
    }

    private static JSONArray pass(long models, File pcm, Segmenter.Segment seg, String langs,
                                  int beam, int depth) throws Exception {
        float[] audio = read(pcm, seg);
        if (audio.length == 0) {
            return new JSONArray();
        }
        double offset = seg.startFrame / (double) RATE;
        long fh = TinyAsr.nativeFileNew(models, audio, audio.length, langs, beam);
        if (fh == 0) {
            throw new IllegalStateException("the engine rejected language '" + langs + "'");
        }
        JSONArray out = new JSONArray();
        try {
            String chunk;
            while ((chunk = TinyAsr.nativeFileNext(fh)) != null) {
                out = merge(out, chunk, offset);
            }
        } finally {
            TinyAsr.nativeFileFree(fh);
        }
        return out;
    }

    private static JSONArray splitPass(long models, File pcm, Segmenter.Segment seg,
                                       String langs, int beam, int depth) throws Exception {
        if (depth > 3 || seg.frames < RATE / 2) {
            // Last resort: the smallest piece still failed. Return nothing
            // rather than lose the rest of the queue.
            return new JSONArray();
        }
        int half = (seg.frames / 2 / 1600) * 1600;
        if (half < 1600) {
            half = seg.frames / 2;
        }
        Segmenter.Segment a = new Segmenter.Segment(seg.startFrame, half, false);
        Segmenter.Segment b = new Segmenter.Segment(seg.startFrame + half,
                seg.frames - half, false);
        JSONArray out = passOrSplit(models, pcm, a, langs, beam, depth);
        JSONArray second = passOrSplit(models, pcm, b, langs, beam, depth);
        return merge(out, second);
    }

    private static JSONArray passOrSplit(long models, File pcm, Segmenter.Segment seg,
                                         String langs, int beam, int depth) throws Exception {
        try {
            return pass(models, pcm, seg, langs, beam, depth);
        } catch (CancelledException e) {
            throw e;
        } catch (Throwable t) {
            return splitPass(models, pcm, seg, langs, beam, depth + 1);
        }
    }

    private static JSONArray merge(JSONArray out, String chunkJson, double offset)
            throws Exception {
        if (chunkJson == null || chunkJson.length() <= 2) {
            return out;
        }
        JSONArray arr = new JSONArray(chunkJson);
        return merge(out, arr, offset);
    }

    private static JSONArray merge(JSONArray out, JSONArray arr) {
        for (int i = 0; i < arr.length(); i++) {
            JSONObject w = arr.optJSONObject(i);
            if (w != null) {
                out.put(w);
            }
        }
        return out;
    }

    private static JSONArray merge(JSONArray out, JSONArray arr, double offset) throws Exception {
        for (int i = 0; i < arr.length(); i++) {
            JSONObject w = arr.optJSONObject(i);
            if (w == null) {
                continue;
            }
            String t = w.optString("text", "");
            if (t.isEmpty()) {
                continue;
            }
            JSONObject o = new JSONObject();
            o.put("text", t);
            o.put("start", w.optDouble("start", 0) + offset);
            o.put("end", w.optDouble("end", 0) + offset);
            o.put("join", w.optBoolean("join", false));
            out.put(o);
        }
        return out;
    }

    private static float[] read(File pcm, Segmenter.Segment seg) throws Exception {
        int samples = seg.frames;
        float[] out = new float[samples];
        byte[] buf = new byte[Math.min(1 << 16, samples * 2)];
        try (RandomAccessFile raf = new RandomAccessFile(pcm, "r")) {
            raf.seek(seg.startFrame * 2);
            int done = 0;
            while (done < samples) {
                int want = Math.min(buf.length, (samples - done) * 2);
                int got = raf.read(buf, 0, want);
                if (got <= 0) {
                    break;
                }
                int n = got / 2;
                for (int i = 0; i < n; i++) {
                    short s = (short) ((buf[2 * i] & 0xff) | (buf[2 * i + 1] << 8));
                    out[done + i] = s / 32768f;
                }
                done += n;
            }
            if (done < samples) {
                float[] trimmed = new float[done];
                System.arraycopy(out, 0, trimmed, 0, done);
                return trimmed;
            }
        }
        return out;
    }
}
