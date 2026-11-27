package dev.goftar.app;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Decodes any audio — or the audio track of any video — to a 16 kHz mono
 * PCM16 file, in a stream.
 *
 * This is the fix for the out-of-memory failure on long files: the old path
 * decoded the whole recording into one {@code float[]} (12 minutes = 46 MB of
 * audio, plus a ~280 MB engine allocation) before the recognizer saw a sample.
 * Here the decoder writes to disk as it goes, so peak memory is one codec
 * buffer, and a two-hour lecture costs the same as a voice note.
 */
public final class AudioDecoder {

    private static final String TAG = "tinyasr";
    public static final int RATE = 16000;

    public static final class Result {
        public final long frames;
        public final long durationMs;
        public final long wallMs;

        Result(long frames, long wallMs) {
            this.frames = frames;
            this.durationMs = frames * 1000L / RATE;
            this.wallMs = wallMs;
        }
    }

    public interface Progress {
        /** percent is -1 while the duration is still unknown. */
        void onProgress(int percent, long decodedMs);

        boolean cancelled();
    }

    public static final class CancelledException extends Exception {
        CancelledException() {
            super("cancelled");
        }
    }

    private AudioDecoder() {
    }

    public static Result decode(Context context, Uri uri, File outPcm, Progress progress)
            throws Exception {
        long t0 = System.currentTimeMillis();
        MediaExtractor extractor = new MediaExtractor();
        ParcelFileDescriptor pfd = null;
        File temp = null;
        try {
            try {
                pfd = context.getContentResolver().openFileDescriptor(uri, "r");
                if (pfd == null) {
                    throw new IOException("cannot open " + uri);
                }
                extractor.setDataSource(pfd.getFileDescriptor());
            } catch (Throwable t) {
                // Some providers hand out a pipe, which MediaExtractor cannot
                // seek. Fall back to a local copy (and delete it afterwards).
                Log.w(TAG, "direct decode failed, copying: " + t);
                extractor.release();
                extractor = new MediaExtractor();
                temp = copyToCache(context, uri);
                extractor.setDataSource(temp.getAbsolutePath());
            }
            return decodeWith(extractor, outPcm, progress, t0);
        } finally {
            try {
                extractor.release();
            } catch (Throwable ignored) {
                // already released
            }
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (Throwable ignored) {
                    // best effort
                }
            }
            if (temp != null) {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        }
    }

