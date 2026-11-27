package dev.goftar.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * The queue, as a foreground service.
 *
 * It decodes and recognizes one job at a time, with a progress notification and
 * a cancel action, and it persists after every segment. Leaving the app,
 * turning the screen off, or the process being killed does not lose the work:
 * the next start resumes at the segment that was in flight.
 */
public class TranscribeService extends Service {

    private static final String TAG = "tinyasr";
    private static final String CHANNEL = "transcribe";
    private static final int NOTIFICATION_ID = 42;

    public static final String ACTION_ENQUEUE = "dev.goftar.app.ENQUEUE";
    public static final String ACTION_CANCEL_JOB = "dev.goftar.app.CANCEL_JOB";
    public static final String EXTRA_ID = "id";

    private Thread worker;
    private final Object workerLock = new Object();
    private volatile String cancelId;
    private volatile String activeId;
    private volatile boolean stopping;

    private long models;
    private String loadedPack;
    private PowerManager.WakeLock wake;
    private long lastNotifyAt;
    private long runStartedAt;

    public static void enqueue(Context context, Job job) {
        Intent i = new Intent(context, TranscribeService.class)
                .setAction(ACTION_ENQUEUE)
                .putExtra(EXTRA_ID, job.id);
        start(context, i);
    }

    public static void cancel(Context context, String jobId) {
        Intent i = new Intent(context, TranscribeService.class)
                .setAction(ACTION_CANCEL_JOB)
                .putExtra(EXTRA_ID, jobId);
        start(context, i);
    }

    private static void start(Context context, Intent i) {
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(i);
        } else {
            context.startService(i);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        ensureForeground("Preparing…");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ensureForeground("Preparing…");
        String action = intent == null ? null : intent.getAction();
        String id = intent == null ? null : intent.getStringExtra(EXTRA_ID);

        if (ACTION_CANCEL_JOB.equals(action) && id != null) {
            Job job = JobStore.load(this, id);
            if (job != null && Job.QUEUED.equals(job.state)) {
                job.state = Job.CANCELLED;
                job.finishedAt = System.currentTimeMillis();
                JobStore.save(this, job);
                JobEvents.post();
            } else if (job != null) {
                cancelId = id;
            }
        }

        synchronized (workerLock) {
            if (worker == null || !worker.isAlive()) {
                stopping = false;
                worker = new Thread(this::drain, "tinyasr-queue");
                worker.start();
            }
        }
        return START_STICKY;
    }

    private void drain() {
        try {
            // A job left "running" by a killed process is queued again; its
            // segmentDone already names the first segment to redo.
            for (Job j : JobStore.list(this)) {
                if (Job.RUNNING.equals(j.state)) {
                    j.state = Job.QUEUED;
                    JobStore.save(this, j);
                }
            }
            while (!stopping) {
                Job job = JobStore.nextQueued(this);
                if (job == null) {
                    break;
                }
                runJob(job);
            }
        } catch (Throwable t) {
            Log.e(TAG, "queue stopped", t);
        } finally {
            freeModels();
            stopForeground(true);
            synchronized (workerLock) {
                worker = null;
            }
            JobEvents.post();
            stopSelf();
        }
    }

