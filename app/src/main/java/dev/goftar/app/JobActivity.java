package dev.goftar.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * One job in detail: the full transcript, a caption list that plays the
 * original audio from the line you tap, and export to every format.
 *
 * The review step exists because no recognizer is perfect: fixing a name means
 * hearing that second again, so a cue is a play button as much as a line of
 * text. It also re-queues a failed job with the same settings.
 */
public class JobActivity extends Activity {

    private static final String EXTRA_ID = "id";
    private static final int REQ_SAVE = 20;

    private String jobId;
    private Job job;
    private Prefs prefs;
    private TextView title;
    private TextView status;
    private TextView text;
    private TextView meta;
    private LinearLayout cues;
    private Button playBtn;
    private ProgressBar prog;
    private MediaPlayer player;
    private double pendingSeek = -1;
    private final Runnable onJobs = this::refresh;
    private String pendingContent;

    public static Intent intent(Context context, String jobId) {
        return new Intent(context, JobActivity.class).putExtra(EXTRA_ID, jobId);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ModelStore.dir(this);
        prefs = new Prefs(this);
        jobId = getIntent().getStringExtra(EXTRA_ID);
        if (jobId == null) {
            finish();
            return;
        }
        setContentView(R.layout.activity_job);
        title = findViewById(R.id.title);
        status = findViewById(R.id.status);
        text = findViewById(R.id.text);
        meta = findViewById(R.id.meta);
        cues = findViewById(R.id.cues);
        playBtn = findViewById(R.id.playBtn);
        prog = findViewById(R.id.prog);

        findViewById(R.id.txtBtn).setOnClickListener(v -> export(ExportFiles.TXT));
        findViewById(R.id.srtBtn).setOnClickListener(v -> export(ExportFiles.SRT));
        findViewById(R.id.srtWordsBtn).setOnClickListener(v -> export(ExportFiles.SRT_WORDS));
        findViewById(R.id.vttBtn).setOnClickListener(v -> export(ExportFiles.VTT));
        findViewById(R.id.jsonBtn).setOnClickListener(v -> export(ExportFiles.JSON));
        findViewById(R.id.shareBtn).setOnClickListener(v -> share());
        findViewById(R.id.retryBtn).setOnClickListener(v -> retry());
        findViewById(R.id.deleteBtn).setOnClickListener(v -> confirmDelete());
        text.setOnClickListener(v -> copy());
        playBtn.setOnClickListener(v -> togglePlay());
        findViewById(R.id.backBtn).setOnClickListener(v -> finish());

        JobEvents.add(onJobs);
        refresh();
    }

    @Override
    protected void onDestroy() {
        JobEvents.remove(onJobs);
        releasePlayer();
        super.onDestroy();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (player != null && player.isPlaying()) {
            player.pause();
            setPlayLabel(false);
        }
    }

    private void refresh() {
        job = JobStore.load(this, jobId);
        if (job == null) {
            finish();
            return;
        }
        title.setText(job.name);
        status.setText(job.statusLine());
        prog.setProgress(job.progress);
        prog.setIndeterminate(Job.QUEUED.equals(job.state)
                || (Job.RUNNING.equals(job.state) && job.progress < 10));
        prog.setVisibility(job.isActive() ? View.VISIBLE : View.GONE);

        List<Captions.Word> words = JobStore.readWords(this, jobId);
        text.setText(words.isEmpty()
                ? (job.isActive() ? getString(R.string.transcribing)
                : getString(R.string.empty_state))
                : Captions.text(words));

        StringBuilder sb = new StringBuilder();
        sb.append(Captions.clock(job.durationMs));
        sb.append(" · ").append(words.size()).append(" words");
        if (Job.DONE.equals(job.state) && job.rtf > 0) {
            sb.append(String.format(Locale.US, " · %.1f× realtime", job.rtf));
            if (job.wallMs > 0) {
                sb.append(" · ").append(Captions.clock(job.wallMs)).append(" processing");
            }
        }
        if (job.error != null) {
            sb.append("\n").append(getString(R.string.error_prefix, job.error));
        }
        if (job.warning != null) {
            sb.append("\n").append(job.warning);
        }
        meta.setText(sb);

        List<Captions.Cue> list = Captions.cues(words);
        buildCues(list);
        for (int id : new int[]{R.id.txtBtn, R.id.srtBtn, R.id.srtWordsBtn, R.id.vttBtn,
                R.id.jsonBtn, R.id.shareBtn, R.id.playBtn}) {
            findViewById(id).setEnabled(!words.isEmpty() || id == R.id.playBtn);
        }
    }