    public static Result decodeFile(File source, File outPcm, Progress progress) throws Exception {
        long t0 = System.currentTimeMillis();
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(source.getAbsolutePath());
            return decodeWith(extractor, outPcm, progress, t0);
        } finally {
            extractor.release();
        }
    }

    private static Result decodeWith(MediaExtractor extractor, File outPcm, Progress progress,
                                     long startedAt) throws Exception {
        int track = -1;
        MediaFormat format = null;
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat f = extractor.getTrackFormat(i);
            String mime = f.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                track = i;
                format = f;
                break;
            }
        }
        if (track < 0 || format == null) {
            throw new IllegalStateException("no audio track in this file");
        }
        extractor.selectTrack(track);

        String mime = format.getString(MediaFormat.KEY_MIME);
        int channels = intOr(format, MediaFormat.KEY_CHANNEL_COUNT, 1);
        int rate = intOr(format, MediaFormat.KEY_SAMPLE_RATE, RATE);
        long durationUs = longOr(format, MediaFormat.KEY_DURATION, 0);
        boolean rawPcm = mime != null && ("audio/raw".equals(mime) || "audio/x-raw".equals(mime));

        Resampler resampler = new Resampler(rate, RATE);
        File parent = outPcm.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("cannot create " + parent);
        }
        long frames = 0;
        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(outPcm), 1 << 16)) {
            if (rawPcm) {
                frames = decodeRaw(extractor, format, channels, resampler, os, durationUs, progress);
            } else {
                frames = decodeCodec(extractor, format, channels, rate, resampler, os,
                        durationUs, progress);
            }
        }
        return new Result(frames, System.currentTimeMillis() - startedAt);
    }

    /** WAV / PCM inside a container: the extractor already hands out samples. */
    private static long decodeRaw(MediaExtractor ex, MediaFormat format, int channels,
                                  Resampler resampler, OutputStream os,
                                  long durationUs, Progress progress) throws Exception {
        int encoding = AudioFormat.ENCODING_PCM_16BIT;
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                encoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING);
            } catch (Throwable ignored) {
                // absent: 16-bit is the only thing raw WAV practically uses
            }
        }
        if (encoding == AudioFormat.ENCODING_DEFAULT) {
            encoding = AudioFormat.ENCODING_PCM_16BIT;
        }
        int bytes = bytesPerSample(encoding);
        ByteBuffer buf = ByteBuffer.allocateDirect(1 << 16).order(ByteOrder.LITTLE_ENDIAN);
        long frames = 0;
        long lastReport = 0;
        while (true) {
            checkCancel(progress);
            buf.clear();
            int size = ex.readSampleData(buf, 0);
            if (size < 0) {
                break;
            }
            buf.position(0);
            buf.limit(size);
            float[] mono = toMono(buf, size, channels, encoding, bytes);
            frames += write(resampler, mono, os);
            long at = ex.getSampleTime();
            long now = System.currentTimeMillis();
            if (progress != null && now - lastReport > 400) {
                lastReport = now;
                progress.onProgress(percent(at, durationUs), at / 1000);
            }
            ex.advance();
        }
        return frames;
    }

    private static long decodeCodec(MediaExtractor ex, MediaFormat format, int channels, int rate,
                                    Resampler resampler, OutputStream os,
                                    long durationUs, Progress progress) throws Exception {
        String mime = format.getString(MediaFormat.KEY_MIME);
        MediaCodec codec = MediaCodec.createDecoderByType(mime);
        long frames = 0;
        int outRate = rate;
        int outChannels = channels;
        int encoding = AudioFormat.ENCODING_PCM_16BIT;
        try {
            codec.configure(format, null, null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            long lastReport = 0;
            while (!outputDone) {
                checkCancel(progress);
                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(10_000);
                    if (inIndex >= 0) {
                        ByteBuffer in = codec.getInputBuffer(inIndex);
                        int size = in == null ? -1 : ex.readSampleData(in, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int outIndex = codec.dequeueOutputBuffer(info, 10_000);
                if (outIndex >= 0) {
                    if (info.size > 0) {
                        ByteBuffer out = codec.getOutputBuffer(outIndex);
                        if (out != null) {
                            out.position(info.offset);
                            out.limit(info.offset + info.size);
                            float[] mono = toMono(out, info.size, outChannels, encoding,
                                    bytesPerSample(encoding));
                            frames += write(resampler, mono, os);
                        }
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                    long at = info.presentationTimeUs;
                    long now = System.currentTimeMillis();
                    if (progress != null && now - lastReport > 400) {
                        lastReport = now;
                        progress.onProgress(percent(at, durationUs), at / 1000);
                    }
                } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFormat = codec.getOutputFormat();
                    outRate = intOr(outFormat, MediaFormat.KEY_SAMPLE_RATE, rate);
                    outChannels = intOr(outFormat, MediaFormat.KEY_CHANNEL_COUNT, channels);
                    if (Build.VERSION.SDK_INT >= 24) {
                        try {
                            encoding = outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING);
                        } catch (Throwable ignored) {
                            encoding = AudioFormat.ENCODING_PCM_16BIT;
                        }
                    }
                    if (encoding == AudioFormat.ENCODING_DEFAULT) {
                        encoding = AudioFormat.ENCODING_PCM_16BIT;
                    }
                    resampler = new Resampler(outRate, RATE);
                }
            }
        } finally {
            try {
                codec.stop();
            } catch (Throwable ignored) {
                // decoded to the end already
            }
            codec.release();
        }
        return frames;
    }

    private static long write(Resampler resampler, float[] mono, OutputStream os)
            throws IOException {
        float[] out = resampler.process(mono);
        if (out.length == 0) {
            return 0;
        }
        byte[] bytes = new byte[out.length * 2];
        for (int i = 0; i < out.length; i++) {
            int v = Math.round(out[i] * 32767f);
            if (v > 32767) {
                v = 32767;
            } else if (v < -32768) {
                v = -32768;
            }
            bytes[2 * i] = (byte) v;
            bytes[2 * i + 1] = (byte) (v >> 8);
        }
        os.write(bytes);
        return out.length;
    }

    private static float[] toMono(ByteBuffer bb, int size, int channels, int encoding,
                                  int bytesPerSample) {
        bb.order(ByteOrder.LITTLE_ENDIAN);
        int frames = size / Math.max(1, bytesPerSample * channels);
        float[] out = new float[frames];
        for (int i = 0; i < frames; i++) {
            float sum = 0;
            for (int c = 0; c < channels; c++) {
                if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                    sum += bb.getFloat();
                } else if (encoding == AudioFormat.ENCODING_PCM_8BIT) {
                    sum += ((bb.get() & 0xff) - 128) / 128f;
                } else {
                    sum += bb.getShort() / 32768f;
                }
            }
            out[i] = sum / Math.max(1, channels);
        }
        return out;
    }

    private static int bytesPerSample(int encoding) {
        switch (encoding) {
            case AudioFormat.ENCODING_PCM_8BIT:
                return 1;
            case AudioFormat.ENCODING_PCM_FLOAT:
                return 4;
            case AudioFormat.ENCODING_PCM_24BIT_PACKED:
                return 3;
            case AudioFormat.ENCODING_PCM_32BIT:
                return 4;
            default:
                return 2;
        }
    }

    private static void checkCancel(Progress p) throws CancelledException {
        if (p != null && p.cancelled()) {
            throw new CancelledException();
        }
    }

    private static int percent(long atUs, long durationUs) {
        if (durationUs <= 0) {
            return -1;
        }
        return (int) Math.min(100, Math.max(0, atUs * 100 / durationUs));
    }

    private static int intOr(MediaFormat f, String key, int fallback) {
        try {
            return f.getInteger(key);
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static long longOr(MediaFormat f, String key, long fallback) {
        try {
            return f.getLong(key);
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static File copyToCache(Context context, Uri uri) throws IOException {
        File f = new File(context.getCacheDir(), "decode-" + System.nanoTime() + ".dat");
        try (InputStream in = context.getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(f)) {
            if (in == null) {
                throw new IOException("cannot open " + uri);
            }
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
        return f;
    }

    /**
     * Stateful linear resampler: keeps the fractional position and the last
     * sample of the previous chunk, so chunks join without clicks and without
     * buffering the whole file.
     */
    static final class Resampler {
        private final double step;
        private double t;
        private float prev;
        private boolean hasPrev;

        Resampler(int from, int to) {
            this.step = to <= 0 ? 1.0 : (double) from / to;
        }

        float[] process(float[] in) {
            if (step == 1.0 || in.length == 0) {
                if (step == 1.0) {
                    return in;
                }
                return new float[0];
            }
            int maxOut = (int) ((in.length + (hasPrev ? 1 : 0)) / step) + 2;
            float[] out = new float[Math.max(1, maxOut)];
            int n = 0;
            int last = in.length - 1;
            while (t < last) {
                int i0 = (int) Math.floor(t);
                int i1 = i0 + 1;
                float a;
                if (i0 < 0) {
                    a = hasPrev ? prev : in[0];
                } else {
                    a = in[i0];
                }
                float b = in[Math.max(0, Math.min(last, i1))];
                double f = t - i0;
                if (n >= out.length) {
                    break;
                }
                out[n++] = (float) (a * (1 - f) + b * f);
                t += step;
            }
            t -= in.length;
            prev = in[last];
            hasPrev = true;
            if (n == out.length) {
                return out;
            }
            float[] trimmed = new float[n];
            System.arraycopy(out, 0, trimmed, 0, n);
            return trimmed;
        }
    }
}
