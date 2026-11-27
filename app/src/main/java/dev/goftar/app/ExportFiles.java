package dev.goftar.app;

import android.content.Context;
import android.net.Uri;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;

/**
 * Export formats for a finished job: plain text, SRT, word-level SRT, VTT and
 * timestamped JSON. The same word list feeds all of them, so files exported at
 * different times never disagree.
 */
public final class ExportFiles {

    public static final int TXT = 0;
    public static final int SRT = 1;
    public static final int SRT_WORDS = 2;
    public static final int VTT = 3;
    public static final int JSON = 4;

    private ExportFiles() {
    }

    public static String label(int format) {
        switch (format) {
            case SRT:
                return ".srt";
            case SRT_WORDS:
                return ".words.srt";
            case VTT:
                return ".vtt";
            case JSON:
                return ".json";
            default:
                return ".txt";
        }
    }

    public static String mime(int format) {
        switch (format) {
            case SRT:
            case SRT_WORDS:
                return "application/x-subrip";
            case VTT:
                return "text/vtt";
            case JSON:
                return "application/json";
            default:
                return "text/plain";
        }
    }

    public static String content(Context context, Job job, int format) {
        List<Captions.Word> words = JobStore.readWords(context, job.id);
        switch (format) {
            case SRT:
                return Captions.srt(words, false);
            case SRT_WORDS:
                return Captions.srt(words, true);
            case VTT:
                return Captions.vtt(words, false);
            case JSON:
                return Captions.json(words);
            default:
                // The plain-text export is read by humans, so the user's own
                // vocabulary applies; caption formats stay word-for-word so
                // their timings still line up with the audio.
                return PostProcess.applyReplacements(Captions.plain(words),
                        new Prefs(context).replacements());
        }
    }

    /** "meeting.srt" from "meeting.m4a", without the original extension. */
    public static String fileName(Job job, int format) {
        String base = job.name == null ? "transcript" : job.name;
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        StringBuilder safe = new StringBuilder();
        for (int i = 0; i < base.length() && safe.length() < 60; i++) {
            char c = base.charAt(i);
            safe.append(Character.isLetterOrDigit(c) || c == '-' || c == '_' ? c : '-');
        }
        if (safe.length() == 0) {
            safe.append("transcript");
        }
        return safe + label(format);
    }

    public static void write(Context context, Uri uri, String content) throws IOException {
        try (OutputStream os = context.getContentResolver().openOutputStream(uri)) {
            if (os == null) {
                throw new IOException("cannot write " + uri);
            }
            os.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    public static Uri share(Context context, Job job, int format, String content)
            throws Exception {
        String name = fileName(job, format);
        java.io.File f = ShareFiles.newFile(context, name, content);
        return ShareFiles.shareUri(context, f);
    }

    /** Short human summary for the export row. */
    public static String describe(Context context, Job job) {
        List<Captions.Word> words = JobStore.readWords(context, job.id);
        int cues = Captions.cues(words).size();
        return String.format(Locale.US, "%d words · %d captions · %s", words.size(), cues,
                Captions.clock(job.durationMs));
    }
}
