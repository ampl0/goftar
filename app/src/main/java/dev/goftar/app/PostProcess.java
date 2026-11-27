package dev.goftar.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The text pass that turns raw recognizer output into something you would
 * actually send: spoken punctuation, the user's own replacements, and sentence
 * capitalization.
 *
 * It is deliberately plain string work — no model, no network — so it costs
 * microseconds and behaves the same for the keyboard, the queue and exports.
 *
 * Spoken commands are recognized as whole words, in English and Persian:
 *
 * <pre>
 * "hello comma world period"   -> "Hello, world."
 * "سلام ویرگول چطوری علامت سؤال" -> "سلام، چطوری؟"
 * "خط جدید"                     -> a line break
 * </pre>
 *
 * Persian punctuation is used for Persian words, ASCII for Latin ones, so a
 * mixed-language sentence does not end up with a Latin comma inside a Persian
 * clause.
 */
public final class PostProcess {

    private PostProcess() {
    }

    /** Commands that stand alone as a word and become punctuation. */
    private static final String[][] LATIN = {
            {"period", "."}, {"full stop", "."}, {"dot", "."},
            {"comma", ","},
            {"question mark", "?"}, {"questionmark", "?"},
            {"exclamation mark", "!"}, {"exclamation point", "!"},
            {"colon", ":"}, {"semicolon", ";"},
            {"new line", "\n"}, {"newline", "\n"}, {"new paragraph", "\n\n"},
            {"open quote", "\""}, {"close quote", "\""},
            {"dash", "—"},
    };

    private static final String[][] PERSIAN = {
            {"نقطه", "؛"}, // replaced below by the script-aware form
            {"ویرگول", "،"},
            {"علامت سؤال", "؟"}, {"علامت سوال", "؟"},
            {"علامت تعجب", "!"},
            {"دونقطه", ":"}, {"نقطه ویرگول", "؛"},
            {"خط جدید", "\n"}, {"خط تازه", "\n"}, {"پاراگراف جدید", "\n\n"},
            {"گیومه", "\""},
    };

    /**
     * Cleans one recognizer result. {@code replacements} is the user's
     * vocabulary: one {@code from=to} (or {@code from => to}) per line.
     */
    public static String polish(String text, String replacements) {
        if (text == null) {
            return "";
        }
        String s = text.trim();
        if (s.isEmpty()) {
            return s;
        }
        s = commands(s);
        s = applyReplacements(s, replacements);
        s = tidySpacing(s);
        return capitalize(s);
    }

    // --- spoken commands -----------------------------------------------------

    private static String commands(String text) {
        String s = replacePhrases(text, LATIN, false);
        s = replacePhrases(s, PERSIAN, true);
        return s;
    }

    private static String replacePhrases(String text, String[][] table, boolean persian) {
        for (String[] row : table) {
            String phrase = row[0];
            String mark = row[1];
            if (persian && "نقطه".equals(phrase)) {
                mark = ".";
            }
            // Whole-word match, case-insensitive for Latin.
            String regex = "(?<![\\p{L}\\p{N}])" + Pattern.quote(phrase)
                    + "(?![\\p{L}\\p{N}])";
            Pattern p = Pattern.compile(regex, persian ? 0 : Pattern.CASE_INSENSITIVE);
            Matcher m = p.matcher(text);
            if (m.find()) {
                text = m.replaceAll(Matcher.quoteReplacement(mark));
            }
        }
        return text;
    }

    // --- vocabulary ----------------------------------------------------------

    public static String applyReplacements(String text, String spec) {
        if (spec == null || spec.trim().isEmpty()) {
            return text;
        }
        for (String line : spec.split("\n")) {
            String l = line.trim();
            if (l.isEmpty() || l.startsWith("#")) {
                continue;
            }
            int at = l.indexOf("=>");
            int width = 2;
            if (at < 0) {
                at = l.indexOf('=');
                width = 1;
            }
            if (at <= 0) {
                continue;
            }
            String from = l.substring(0, at).trim();
            String to = l.substring(at + width).trim();
            if (from.isEmpty()) {
                continue;
            }
            // Keep it literal: no regex surprises from a name with a dot in it.
            text = text.replace(from, to);
        }
        return text;
    }

    // --- spacing & case ------------------------------------------------------

    /** No space before punctuation, no doubled spaces, no space after a newline. */
    static String tidySpacing(String text) {
        String s = text.replaceAll("[ \\t]+([.,!?;:،؛؟])", "$1");
        s = s.replaceAll("[ \\t]*\\n[ \\t]*", "\n");
        s = s.replaceAll(" {2,}", " ");
        s = s.replaceAll("([.,!?;:،؛؟])(?=[^\\s\\d])", "$1 ");
        return s.trim();
    }

    /** Upper-cases the first letter and any letter that starts a new sentence. */
    static String capitalize(String text) {
        StringBuilder sb = new StringBuilder(text);
        boolean start = true;
        for (int i = 0; i < sb.length(); i++) {
            char c = sb.charAt(i);
            if (start && Character.isLetter(c)) {
                sb.setCharAt(i, Character.toUpperCase(c));
                start = false;
            } else if (".!?؟".indexOf(c) >= 0 || c == '\n') {
                start = true;
            } else if (start && !Character.isWhitespace(c)) {
                start = false;
            }
        }
        return sb.toString();
    }

    /** Splits a replacement spec into pairs, for the settings summary. */
    public static List<String> replacementLines(String spec) {
        List<String> out = new ArrayList<>();
        if (spec == null) {
            return out;
        }
        for (String line : spec.split("\n")) {
            String l = line.trim();
            if (!l.isEmpty() && !l.startsWith("#")) {
                out.add(l);
            }
        }
        return out;
    }

    /** The catalog/menu label for a language code, e.g. "fa" -> "Persian". */
    public static String languageName(String code) {
        if (code == null || code.isEmpty()) {
            return "";
        }
        Locale l = Locale.forLanguageTag(code.replace('_', '-'));
        String name = l.getDisplayLanguage(Locale.ENGLISH);
        return name == null || name.isEmpty() ? code.toUpperCase(Locale.ROOT) : name;
    }
}
