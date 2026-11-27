package dev.goftar.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Cuts a long recording into fixed-memory windows at the quietest point.
 *
 * Two purposes:
 *  - the recognizer's whole-file pass allocates in proportion to the audio it
 *    is given, and a 12-minute file needed a 280 MB allocation and died. A
 *    20–30 s window is a couple of megabytes.
 *  - silence is skipped instead of decoded, which is where a lot of the speed
 *    on real recordings (meetings, lectures) comes from.
 *
 * Around 100 ms blocks are enough: speech inside a block raises its RMS far
 * above the floor, so a cut lands in a real pause.
 */
public final class Segmenter {

    private static final int BLOCK = 1600; // 100 ms at 16 kHz
    /** ~-44 dBFS; below this a block is treated as silence. */
    private static final float SILENCE = 0.006f;

    public static final class Segment {
        public final long startFrame;
        public final int frames;
        public final boolean silent;

        Segment(long startFrame, int frames, boolean silent) {
            this.startFrame = Math.max(0, startFrame);
            this.frames = Math.max(0, frames);
            this.silent = silent;
        }
    }

    private Segmenter() {
    }

    /** One pass over the PCM file: block energies, then cut points. */
    public static List<Segment> scan(File pcm, long totalFrames, int targetSec) throws IOException {
        float[] rms = energies(pcm, totalFrames);
        int blocks = rms.length;
        int target = Math.max(8, targetSec * 10);
        int minLen = 20; // 2 s
        List<Segment> out = new ArrayList<>();
        int cursor = 0;
        while (cursor < blocks) {
            if (blocks - cursor <= target + minLen / 2) {
                out.add(make(rms, cursor, blocks));
                break;
            }
            int ideal = Math.min(blocks, cursor + target);
            int from = Math.max(cursor + minLen, ideal - 30);
            int cut = ideal;
            float best = Float.MAX_VALUE;
            // Prefer a genuinely quiet block in the last three seconds before
            // the target; otherwise the quietest one available.
            for (int i = ideal; i >= from; i--) {
                if (rms[i - 1] < SILENCE) {
                    cut = i;
                    best = -1;
                    break;
                }
                if (rms[i - 1] < best) {
                    best = rms[i - 1];
                    cut = i;
                }
            }
            if (cut <= cursor) {
                cut = ideal;
            }
            out.add(make(rms, cursor, cut));
            cursor = cut;
        }
        // Fold a sub-second tail into the previous segment.
        if (out.size() > 1) {
            Segment last = out.get(out.size() - 1);
            if (last.frames < BLOCK) {
                Segment prev = out.get(out.size() - 2);
                out.remove(out.size() - 1);
                out.remove(out.size() - 1);
                out.add(new Segment(prev.startFrame, prev.frames + last.frames,
                        prev.silent && last.silent));
            }
        }
        return out;
    }

    private static Segment make(float[] rms, int fromBlock, int toBlock) {
        boolean silent = true;
        for (int i = fromBlock; i < toBlock && i < rms.length; i++) {
            if (rms[i] >= SILENCE) {
                silent = false;
                break;
            }
        }
        return new Segment((long) fromBlock * BLOCK, (toBlock - fromBlock) * BLOCK, silent);
    }

    private static float[] energies(File pcm, long totalFrames) throws IOException {
        int blocks = (int) Math.max(1, (totalFrames + BLOCK - 1) / BLOCK);
        float[] rms = new float[blocks];
        byte[] buf = new byte[BLOCK * 2];
        try (InputStream in = new BufferedInputStream(new FileInputStream(pcm), 1 << 18)) {
            int b = 0;
            while (b < blocks) {
                int want = Math.min(buf.length, (int) Math.min(Integer.MAX_VALUE,
                        (totalFrames - (long) b * BLOCK) * 2));
                if (want <= 0) {
                    break;
                }
                int got = 0;
                while (got < want) {
                    int n = in.read(buf, got, want - got);
                    if (n < 0) {
                        break;
                    }
                    got += n;
                }
                int samples = got / 2;
                if (samples == 0) {
                    break;
                }
                double sum = 0;
                for (int i = 0; i < samples; i++) {
                    short s = (short) ((buf[2 * i] & 0xff) | (buf[2 * i + 1] << 8));
                    double x = s / 32768.0;
                    sum += x * x;
                }
                rms[b] = (float) Math.sqrt(sum / samples);
                b++;
            }
        }
        return rms;
    }