    private void runJob(Job job) {
        activeId = job.id;
        job.state = Job.RUNNING;
        job.error = null;
        job.progress = Math.max(1, job.progress);
        JobStore.save(this, job);
        JobEvents.post();
        acquireWake();
        long startedAt = System.currentTimeMillis();
        runStartedAt = startedAt;
        try {
            // A job can be queued seconds after install, before the bundled
            // copy finishes; wait for it instead of failing the job.
            ModelStore.awaitBundled(10_000);
            if (job.packPath == null || job.packPath.isEmpty()
                    || !new File(job.packPath).isFile()) {
                throw new IllegalStateException("the model pack is no longer installed");
            }
            File vad = ModelStore.vad(this);
            if (!vad.isFile()) {
                throw new IllegalStateException("silero_vad.onnx is missing");
            }
            File pcm = JobStore.audioFile(this, job.id);
            File segmentsFile = JobStore.segmentsFile(this, job.id);

            if (job.segmentDone > 0) {
                // Words written after the last saved segment are redone.
                JobStore.truncateFromSegment(this, job.id, job.segmentDone);
            }

            if (!pcm.isFile() || pcm.length() < 3200) {
                // Fresh decode: old words and cut plan no longer describe it.
                //noinspection ResultOfMethodCallIgnored
                JobStore.wordsFile(this, job.id).delete();
                //noinspection ResultOfMethodCallIgnored
                JobStore.segmentsFile(this, job.id).delete();
                decode(job, pcm);
            }

            List<Segmenter.Segment> segments = Segmenter.load(segmentsFile);
            if (segments.isEmpty()) {
                long frames = pcm.length() / 2;
                if (job.durationMs <= 0) {
                    job.durationMs = frames * 1000L / AudioDecoder.RATE;
                }
                segments = Segmenter.scan(pcm, frames, job.segmentSec);
                Segmenter.save(segmentsFile, segments);
            }
            if (job.segmentTotal != segments.size()) {
                job.segmentTotal = segments.size();
            }
            if (job.durationMs <= 0) {
                job.durationMs = job.processedMs;
            }
            JobStore.save(this, job);

            loadModels(job.packPath, vad.getAbsolutePath());
            String langs = resolveLangs(job.lang);

            notifyProgress(job, "Preparing…", true);
            final int[] lastPct = {job.progress};

            SegmentTranscriber.Stats stats = SegmentTranscriber.transcribe(
                    models, pcm, segments, langs, job.beam, job.segmentDone,
                    new SegmentTranscriber.Sink() {
                        @Override
                        public void words(int seg, JSONArray words) {
                            JobStore.appendWords(TranscribeService.this, job.id, seg, words);
                        }

                        @Override
                        public void progress(int done, int total, long processedMs) {
                            job.segmentDone = done;
                            job.processedMs = processedMs;
                            int pct = total == 0 ? 90 : 10 + (int) (90.0 * done / total);
                            job.progress = Math.max(10, Math.min(99, pct));
                            JobStore.save(TranscribeService.this, job);
                            if (pct != lastPct[0]) {
                                lastPct[0] = pct;
                                notifyProgress(job, null, false);
                                JobEvents.post();
                            }
                        }

                        @Override
                        public boolean cancelled() {
                            return job.id.equals(cancelId) || stopping;
                        }
                    });

            job.warning = stats.warning;
            job.state = Job.DONE;
            job.progress = 100;
            job.segmentDone = segments.size();
            job.finishedAt = System.currentTimeMillis();
            job.wallMs = job.finishedAt - startedAt;
            if (job.wallMs > 0 && job.durationMs > 0) {
                job.rtf = job.durationMs / (double) job.wallMs;
            }
            JobStore.save(this, job);
            // The PCM is only needed while transcribing; the words are enough
            // for every export, and this keeps a queue of long files small.
            //noinspection ResultOfMethodCallIgnored
            pcm.delete();
            //noinspection ResultOfMethodCallIgnored
            JobStore.segmentsFile(this, job.id).delete();
            log("done " + job.name + " in " + job.wallMs + " ms ("
                    + String.format(Locale.US, "%.1f", job.rtf) + "x)");
            notifyDone(job);
        } catch (SegmentTranscriber.CancelledException e) {
            if (stopping) {
                // The service is being torn down, not cancelled by the user:
                // keep the finished segments and resume on the next start.
                job.state = Job.QUEUED;
                log("paused " + job.name + " at segment " + job.segmentDone);
            } else {
                job.state = Job.CANCELLED;
                job.finishedAt = System.currentTimeMillis();
                job.wallMs = job.finishedAt - startedAt;
                log("cancelled " + job.name);
            }
            JobStore.save(this, job);
        } catch (OutOfMemoryError e) {
            // Not fatal to the queue: report it precisely instead of a generic
            // failure, and let the next job run.
            job.state = Job.FAILED;
            job.error = "ran out of memory — the segment was too large";
            job.finishedAt = System.currentTimeMillis();
            JobStore.save(this, job);
            log("OOM " + job.name);
            // Reclaim the engine before the next job; it may be in a bad state.
            freeModels();
            notifyFailed(job);
        } catch (Throwable t) {
            String message = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            Log.e(TAG, "job failed: " + job.name, t);
            job.state = Job.FAILED;
            job.error = message;
            job.finishedAt = System.currentTimeMillis();
            JobStore.save(this, job);
            log("failed " + job.name + ": " + message);
            notifyFailed(job);
        } finally {
            activeId = null;
            cancelId = null;
            releaseWake();
            JobEvents.post();
        }
    }

