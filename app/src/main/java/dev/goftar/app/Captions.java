package dev.goftar.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Word timings and the caption formats built from them.
 *
 * The engine reports every final word with {@code start}/{@code end} in
 * seconds. That is all an SRT, a VTT, a word-level caption file or a
 * timestamped JSON export needs — the transcript text is derived from the same
 * list, so all formats always say the same thing.
 */
public final class Captions {

    public static final class Word {
        public final String text;
        public final double start;
        public final double end;
        /** No space before this word (Khmer, Chinese, punctuation runs). */
        public final boolean join;
        /** Segment index it came from; used to resume a cancelled job. */
        public final int seg;

        public Word(String text, double start, double end, boolean join, int seg) {
            this.text = text;
            this.start = Math.max(0, start);
            this.end = Math.max(this.start + 0.03, end);
            this.join = join;
            this.seg = seg;
        }
    }

    public static final class Cue {
        public final double start;
        public final double end;
        public final String text;

        Cue(double start, double end, String text) {
            this.start = start;
            this.end = end;
            this.text = text;
        }
    }

    private Captions() {
    }

    /** Words as the engine emitted them, with the merge rule for "join". */
    public static String text(List<Word> words) {
        StringBuilder sb = new StringBuilder();
        double lastEnd = -1;
        Word prev = null;
        for (Word w : words) {
            if (w.text.isEmpty()) {
                continue;
            }
            boolean newParagraph = prev != null && w.start - lastEnd > 1.1;
            if (newParagraph && sb.length() > 0) {
                sb.append('\n');
            } else if (sb.length() > 0 && !w.join && sb.charAt(sb.length() - 1) != '\n') {
                sb.append(' ');
            }
            sb.append(w.text);
            lastEnd = w.end;
            prev = w;
        }
        return sb.toString().trim();
    }

    /**
     * Wraps near 42 characters like broadcast captions. Never drops text: a
     * cue that needs three lines gets three lines.
     */
    static String wrap(String s) {
        String t = s.replace('\n', ' ').trim();
        if (t.length() <= 42) {
            return t;
        }
        StringBuilder sb = new StringBuilder();
        int at = 0;
        while (at < t.length()) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            int room = 42;
            if (t.length() - at <= room) {
                sb.append(t.substring(at).trim());
                break;
            }
            int cut = t.lastIndexOf(' ', at + room);
            if (cut <= at) {
                cut = t.indexOf(' ', at + room);
            }
            if (cut <= at) {
                cut = at + room;
            }
            sb.append(t.substring(at, cut).trim());
            at = cut;
            while (at < t.length() && t.charAt(at) == ' ') {
                at++;
            }
        }
        return sb.toString();
    }

    /** Groups words into readable cues: a pause, a long line or 7 s ends one. */
    public static List<Cue> cues(List<Word> words) {
        List<Cue> out = new ArrayList<>();
        List<Word> run = new ArrayList<>();
        double start = 0;
        double end = 0;
        int chars = 0;
        double lastEnd = -1;
        for (Word w : words) {
            if (w.text.isEmpty()) {
                continue;
            }
            boolean flush = false;
            if (!run.isEmpty()) {
                if (w.start - lastEnd > 0.9) {
                    flush = true;
                } else if (chars + w.text.length() + 1 > 84) {
                    flush = true;
                } else if (w.end - start > 7.0) {
                    flush = true;
                }
            }
            if (flush) {
                out.add(new Cue(start, Math.max(end, lastEnd), wrap(text(run))));
                run = new ArrayList<>();
                chars = 0;
                end = 0;
            }
            if (run.isEmpty()) {
                start = w.start;
            }
            run.add(w);
            chars += w.text.length() + 1;
            end = Math.max(end, w.end);
            lastEnd = w.end;
        }
        if (!run.isEmpty()) {
            out.add(new Cue(start, end, wrap(text(run))));
        }
        return out;
    }

    public static String srt(List<Word> words, boolean wordLevel) {
        List<Cue> cues = wordLevel ? perWord(words) : cues(words);
        StringBuilder sb = new StringBuilder();
        int n = 1;
        for (Cue c : cues) {
            sb.append(n++).append('\n');
            sb.append(srtTime(c.start)).append(" --> ").append(srtTime(c.end)).append('\n');
            sb.append(c.text).append("\n\n");
        }
        return sb.toString();
    }

    public static String vtt(List<Word> words, boolean wordLevel) {
        List<Cue> cues = wordLevel ? perWord(words) : cues(words);
        StringBuilder sb = new StringBuilder("WEBVTT\n\n");
        for (Cue c : cues) {
            sb.append(vttTime(c.start)).append(" --> ").append(vttTime(c.end)).append('\n');
            sb.append(c.text).append("\n\n");
        }
        return sb.toString();
    }

    public static String plain(List<Word> words) {
        return text(words) + "\n";
    }

    public static String json(List<Word> words) {
        JSONArray arr = new JSONArray();
        for (Word w : words) {
            JSONObject o = new JSONObject();
            try {
                o.put("text", w.text);
                o.put("start", round3(w.start));
                o.put("end", round3(w.end));
            } catch (Exception ignored) {
                // primitives only
            }
            arr.put(o);
        }
        JSONObject doc = new JSONObject();
        try {
            doc.put("version", 1);
            doc.put("text", text(words));
            doc.put("words", arr);
        } catch (Exception ignored) {
            // primitives only
        }
        return doc.toString();
    }

    private static List<Cue> perWord(List<Word> words) {
        List<Cue> out = new ArrayList<>();
        for (Word w : words) {
            if (!w.text.isEmpty()) {
                out.add(new Cue(w.start, w.end, w.text));
            }
        }
        return out;
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    public static String srtTime(double sec) {
        return time(sec, ',');
    }

    public static String vttTime(double sec) {
        return time(sec, '.');
    }

    private static String time(double sec, char msSep) {
        long ms = Math.max(0, Math.round(sec * 1000));
        long h = ms / 3_600_000;
        long m = (ms % 3_600_000) / 60_000;
        long s = (ms % 60_000) / 1000;
        long f = ms % 1000;
        return String.format(Locale.US, "%02d:%02d:%02d%c%03d", h, m, s, msSep, f);
    }

    /** "m:ss" / "h:mm:ss" for status lines. */
    public static String clock(long ms) {
        if (ms <= 0) {
            return "0:00";
        }
        long total = ms / 1000;
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        return h > 0
                ? String.format(Locale.US, "%d:%02d:%02d", h, m, s)
                : String.format(Locale.US, "%d:%02d", m, s);
    }
}