    /** Every cue is a row you can tap: it plays the audio from that moment. */
    private void buildCues(List<Captions.Cue> list) {
        if (cues == null) {
            return;
        }
        cues.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(this);
        for (final Captions.Cue cue : list) {
            View row = inflater.inflate(R.layout.item_cue, cues, false);
            TextView time = row.findViewById(R.id.time);
            TextView body = row.findViewById(R.id.body);
            time.setText(Captions.clock(Math.round(cue.start * 1000)));
            body.setText(cue.text);
            row.setOnClickListener(v -> playFrom(cue.start));
            cues.addView(row);
        }
    }

    // --- playback ------------------------------------------------------------

    private void togglePlay() {
        if (player == null) {
            playFrom(0);
            return;
        }
        try {
            if (player.isPlaying()) {
                player.pause();
                setPlayLabel(false);
            } else {
                player.start();
                setPlayLabel(true);
            }
        } catch (Throwable t) {
            releasePlayer();
            playFrom(0);
        }
    }

    private void playFrom(double seconds) {
        job = JobStore.load(this, jobId);
        if (job == null || job.uri == null || job.uri.isEmpty()) {
            Toast.makeText(this, R.string.no_audio, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            if (player == null) {
                player = new MediaPlayer();
                player.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build());
                player.setDataSource(this, Uri.parse(job.uri));
                pendingSeek = seconds;
                player.setOnPreparedListener(mp -> {
                    if (pendingSeek >= 0) {
                        mp.seekTo((int) Math.round(pendingSeek * 1000));
                        pendingSeek = -1;
                    }
                    mp.start();
                    setPlayLabel(true);
                });
                player.setOnCompletionListener(mp -> setPlayLabel(false));
                player.setOnErrorListener((mp, what, extra) -> {
                    Toast.makeText(this, R.string.no_audio, Toast.LENGTH_SHORT).show();
                    releasePlayer();
                    return true;
                });
                // prepare() would block the UI thread on a large video.
                player.prepareAsync();
                return;
            }
            player.seekTo((int) Math.round(Math.max(0, seconds) * 1000));
            player.start();
            setPlayLabel(true);
        } catch (Throwable t) {
            Toast.makeText(this, R.string.no_audio, Toast.LENGTH_SHORT).show();
            releasePlayer();
        }
    }

    private void setPlayLabel(boolean playing) {
        if (playBtn != null) {
            playBtn.setText(playing ? R.string.pause : R.string.play);
        }
    }

    private void releasePlayer() {
        if (player != null) {
            try {
                player.release();
            } catch (Throwable ignored) {
                // already gone
            }
            player = null;
        }
        setPlayLabel(false);
    }

    // --- exports -------------------------------------------------------------

    private void export(int format) {
        job = JobStore.load(this, jobId);
        if (job == null) {
            return;
        }
        String content = ExportFiles.content(this, job, format);
        if (content.trim().isEmpty()) {
            Toast.makeText(this, R.string.nothing_to_save, Toast.LENGTH_SHORT).show();
            return;
        }
        pendingContent = content;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(ExportFiles.mime(format))
                .putExtra(Intent.EXTRA_TITLE, ExportFiles.fileName(job, format));
        startActivityForResult(i, REQ_SAVE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_SAVE && resultCode == RESULT_OK && data != null
                && pendingContent != null) {
            try {
                ExportFiles.write(this, data.getData(), pendingContent);
                Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, getString(R.string.error_prefix,
                        e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()),
                        Toast.LENGTH_LONG).show();
            }
            pendingContent = null;
        }
    }

    private void share() {
        job = JobStore.load(this, jobId);
        if (job == null) {
            return;
        }
        try {
            String content = ExportFiles.content(this, job, ExportFiles.SRT);
            if (content.trim().isEmpty()) {
                Toast.makeText(this, R.string.nothing_to_share, Toast.LENGTH_SHORT).show();
                return;
            }
            String name = ExportFiles.fileName(job, ExportFiles.SRT);
            File f = ShareFiles.newFile(this, name, content);
            Uri uri = ShareFiles.shareUri(this, f);
            if (uri == null) {
                return;
            }
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType(ExportFiles.mime(ExportFiles.SRT))
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, getString(R.string.share_export, ".srt")));
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.error_prefix,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void copy() {
        String content = JobStore.text(this, jobId);
        if (content.isEmpty()) {
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("transcript", content));
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show();
        }
    }

    private void retry() {
        job = JobStore.load(this, jobId);
        if (job == null) {
            return;
        }
        if (job.packPath == null || !new File(job.packPath).isFile()) {
            Toast.makeText(this, R.string.status_no_models, Toast.LENGTH_LONG).show();
            return;
        }
        Job again = JobStore.create(this, job.name, job.uri, job.packPath, job.lang,
                job.beam, job.segmentSec);
        TranscribeService.enqueue(this, again);
        startActivity(intent(this, again.id));
        finish();
    }

    private void confirmDelete() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.delete)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.delete, (d, w) -> {
                    JobStore.delete(this, jobId);
                    prefs.clearLastResult();
                    finish();
                })
                .show();
    }
}