    private void decode(Job job, File pcm) throws Exception {
        notifyProgress(job, "Reading " + job.name + "…", true);
        Uri uri = Uri.parse(job.uri);
        // Decode to a .part and rename only when complete: a process kill in
        // the middle of decoding must not leave a half file that looks usable.
        File part = new File(pcm.getParentFile(), "audio.part");
        //noinspection ResultOfMethodCallIgnored
        part.delete();
        AudioDecoder.Result r = AudioDecoder.decode(this, uri, part, new AudioDecoder.Progress() {
            @Override
            public void onProgress(int percent, long decodedMs) {
                int pct = percent < 0 ? 5 : Math.min(9, 1 + percent * 9 / 100);
                if (pct != job.progress) {
                    job.progress = pct;
                    notifyProgress(job, "Reading audio… " + (percent < 0 ? "" : percent + "%"),
                            percent < 0);
                    JobEvents.post();
                }
            }

            @Override
            public boolean cancelled() {
                return job.id.equals(cancelId) || stopping;
            }
        });
        job.durationMs = r.durationMs;
        if (r.frames < AudioDecoder.RATE / 2) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw new IllegalStateException("no usable audio in this file");
        }
        //noinspection ResultOfMethodCallIgnored
        pcm.delete();
        if (!part.renameTo(pcm)) {
            throw new IllegalStateException("could not store the decoded audio");
        }
        job.progress = 10;
        JobStore.save(this, job);
        log("decoded " + job.name + " " + r.durationMs + " ms in " + r.wallMs + " ms");
    }

    private void loadModels(String packPath, String vadPath) {
        if (models != 0 && packPath.equals(loadedPack)) {
            return;
        }
        freeModels();
        TinyAsr.nativePinFast();
        models = TinyAsr.nativeLoadPaths(packPath, vadPath, 0);
        if (models == 0) {
            throw new IllegalStateException("the engine could not load "
                    + new File(packPath).getName());
        }
        loadedPack = packPath;
    }

    private void freeModels() {
        if (models != 0) {
            try {
                TinyAsr.nativeFree(models);
            } catch (Throwable ignored) {
                // process is going away anyway
            }
            models = 0;
            loadedPack = null;
        }
    }

    /**
     * "auto" hands the engine every language in the pack; a code pins it to
     * one, which is one pass instead of one per language — and on short or
     * unclear audio the engine otherwise settles on English.
     */
    private String resolveLangs(String lang) {
        if (lang == null || lang.isEmpty() || "auto".equals(lang)) {
            int n = TinyAsr.nativeLangCount(models);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < n; i++) {
                String c = TinyAsr.nativeLang(models, i);
                if (c != null && !c.isEmpty()) {
                    if (sb.length() > 0) {
                        sb.append(',');
                    }
                    sb.append(c);
                }
            }
            return sb.length() == 0 ? "en" : sb.toString();
        }
        return lang;
    }

    private static String wordsText(JSONArray words) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < words.length(); i++) {
            JSONObject w = words.optJSONObject(i);
            if (w == null) {
                continue;
            }
            String t = w.optString("text", "");
            if (t.isEmpty()) {
                continue;
            }
            if (sb.length() > 0 && !w.optBoolean("join", false)) {
                sb.append(' ');
            }
            sb.append(t);
        }
        return sb.toString();
    }

    // --- notifications -------------------------------------------------------

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel ch = new NotificationChannel(CHANNEL,
                getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW);
        ch.setDescription(getString(R.string.channel_description));
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private void ensureForeground(String text) {
        Notification n = notification(text, 0, true);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
    }

    private void notifyProgress(Job job, String override, boolean indeterminate) {
        long now = System.currentTimeMillis();
        if (!indeterminate && now - lastNotifyAt < 700) {
            return;
        }
        lastNotifyAt = now;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        String text = override;
        if (text == null) {
            text = String.format(Locale.US, "%d%% · %s / %s", job.progress,
                    Captions.clock(job.processedMs), Captions.clock(job.durationMs));
            long elapsed = System.currentTimeMillis() - (runStartedAt > 0
                    ? runStartedAt : System.currentTimeMillis());
            if (job.processedMs > 0 && elapsed > 2000) {
                double rate = job.processedMs / (double) elapsed;
                if (rate > 0.2) {
                    text += String.format(Locale.US, " · %.1f× realtime", rate);
                }
            }
        }
        nm.notify(NOTIFICATION_ID, notification(text, job.progress, indeterminate));
    }

    private Notification notification(String text, int progress, boolean indeterminate) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setOngoing(!Job.DONE.equals(jobStateOf(activeId)))
                .setOnlyAlertOnce(true)
                .setShowWhen(false);
        if (indeterminate) {
            b.setProgress(0, 0, true);
        } else {
            b.setProgress(100, progress, false);
        }
        Job active = activeId == null ? null : JobStore.load(this, activeId);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        Intent open = active == null
                ? new Intent(this, MainActivity.class)
                : JobActivity.intent(this, active.id);
        b.setContentIntent(PendingIntent.getActivity(this, 1, open, flags));
        if (active != null) {
            Intent cancel = new Intent(this, TranscribeService.class)
                    .setAction(ACTION_CANCEL_JOB)
                    .putExtra(EXTRA_ID, active.id);
            b.addAction(new Notification.Action.Builder(null,
                    getString(R.string.cancel), PendingIntent.getService(this, 2, cancel, flags))
                    .build());
        }
        return b.build();
    }

    private String jobStateOf(String id) {
        if (id == null) {
            return "";
        }
        Job j = JobStore.load(this, id);
        return j == null ? "" : j.state;
    }

    private void notifyDone(Job job) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.ready_title))
                .setContentText(job.name)
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(this, 3,
                        JobActivity.intent(this, job.id), flags));
        nm.notify(NOTIFICATION_ID + 1, b.build());
    }

    private void notifyFailed(Job job) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.failed_title))
                .setContentText(job.name + " — " + job.error)
                .setStyle(new Notification.BigTextStyle().bigText(job.name + "\n" + job.error))
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(this, 4,
                        JobActivity.intent(this, job.id), flags));
        nm.notify(NOTIFICATION_ID + 2, b.build());
    }

    // --- misc ----------------------------------------------------------------

    private void acquireWake() {
        if (wake != null && wake.isHeld()) {
            return;
        }
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm == null) {
            return;
        }
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tinyasr:queue");
        wake.setReferenceCounted(false);
        wake.acquire();
    }

    private void releaseWake() {
        if (wake != null && wake.isHeld()) {
            wake.release();
        }
    }

    private void log(String line) {
        ModelStore.log(this, line);
    }

    @Override
    public void onDestroy() {
        stopping = true;
        releaseWake();
        Job job = activeId == null ? null : JobStore.load(this, activeId);
        if (job != null && Job.RUNNING.equals(job.state)) {
            // Next start picks it up at job.segmentDone.
            job.state = Job.QUEUED;
            JobStore.save(this, job);
        }
        freeModels();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