    /**
     * Shrinks a segment to its speech plus 200 ms of context. Returns the same
     * segment when no usable trim is found, so nothing is ever lost.
     */
    public static Segment trim(File pcm, Segment s) {
        try {
            int first = -1;
            int last = -1;
            byte[] buf = new byte[BLOCK * 2];
            try (InputStream in = new BufferedInputStream(new FileInputStream(pcm), 1 << 16)) {
                skipFully(in, s.startFrame * 2);
                int blocks = (s.frames + BLOCK - 1) / BLOCK;
                for (int b = 0; b < blocks; b++) {
                    int want = (int) Math.min(buf.length, (s.frames - (long) b * BLOCK) * 2);
                    if (want <= 0) {
                        break;
                    }
                    int got = readFully(in, buf, want);
                    int samples = got / 2;
                    if (samples == 0) {
                        break;
                    }
                    double sum = 0;
                    for (int i = 0; i < samples; i++) {
                        short v = (short) ((buf[2 * i] & 0xff) | (buf[2 * i + 1] << 8));
                        double x = v / 32768.0;
                        sum += x * x;
                    }
                    if (Math.sqrt(sum / samples) >= SILENCE) {
                        if (first < 0) {
                            first = b;
                        }
                        last = b;
                    }
                }
            }
            if (first < 0) {
                return s;
            }
            first = Math.max(0, first - 2);
            last = Math.min((s.frames + BLOCK - 1) / BLOCK - 1, last + 2);
            long start = s.startFrame + (long) first * BLOCK;
            int frames = (int) Math.min(s.frames - (long) first * BLOCK,
                    (long) (last - first + 1) * BLOCK);
            if (frames <= 0) {
                return s;
            }
            return new Segment(start, frames, false);
        } catch (IOException e) {
            return s;
        }
    }

    private static void skipFully(InputStream in, long bytes) throws IOException {
        long left = bytes;
        while (left > 0) {
            long n = in.skip(left);
            if (n <= 0) {
                break;
            }
            left -= n;
        }
    }

    private static int readFully(InputStream in, byte[] buf, int want) throws IOException {
        int got = 0;
        while (got < want) {
            int n = in.read(buf, got, want - got);
            if (n < 0) {
                break;
            }
            got += n;
        }
        return got;
    }

    // --- plan persistence ----------------------------------------------------

    public static void save(File f, List<Segment> segments) throws Exception {
        JSONArray arr = new JSONArray();
        for (Segment s : segments) {
            JSONObject o = new JSONObject();
            o.put("start", s.startFrame);
            o.put("frames", s.frames);
            o.put("silent", s.silent);
            arr.put(o);
        }
        JSONObject root = new JSONObject();
        root.put("segments", arr);
        try (java.io.Writer w = new java.io.OutputStreamWriter(
                new java.io.FileOutputStream(f), java.nio.charset.StandardCharsets.UTF_8)) {
            w.write(root.toString());
        }
    }

    public static List<Segment> load(File f) {
        List<Segment> out = new ArrayList<>();
        if (!f.isFile()) {
            return out;
        }
        try {
            JSONObject root = new JSONObject(JobStore.readText(f));
            JSONArray arr = root.optJSONArray("segments");
            if (arr == null) {
                return out;
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                out.add(new Segment(o.optLong("start", 0), o.optInt("frames", 0),
                        o.optBoolean("silent", false)));
            }
        } catch (Exception ignored) {
            // a torn plan: recompute it
        }
        return out;
    }
}
