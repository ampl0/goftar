package dev.goftar.app;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.Locale;

/**
 * One queued transcription: the source URI, the settings captured when it was
 * added, and its progress. Persisted as {@code jobs/<id>/job.json} so the queue
 * survives leaving the app, and so a process death resumes where it stopped
 * instead of starting over.
 */
public final class Job {

    public static final String QUEUED = "queued";
    public static final String RUNNING = "running";
    public static final String DONE = "done";
    public static final String FAILED = "failed";
    public static final String CANCELLED = "cancelled";

    /** Stable id, also the directory name. */
    public String id;
    /** What to show: the file's display name. */
    public String name;
    /** content:// or file:// of the audio or video. */
    public String uri;
    public String packPath;
    /** A pinned language code, or "auto". */
    public String lang = "en";
    /** Beam width: 1 = greedy (fast), 4 = full-context quality. */
    public int beam = 1;
    /** Target segment length in seconds. */
    public int segmentSec = 24;
    public long createdAt;
    public long durationMs;
    public String state = QUEUED;
    /** 0..100. */
    public int progress;
    public int segmentDone;
    public int segmentTotal;
    public long processedMs;
    public long wallMs;
    /** Audio seconds per wall second at the end of the run. */
    public double rtf;
    public String error;
    public String warning;
    public long finishedAt;

    public boolean isFinished() {
        return DONE.equals(state) || FAILED.equals(state) || CANCELLED.equals(state);
    }

    public boolean isActive() {
        return QUEUED.equals(state) || RUNNING.equals(state);
    }

    public File dir(File root) {
        return new File(root, id);
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            o.put("uri", uri);
            o.put("packPath", packPath);
            o.put("lang", lang);
            o.put("beam", beam);
            o.put("segmentSec", segmentSec);
            o.put("createdAt", createdAt);
            o.put("durationMs", durationMs);
            o.put("state", state);
            o.put("progress", progress);
            o.put("segmentDone", segmentDone);
            o.put("segmentTotal", segmentTotal);
            o.put("processedMs", processedMs);
            o.put("wallMs", wallMs);
            o.put("rtf", rtf);
            o.put("error", error);
            o.put("warning", warning);
            o.put("finishedAt", finishedAt);
        } catch (JSONException ignored) {
            // all values are primitives or strings
        }
        return o;
    }

    public static Job fromJson(JSONObject o) {
        Job j = new Job();
        j.id = o.optString("id", "");
        j.name = o.optString("name", "audio");
        j.uri = o.optString("uri", "");
        j.packPath = o.optString("packPath", "");
        j.lang = o.optString("lang", "en");
        j.beam = o.optInt("beam", 1);
        j.segmentSec = o.optInt("segmentSec", 24);
        j.createdAt = o.optLong("createdAt", 0);
        j.durationMs = o.optLong("durationMs", 0);
        j.state = o.optString("state", QUEUED);
        j.progress = o.optInt("progress", 0);
        j.segmentDone = o.optInt("segmentDone", 0);
        j.segmentTotal = o.optInt("segmentTotal", 0);
        j.processedMs = o.optLong("processedMs", 0);
        j.wallMs = o.optLong("wallMs", 0);
        j.rtf = o.optDouble("rtf", 0);
        String e = o.optString("error", "");
        j.error = e.isEmpty() ? null : e;
        String w = o.optString("warning", "");
        j.warning = w.isEmpty() ? null : w;
        j.finishedAt = o.optLong("finishedAt", 0);
        return j;
    }

    public String statusLine() {
        if (FAILED.equals(state)) {
            return error == null ? "failed" : "failed — " + error;
        }
        if (CANCELLED.equals(state)) {
            return "cancelled";
        }
        if (DONE.equals(state)) {
            String s = String.format(Locale.US, "done · %s · %.1f× realtime",
                    Captions.clock(durationMs), rtf);
            if (warning != null) {
                s += " · " + warning;
            }
            return s;
        }
        if (RUNNING.equals(state)) {
            String s = String.format(Locale.US, "%d%% · %s / %s",
                    progress, Captions.clock(processedMs), Captions.clock(durationMs));
            if (segmentTotal > 0) {
                s += String.format(Locale.US, " · segment %d/%d", segmentDone, segmentTotal);
            }
            return s;
        }
        return "queued";
    }
}
