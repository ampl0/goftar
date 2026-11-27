package dev.goftar.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/**
 * Typed access to everything the app persists. Keeping the keys in one place
 * avoids the stringly-typed SharedPreferences calls scattered through the UI,
 * and makes the crash marker's commit()/remove() pairing obvious.
 */
public final class Prefs {

    private static final String NAME = "tinyasr";

    private static final String KEY_LAST_TEXT = "last_text";
    private static final String KEY_LAST_META = "last_meta";
    private static final String KEY_INFLIGHT = "inflight";
    private static final String KEY_LAST_CRASH = "last_crash";
    private static final String KEY_CRASHES = "crashes";
    private static final String KEY_SAFE_MODE = "safe_mode";
    private static final String KEY_LANG_PREFIX = "lang:";
    private static final String KEY_LANGS_PREFIX = "langs:";
    private static final String KEY_FAST = "fast_mode";
    private static final String KEY_LAST_JOB = "last_job";
    private static final String KEY_IME_PACK = "ime_pack";
    private static final String KEY_IME_LANG = "ime_lang";
    private static final String KEY_IME_CONTINUOUS = "ime_continuous";
    private static final String KEY_CATALOG = "catalog_url";
    private static final String KEY_REPLACEMENTS = "replacements";
    private static final String KEY_TAB = "tab";

    private final SharedPreferences prefs;

    public Prefs(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    // --- last result ---------------------------------------------------------

    public String lastText() {
        return prefs.getString(KEY_LAST_TEXT, "");
    }

    public String lastMeta() {
        return prefs.getString(KEY_LAST_META, "");
    }

    public void setLastResult(String text, String meta) {
        prefs.edit().putString(KEY_LAST_TEXT, text).putString(KEY_LAST_META, meta).apply();
    }

    public void clearLastResult() {
        prefs.edit().remove(KEY_LAST_TEXT).remove(KEY_LAST_META).apply();
    }

    // --- crash marker --------------------------------------------------------

    /** Written with commit() right before a native call; removed right after. */
    public void markInflight(String what) {
        prefs.edit().putString(KEY_INFLIGHT, what).commit();
    }

    public void clearInflight() {
        prefs.edit().remove(KEY_INFLIGHT).commit();
    }

    /**
     * The marker left by the previous process, if it died inside a native call.
     * Clears it in the same commit so it is reported once.
     */
    public String takeInflight() {
        String v = prefs.getString(KEY_INFLIGHT, null);
        if (v != null) {
            prefs.edit().remove(KEY_INFLIGHT).commit();
        }
        return v;
    }

    public int bumpCrash(String inflight) {
        int crashes = prefs.getInt(KEY_CRASHES, 0) + 1;
        prefs.edit()
                .putInt(KEY_CRASHES, crashes)
                .putString(KEY_LAST_CRASH, inflight)
                .commit();
        return crashes;
    }

    public String lastCrash() {
        return prefs.getString(KEY_LAST_CRASH, null);
    }

    public void clearCrashState() {
        prefs.edit().putInt(KEY_CRASHES, 0).putBoolean(KEY_SAFE_MODE, false)
                .remove(KEY_LAST_CRASH).apply();
    }

    public boolean safeMode() {
        return prefs.getBoolean(KEY_SAFE_MODE, false);
    }

    public void setSafeMode(boolean on) {
        prefs.edit().putBoolean(KEY_SAFE_MODE, on).apply();
    }

    // --- per pack ------------------------------------------------------------

    public String choiceFor(File pack) {
        return prefs.getString(KEY_LANG_PREFIX + pack.getName(), null);
    }

    public void setChoice(File pack, String lang) {
        prefs.edit().putString(KEY_LANG_PREFIX + pack.getName(), lang).apply();
    }

    public String langsFor(File pack) {
        return prefs.getString(KEY_LANGS_PREFIX + pack.getName(), "");
    }

    public void setLangs(File pack, String csv) {
        prefs.edit().putString(KEY_LANGS_PREFIX + pack.getName(), csv).apply();
    }

    // --- transcription settings ---------------------------------------------

    /** Fast: greedy decode, no beam. Accurate: beam 4, more compute. */
    public boolean fastMode() {
        return prefs.getBoolean(KEY_FAST, true);
    }

    public void setFastMode(boolean fast) {
        prefs.edit().putBoolean(KEY_FAST, fast).apply();
    }

    public int beam() {
        return fastMode() ? 1 : 4;
    }

    /** Window length. Both are far below the size that OOM'd the old path. */
    public int segmentSec() {
        return fastMode() ? 24 : 18;
    }

    public String lastJobId() {
        return prefs.getString(KEY_LAST_JOB, "");
    }

    public void setLastJobId(String id) {
        prefs.edit().putString(KEY_LAST_JOB, id).apply();
    }

    // --- keyboard ------------------------------------------------------------

    public String imePack() {
        return prefs.getString(KEY_IME_PACK, "");
    }

    public void setImePack(String path) {
        prefs.edit().putString(KEY_IME_PACK, path).apply();
    }

    /** Pinned code for dictation; empty means the pack's first language. */
    public String imeLang() {
        return prefs.getString(KEY_IME_LANG, "");
    }

    public void setImeLang(String code) {
        prefs.edit().putString(KEY_IME_LANG, code).apply();
    }

    /** Hands-free: keep listening after each sentence instead of one take. */
    public boolean imeContinuous() {
        return prefs.getBoolean(KEY_IME_CONTINUOUS, false);
    }

    public void setImeContinuous(boolean on) {
        prefs.edit().putBoolean(KEY_IME_CONTINUOUS, on).apply();
    }

    // --- model downloads -----------------------------------------------------

    /** Empty means the catalog URL compiled into {@link ModelCatalog}. */
    public String catalogUrl() {
        return prefs.getString(KEY_CATALOG, "");
    }

    public void setCatalogUrl(String url) {
        prefs.edit().putString(KEY_CATALOG, url == null ? "" : url.trim()).apply();
    }

    // --- vocabulary ----------------------------------------------------------

    /** "heard=wanted" per line, applied after recognition everywhere. */
    public String replacements() {
        return prefs.getString(KEY_REPLACEMENTS, "");
    }

    public void setReplacements(String spec) {
        prefs.edit().putString(KEY_REPLACEMENTS, spec == null ? "" : spec).apply();
    }

    // --- navigation ----------------------------------------------------------

    /** The page the home screen was on: 0 text, 1 queue, 2 keyboard, 3 settings. */
    public int tab() {
        return prefs.getInt(KEY_TAB, 0);
    }

    public void setTab(int index) {
        prefs.edit().putInt(KEY_TAB, Math.max(0, Math.min(3, index))).apply();
    }
}
