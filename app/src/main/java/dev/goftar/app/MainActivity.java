package dev.goftar.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The home screen: models, the queue, the transcript and exports, the keyboard
 * setup and the speed switch.
 *
 * It is deliberately a plain Activity with a ScrollView of cards — the base
 * app had no AndroidX, and one screen of cards is all this needs. All the work
 * happens in {@link TranscribeService}; this screen only adds jobs and reads
 * their state, so it can be closed at any time.
 */
public class MainActivity extends Activity {

    private static final int REQ_MEDIA = 10;
    private static final int REQ_MODELS = 11;
    private static final int REQ_SAVE = 12;
    private static final int REQ_PERMS = 13;

    private Prefs prefs;
    private final List<File> packs = new ArrayList<>();
    private final List<String> langCodes = new ArrayList<>();
    private Spinner packSpinner;
    private Spinner langSpinner;
    private TextView modelStatus;
    private TextView status;
    private TextView out;
    private TextView partial;
    private TextView meta;
    private TextView queueSummary;
    private TextView queueEmpty;
    private TextView imeStatus;
    private ProgressBar prog;
    private LinearLayout queueBox;
    private Switch fastSwitch;
    private Button rec;
    private Button live;
    private LinearLayout remoteBox;
    private TextView remoteStatus;
    private EditText vocab;
    private ModelDownloader download;

    private WavRecorder recorder;
    private Live liveSession;
    private boolean populating;
    private String langsLoading;

    private View[] pages;
    private View[] navItems;
    private TextView navQueueBadge;
    private TextView heroTitle;
    private int tab;

    private final Runnable onJobs = this::refreshAll;

    private String shownJobId;
    private String pendingJobId;
    private int pendingFormat = -1;
    private String pendingContent;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ModelStore.dir(this);
        prefs = new Prefs(this);
        setContentView(R.layout.activity_main);

        packSpinner = findViewById(R.id.pack);
        langSpinner = findViewById(R.id.lang);
        modelStatus = findViewById(R.id.modelStatus);
        status = findViewById(R.id.status);
        out = findViewById(R.id.out);
        partial = findViewById(R.id.partial);
        meta = findViewById(R.id.meta);
        queueSummary = findViewById(R.id.queueSummary);
        queueEmpty = findViewById(R.id.queueEmpty);
        imeStatus = findViewById(R.id.imeStatus);
        prog = findViewById(R.id.prog);
        queueBox = findViewById(R.id.queueBox);
        fastSwitch = findViewById(R.id.fastSwitch);
        rec = findViewById(R.id.rec);
        live = findViewById(R.id.live);
        heroTitle = findViewById(R.id.heroTitle);
        navQueueBadge = findViewById(R.id.navQueueBadge);

        pages = new View[]{findViewById(R.id.pageTranscribe), findViewById(R.id.pageQueue),
                findViewById(R.id.pageKeyboard), findViewById(R.id.pageSettings)};
        navItems = new View[]{findViewById(R.id.navTranscribe), findViewById(R.id.navQueue),
                findViewById(R.id.navKeyboard), findViewById(R.id.navSettings)};
        for (int i = 0; i < navItems.length; i++) {
            final int index = i;
            navItems[i].setOnClickListener(v -> showTab(index));
        }
        showTab(prefs.tab());

        remoteBox = findViewById(R.id.remoteBox);
        remoteStatus = findViewById(R.id.remoteStatus);
        vocab = findViewById(R.id.vocab);
        if (vocab != null) {
            vocab.setText(prefs.replacements());
        }

        fastSwitch.setChecked(prefs.fastMode());
        fastSwitch.setOnCheckedChangeListener((b, checked) -> prefs.setFastMode(checked));

        findViewById(R.id.addMedia).setOnClickListener(v -> pickMedia());
        findViewById(R.id.importBtn).setOnClickListener(v -> pickModels());
        rec.setOnClickListener(v -> toggleRecording());
        live.setOnClickListener(v -> toggleLive());
        findViewById(R.id.copy).setOnClickListener(v -> copy());
        findViewById(R.id.shareBtn).setOnClickListener(v -> share());
        findViewById(R.id.txtBtn).setOnClickListener(v -> export(ExportFiles.TXT));
        findViewById(R.id.srtBtn).setOnClickListener(v -> export(ExportFiles.SRT));
        findViewById(R.id.srtWordsBtn).setOnClickListener(v -> export(ExportFiles.SRT_WORDS));
        findViewById(R.id.vttBtn).setOnClickListener(v -> export(ExportFiles.VTT));
        findViewById(R.id.jsonBtn).setOnClickListener(v -> export(ExportFiles.JSON));
        findViewById(R.id.enableIme).setOnClickListener(v -> openImeSettings());
        findViewById(R.id.switchIme).setOnClickListener(v -> showImePicker());
        findViewById(R.id.sttBtn).setOnClickListener(v -> openSttSettings());
        findViewById(R.id.clearFinished).setOnClickListener(v -> {
            JobStore.clearFinished(this);
            refreshJobs();
        });
        findViewById(R.id.removeBtn).setOnClickListener(v -> confirmRemoveModels());
        findViewById(R.id.logBtn).setOnClickListener(v -> copyLog());
        click(R.id.catalogBtn, this::loadCatalog);
        click(R.id.vocabSave, this::saveVocabulary);
        click(R.id.diagBtn, this::showDiagnostics);
        click(R.id.batteryBtn, this::askBattery);
        click(R.id.catalogSave, this::saveCatalogUrl);
        EditText catalogField = findViewById(R.id.catalogUrl);
        if (catalogField != null) {
            catalogField.setText(prefs.catalogUrl());
        }

        JobEvents.add(onJobs);
        refreshModels();
        refreshJobs();
        refreshImeStatus();
        requestPermissionsIfNeeded();
        loadCatalog();
        refreshWhenBundled();

        String last = prefs.lastJobId();
        if (!last.isEmpty()) {
            showJob(last);
        } else if (!prefs.lastText().isEmpty()) {
            showLiveText();
        } else {
            out.setText(R.string.empty_state);
        }
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshJobs();
        refreshImeStatus();
    }

    /** Switches pages; the bottom bar only reflects the choice. */
    private void showTab(int index) {
        if (pages == null || navItems == null || index < 0 || index >= pages.length) {
            return;
        }
        tab = index;
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
            navItems[i].setSelected(i == index);
        }
        if (prefs != null) {
            prefs.setTab(index);
        }
    }

    @Override
    protected void onDestroy() {
        JobEvents.remove(onJobs);
        if (recorder != null) {
            // Leaving the screen abandons the take; it is not queued silently.
            recorder.stop();
            recorder = null;
        }
        stopLive();
        super.onDestroy();
    }

    // --- intents -------------------------------------------------------------

    private void handleIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (uri != null) {
                addAndEnqueue(uri);
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (uris != null) {
                for (Uri uri : uris) {
                    addAndEnqueue(uri);
                }
            }
        } else if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            addAndEnqueue(intent.getData());
        }
    }

    private void addAndEnqueue(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
            // Not a document URI, or already usable for this process.
        }
        String name = JobStore.displayName(this, uri);
        enqueue(uri, name);
    }

    private void enqueue(Uri uri, String name) {
        File pack = selectedPack();
        if (pack == null || !ModelStore.hasVad(this)) {
            if (ModelStore.hasBundled(this)) {
                // First launch of the bundled build: the copy from assets is
                // still running. Queue the file instead of dropping it.
                status.setText(R.string.preparing);
                new Thread(() -> {
                    ModelStore.awaitBundled(20_000);
                    runOnUiThread(() -> {
                        refreshModels();
                        enqueueNow(uri, name);
                    });
                }, "wait-bundled").start();
                return;
            }
            int message = pack == null ? R.string.status_no_models : R.string.status_no_vad;
            status.setText(message);
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            showTab(3);
            return;
        }
        enqueueNow(uri, name);
    }

    private void enqueueNow(Uri uri, String name) {
        File pack = selectedPack();
        if (pack == null) {
            status.setText(R.string.status_no_models);
            Toast.makeText(this, R.string.status_no_models, Toast.LENGTH_LONG).show();
            showTab(3);
            return;
        }
        if (!ModelStore.hasVad(this)) {
            status.setText(R.string.status_no_vad);
            Toast.makeText(this, R.string.status_no_vad, Toast.LENGTH_LONG).show();
            showTab(3);
            return;
        }
        Job job = JobStore.create(this, name, uri.toString(), pack.getAbsolutePath(),
                selectedLang(), prefs.beam(), prefs.segmentSec());
        prefs.setLastJobId(job.id);
        prefs.setImePack(pack.getAbsolutePath());
        TranscribeService.enqueue(this, job);
        shownJobId = job.id;
        out.setText(R.string.copying_audio);
        meta.setText("");
        status.setText(R.string.queued_toast);
        Toast.makeText(this, R.string.queued_toast, Toast.LENGTH_SHORT).show();
        showTab(0);
        refreshJobs();
    }

    // --- models --------------------------------------------------------------

    private void refreshModels() {
        File previous = selectedPack();
        String previousPath = previous == null ? prefs.imePack() : previous.getAbsolutePath();
        packs.clear();
        packs.addAll(ModelStore.packs(this));

        List<String> names = new ArrayList<>();
        if (packs.isEmpty()) {
            names.add(getString(R.string.status_no_packs));
        } else {
            for (File f : packs) {
                names.add(f.getName());
            }
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        packSpinner.setAdapter(adapter);

        int selected = 0;
        for (int i = 0; i < packs.size(); i++) {
            if (packs.get(i).getAbsolutePath().equals(previousPath)) {
                selected = i;
            }
        }
        if (!packs.isEmpty()) {
            populating = true;
            packSpinner.setSelection(selected, false);
            populating = false;
            prefs.setImePack(packs.get(selected).getAbsolutePath());
            loadLangs(packs.get(selected));
        }
        packSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int pos,
                                       long id) {
                if (populating || pos < 0 || pos >= packs.size()) {
                    return;
                }
                prefs.setImePack(packs.get(pos).getAbsolutePath());
                loadLangs(packs.get(pos));
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
                // keep the current pack
            }
        });

        if (packs.isEmpty()) {
            modelStatus.setText(R.string.status_no_models);
        } else if (!ModelStore.hasVad(this)) {
            modelStatus.setText(R.string.status_no_vad);
        } else {
            modelStatus.setText(getString(R.string.status_models_ok,
                    packs.get(selected).getName()));
        }
        updateSetup();
    }

    /**
     * The bundled build unpacks its model on a background thread at process
     * start, which is usually still running when the first frame is drawn.
     * Repaint the model row once it lands so the screen does not claim the
     * app needs a download.
     */
    private void refreshWhenBundled() {
        if (!ModelStore.hasBundled(this) || !ModelStore.packs(this).isEmpty()) {
            return;
        }
        new Thread(() -> {
            if (ModelStore.awaitBundled(20_000)) {
                runOnUiThread(this::refreshModels);
            }
        }, "bundled-refresh").start();
    }

    private File selectedPack() {
        int pos = packSpinner == null ? 0 : packSpinner.getSelectedItemPosition();
        if (packs.isEmpty()) {
            return null;
        }
        return packs.get(Math.max(0, Math.min(packs.size() - 1, pos)));
    }

    private String selectedLang() {
        int pos = langSpinner == null ? 0 : langSpinner.getSelectedItemPosition();
        if (pos <= 0 || pos >= langCodes.size()) {
            return "auto";
        }
        return langCodes.get(pos);
    }

    /**
     * The language list only exists after the pack is loaded, so load it once,
     * read the codes, free it, and cache them in prefs. This thread never runs
     * while the queue is active with the same pack (see {@link #refreshJobs()}).
     */
    private void loadLangs(final File pack) {
        final String cached = prefs.langsFor(pack);
        if (!cached.isEmpty()) {
            populateLangs(cached.split(","));
            return;
        }
        // Never hold a second copy of the models while the queue is using
        // one: on a low-memory phone that is the difference between a queue
        // that finishes and one that is killed.
        for (Job job : JobStore.list(this)) {
            if (job.isActive()) {
                populateLangs(new String[0]);
                status.setText(getString(R.string.transcribing));
                return;
            }
        }
        if (pack.getAbsolutePath().equals(langsLoading)) {
            return;
        }
        langsLoading = pack.getAbsolutePath();
        modelStatus.setText(getString(R.string.loading_pack, pack.getName()));
        new Thread(() -> {
            long h = 0;
            String[] codes = new String[0];
            try {
                TinyAsr.nativePinFast();
                h = TinyAsr.nativeLoadPaths(pack.getAbsolutePath(),
                        ModelStore.vad(this).getAbsolutePath(), 0);
                if (h != 0) {
                    int n = TinyAsr.nativeLangCount(h);
                    codes = new String[n];
                    for (int i = 0; i < n; i++) {
                        codes[i] = TinyAsr.nativeLang(h, i);
                    }
                }
            } catch (Throwable t) {
                // leave the auto entry only
            } finally {
                if (h != 0) {
                    TinyAsr.nativeFree(h);
                }
            }
            final String[] result = codes;
            runOnUiThread(() -> {
                langsLoading = null;
                if (result.length > 0) {
                    prefs.setLangs(pack, String.join(",", result));
                    populateLangs(result);
                    modelStatus.setText(getString(R.string.status_models_ok, pack.getName()));
                } else {
                    modelStatus.setText(R.string.status_no_models);
                }
            });
        }, "tinyasr-langs").start();
    }

    private void populateLangs(String[] codes) {
        langCodes.clear();
        List<String> names = new ArrayList<>();
        langCodes.add("auto");
        names.add("Auto (all languages)");
        String chosen = packs.isEmpty() ? null : prefs.choiceFor(packs.get(
                Math.max(0, packSpinner.getSelectedItemPosition())));
        int selected = 0;
        for (String c : codes) {
            if (c == null || c.isEmpty()) {
                continue;
            }
            if (c.equals(chosen)) {
                selected = langCodes.size();
            }
            langCodes.add(c);
            names.add(c.toUpperCase(Locale.ROOT));
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        populating = true;
        langSpinner.setAdapter(adapter);
        langSpinner.setSelection(selected, false);
        populating = false;
        langSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int pos,
                                       long id) {
                if (populating || packs.isEmpty()) {
                    return;
                }
                File pack = selectedPack();
                if (pack == null) {
                    return;
                }
                String code = pos > 0 && pos < langCodes.size() ? langCodes.get(pos) : "auto";
                prefs.setChoice(pack, code);
                prefs.setImeLang("auto".equals(code) ? "" : code);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
                // keep the choice
            }
        });
    }

    private void pickMedia() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/*"})
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i, REQ_MEDIA);
    }

    private void pickModels() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(i, REQ_MODELS);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) {
            return;
        }
        if (requestCode == REQ_MEDIA) {
            if (data.getClipData() != null) {
                ClipData clip = data.getClipData();
                for (int i = 0; i < clip.getItemCount(); i++) {
                    addAndEnqueue(clip.getItemAt(i).getUri());
                }
            } else if (data.getData() != null) {
                addAndEnqueue(data.getData());
            }
        } else if (requestCode == REQ_MODELS) {
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) {
                ClipData clip = data.getClipData();
                for (int i = 0; i < clip.getItemCount(); i++) {
                    uris.add(clip.getItemAt(i).getUri());
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            importModels(uris);
        } else if (requestCode == REQ_SAVE && pendingContent != null) {
            try {
                ExportFiles.write(this, data.getData(), pendingContent);
                Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, getString(R.string.error_prefix, message(e)),
                        Toast.LENGTH_LONG).show();
            }
            pendingContent = null;
        }
    }

    private void importModels(final List<Uri> uris) {
        modelStatus.setText(getString(R.string.importing, uris.size()));
        new Thread(() -> {
            int ok = 0;
            String error = null;
            for (Uri uri : uris) {
                try {
                    ModelStore.importUri(this, uri);
                    ok++;
                } catch (Exception e) {
                    error = message(e);
                }
            }
            final int imported = ok;
            final String failure = error;
            runOnUiThread(() -> {
                if (failure != null) {
                    Toast.makeText(this, getString(R.string.error_prefix, failure),
                            Toast.LENGTH_LONG).show();
                }
                if (imported > 0) {
                    Toast.makeText(this, getString(R.string.imported, imported),
                            Toast.LENGTH_SHORT).show();
                    // Language caches can name a pack that was just replaced.
                    for (File p : ModelStore.packs(this)) {
                        prefs.setLangs(p, "");
                    }
                }
                refreshModels();
            });
        }, "tinyasr-import").start();
    }

    // --- queue & result ------------------------------------------------------

    private void refreshAll() {
        refreshJobs();
        if (shownJobId != null) {
            showJob(shownJobId);
        }
    }

    private void refreshJobs() {
        if (queueBox == null) {
            return;
        }
        List<Job> jobs = JobStore.list(this);
        queueBox.removeAllViews();
        int active = 0;
        int done = 0;
        LayoutInflater inflater = LayoutInflater.from(this);
        Job running = null;
        for (Job job : jobs) {
            if (job.isActive()) {
                active++;
            }
            if (Job.DONE.equals(job.state)) {
                done++;
            }
            if (Job.RUNNING.equals(job.state) && running == null) {
                running = job;
            }
            View row = inflater.inflate(R.layout.item_job, queueBox, false);
            TextView name = row.findViewById(R.id.name);
            TextView rowStatus = row.findViewById(R.id.status);
            ProgressBar rowProg = row.findViewById(R.id.prog);
            Button cancel = row.findViewById(R.id.cancelBtn);
            name.setText(job.name);
            rowStatus.setText(job.statusLine());
            rowProg.setProgress(job.progress);
            rowProg.setIndeterminate(Job.QUEUED.equals(job.state));
            rowProg.setVisibility(job.isActive() ? View.VISIBLE : View.GONE);
            cancel.setVisibility(job.isActive() ? View.VISIBLE : View.GONE);
            cancel.setOnClickListener(v -> {
                TranscribeService.cancel(this, job.id);
                refreshJobs();
            });
            row.findViewById(R.id.openBtn).setOnClickListener(v -> {
                shownJobId = job.id;
                prefs.setLastJobId(job.id);
                showJob(job.id);
            });
            row.setOnClickListener(v -> {
                shownJobId = job.id;
                prefs.setLastJobId(job.id);
                showJob(job.id);
                startActivity(JobActivity.intent(this, job.id));
            });
            queueBox.addView(row);
        }
        queueEmpty.setVisibility(jobs.isEmpty() ? View.VISIBLE : View.GONE);
        queueSummary.setText(getString(R.string.queue_active, active, done));
        updateQueueBadge(active);
        updateHero(running, jobs);

        if (running != null) {
            prog.setVisibility(View.VISIBLE);
            prog.setIndeterminate(false);
            prog.setProgress(running.progress);
            status.setText(running.name + " · " + running.statusLine());
        } else if (active > 0) {
            prog.setVisibility(View.VISIBLE);
            prog.setIndeterminate(true);
            status.setText(getString(R.string.transcribing));
        } else {
            prog.setVisibility(View.GONE);
            if (!jobs.isEmpty()) {
                status.setText(jobs.get(0).statusLine());
            } else {
                status.setText(R.string.hero_sub_idle);
            }
            if (langCodes.size() <= 1 && !packs.isEmpty()) {
                // The queue finished and the language list was skipped while
                // the models were in use; load it now.
                File pack = selectedPack();
                if (pack != null && prefs.langsFor(pack).isEmpty()) {
                    loadLangs(pack);
                }
            }
        }
    }

    private void updateQueueBadge(int active) {
        if (navQueueBadge == null) {
            return;
        }
        if (active > 0) {
            navQueueBadge.setText(String.valueOf(active));
            navQueueBadge.setVisibility(View.VISIBLE);
        } else {
            navQueueBadge.setVisibility(View.GONE);
        }
    }

    /** The one line that tells you what the app is doing right now. */
    private void updateHero(Job running, List<Job> jobs) {
        if (heroTitle == null) {
            return;
        }
        if (recorder != null && recorder.isRecording()) {
            heroTitle.setText(R.string.recording);
        } else if (liveSession != null) {
            heroTitle.setText(R.string.hero_title_live);
        } else if (running != null) {
            heroTitle.setText(running.name);
        } else if (!jobs.isEmpty() && Job.FAILED.equals(jobs.get(0).state)) {
            heroTitle.setText(R.string.hero_title_failed);
        } else if (!jobs.isEmpty() && Job.DONE.equals(jobs.get(0).state)) {
            heroTitle.setText(R.string.hero_title_done);
        } else {
            heroTitle.setText(R.string.hero_title_idle);
        }
    }

    private void showJob(String id) {
        Job job = JobStore.load(this, id);
        if (job == null) {
            showLiveText();
            return;
        }
        shownJobId = id;
        List<Captions.Word> words = JobStore.readWords(this, id);
        if (words.isEmpty()) {
            out.setText(Job.RUNNING.equals(job.state) || Job.QUEUED.equals(job.state)
                    ? R.string.transcribing : R.string.empty_state);
        } else {
            out.setText(Captions.text(words));
        }
        StringBuilder sb = new StringBuilder();
        sb.append(Captions.clock(job.durationMs));
        if (Job.DONE.equals(job.state)) {
            if (job.rtf > 0) {
                sb.append(String.format(Locale.US, " · %.1f× realtime", job.rtf));
            }
            sb.append(String.format(Locale.US, " · %d words", words.size()));
        } else if (Job.FAILED.equals(job.state)) {
            sb.append(" · ").append(job.state);
            if (job.error != null) {
                sb.append("\n").append(getString(R.string.error_prefix, job.error));
            }
        } else {
            sb.append(" · ").append(job.statusLine());
        }
        if (job.warning != null) {
            sb.append("\n").append(job.warning);
        }
        meta.setText(sb);
        setExportEnabled(!words.isEmpty());
    }

    private void showLiveText() {
        shownJobId = null;
        out.setText(prefs.lastText());
        meta.setText(prefs.lastMeta());
        setExportEnabled(!prefs.lastText().isEmpty());
    }

    private void setExportEnabled(boolean enabled) {
        for (int id : new int[]{R.id.txtBtn, R.id.srtBtn, R.id.srtWordsBtn, R.id.vttBtn,
                R.id.jsonBtn, R.id.copy, R.id.shareBtn}) {
            findViewById(id).setEnabled(enabled);
        }
    }

    private String currentText() {
        if (shownJobId != null) {
            return JobStore.text(this, shownJobId);
        }
        return out.getText().toString();
    }

    private String currentJobName() {
        if (shownJobId == null) {
            return "transcript";
        }
        Job job = JobStore.load(this, shownJobId);
        return job == null ? "transcript" : job.name;
    }

    private void export(int format) {
        String content;
        String name;
        if (shownJobId != null) {
            Job job = JobStore.load(this, shownJobId);
            if (job == null) {
                return;
            }
            content = ExportFiles.content(this, job, format);
            name = ExportFiles.fileName(job, format);
        } else {
            content = out.getText().toString();
            name = ExportFiles.fileName(new Job(), format);
            if (format != ExportFiles.TXT) {
                Toast.makeText(this, R.string.nothing_to_save, Toast.LENGTH_SHORT).show();
                return;
            }
        }
        if (content.trim().isEmpty()) {
            Toast.makeText(this, R.string.nothing_to_save, Toast.LENGTH_SHORT).show();
            return;
        }
        pendingContent = content;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(ExportFiles.mime(format))
                .putExtra(Intent.EXTRA_TITLE, name);
        startActivityForResult(i, REQ_SAVE);
    }

    private void copy() {
        String text;
        if (shownJobId != null) {
            text = JobStore.text(this, shownJobId);
        } else {
            text = out.getText().toString();
        }
        if (text.isEmpty()) {
            Toast.makeText(this, R.string.nothing_to_save, Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("transcript", text));
        }
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show();
    }

    private void share() {
        try {
            String text;
            String name;
            if (shownJobId != null) {
                Job job = JobStore.load(this, shownJobId);
                if (job == null) {
                    return;
                }
                text = ExportFiles.content(this, job, ExportFiles.TXT);
                name = ExportFiles.fileName(job, ExportFiles.TXT);
            } else {
                text = out.getText().toString();
                name = ExportFiles.fileName(new Job(), ExportFiles.TXT);
            }
            if (text.trim().isEmpty()) {
                Toast.makeText(this, R.string.nothing_to_share, Toast.LENGTH_SHORT).show();
                return;
            }
            File f = ShareFiles.newFile(this, name, text);
            Uri uri = ShareFiles.shareUri(this, f);
            if (uri == null) {
                Toast.makeText(this, R.string.nothing_to_share, Toast.LENGTH_SHORT).show();
                return;
            }
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, getString(R.string.share_transcript)));
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.error_prefix, message(e)),
                    Toast.LENGTH_LONG).show();
        }
    }

    // --- recording -----------------------------------------------------------

    private void toggleRecording() {
        if (recorder != null && recorder.isRecording()) {
            stopRecording();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_PERMS);
            return;
        }
        try {
            File dir = new File(getFilesDir(), "recordings");
            if (!dir.isDirectory() && !dir.mkdirs()) {
                dir = getCacheDir();
            }
            File file = new File(dir, "note-" + System.currentTimeMillis() + ".wav");
            recorder = new WavRecorder();
            recorder.start(file);
            rec.setText(R.string.stop_recording);
            status.setText(R.string.recording);
            prog.setVisibility(View.VISIBLE);
            prog.setIndeterminate(true);
        } catch (Exception e) {
            recorder = null;
            Toast.makeText(this, getString(R.string.error_prefix, message(e)),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void stopRecording() {
        if (recorder == null) {
            return;
        }
        File file = recorder.stop();
        recorder = null;
        rec.setText(R.string.record);
        prog.setVisibility(View.GONE);
        if (file == null || file.length() < 44 + 3200) {
            status.setText(R.string.recording_empty);
            return;
        }
        enqueue(Uri.fromFile(file), "recording-" + System.currentTimeMillis() + ".wav");
        status.setText(R.string.queued_toast);
    }

    // --- live ----------------------------------------------------------------

    private void toggleLive() {
        if (liveSession != null) {
            liveSession.stop();
            liveSession = null;
            live.setText(R.string.live);
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_PERMS);
            return;
        }
        File pack = selectedPack();
        if (pack == null || !ModelStore.hasVad(this)) {
            Toast.makeText(this, R.string.status_no_models, Toast.LENGTH_LONG).show();
            return;
        }
        liveSession = new Live(pack);
        liveSession.start();
        live.setText(R.string.stop_live);
        prog.setVisibility(View.VISIBLE);
        prog.setIndeterminate(true);
        status.setText(R.string.live_starting);
    }

    private void stopLive() {
        if (liveSession != null) {
            liveSession.stop();
            liveSession = null;
            live.setText(R.string.live);
            prog.setVisibility(View.GONE);
        }
    }

    /**
     * A live session inside the activity: the same stream API the recognition
     * service uses, with partial words shown in the accent line.
     */
    private final class Live {
        private final File pack;
        private final HandlerThread thread;
        private final Handler engine;
        private final MicCapture capture = new MicCapture();
        private volatile long models;
        private volatile long session;
        private final StringBuilder committed = new StringBuilder();
        private volatile String partialText = "";
        private volatile boolean stopped;
        private String composed = "";

        Live(File pack) {
            this.pack = pack;
            thread = new HandlerThread("tinyasr-live");
            thread.start();
            engine = new Handler(thread.getLooper());
        }

        void start() {
            engine.post(() -> {
                try {
                    models = TinyAsr.nativeLoadPaths(pack.getAbsolutePath(),
                            ModelStore.vad(MainActivity.this).getAbsolutePath(), 0);
                    if (models == 0) {
                        runOnUiThread(() -> {
                            status.setText(R.string.status_no_models);
                            stopLive();
                        });
                        return;
                    }
                    String lang = selectedLang();
                    String pinned = "auto".equals(lang) ? null : lang;
                    session = TinyAsr.nativeSessionNew(models, pinned, pinned, prefs.beam());
                    if (session == 0) {
                        runOnUiThread(() -> status.setText(R.string.err_session));
                        return;
                    }
                    capture.start((pcm, length, level) -> {
                        if (stopped) {
                            return;
                        }
                        float[] f = Engine.pcm16ToFloat(pcm, length);
                        engine.post(() -> push(f));
                    });
                    runOnUiThread(() -> status.setText(R.string.live));
                } catch (Throwable t) {
                    runOnUiThread(() -> status.setText(getString(R.string.error_prefix,
                            message(t))));
                }
            });
        }

        private void push(float[] f) {
            try {
                if (session == 0 || stopped) {
                    return;
                }
                String json = TinyAsr.nativeSessionPush(session, f, f.length);
                if (json != null && json.length() > 2) {
                    Transcript.dispatch(json, new Transcript.Sink() {
                        @Override
                        public void commit(String text) {
                            if (committed.length() > 0) {
                                committed.append(' ');
                            }
                            committed.append(text);
                        }

                        @Override
                        public void partial(String text) {
                            partialText = text;
                        }

                        @Override
                        public void language(String l) {
                            // keep the chosen language
                        }
                    });
                }
                String next = committed + partialText;
                if (!next.equals(composed)) {
                    composed = next;
                    runOnUiThread(() -> {
                        out.setText(committed.toString());
                        partial.setText(partialText);
                    });
                }
            } catch (Throwable t) {
                runOnUiThread(() -> status.setText(getString(R.string.error_prefix,
                        message(t))));
            }
        }

        void stop() {
            stopped = true;
            new Thread(() -> {
                capture.stop();
                engine.post(() -> {
                    try {
                        if (session != 0) {
                            String json = TinyAsr.nativeSessionFinish(session);
                            if (json != null && json.length() > 2) {
                                Transcript.dispatch(json, new Transcript.Sink() {
                                    @Override
                                    public void commit(String text) {
                                        if (committed.length() > 0) {
                                            committed.append(' ');
                                        }
                                        committed.append(text);
                                    }

                                    @Override
                                    public void partial(String text) {
                                        partialText = text;
                                    }

                                    @Override
                                    public void language(String l) {
                                        // ignore
                                    }
                                });
                            }
                        }
                    } catch (Throwable ignored) {
                        // the text we already have is still shown
                    } finally {
                        if (session != 0) {
                            TinyAsr.nativeSessionFree(session);
                            session = 0;
                        }
                        if (models != 0) {
                            TinyAsr.nativeFree(models);
                            models = 0;
                        }
                    }
                    String text = (committed + " " + partialText).trim();
                    runOnUiThread(() -> {
                        partial.setText("");
                        out.setText(text.isEmpty() ? getString(R.string.empty_state) : text);
                        meta.setText(R.string.meta_live);
                        status.setText(R.string.live);
                        prefs.setLastResult(text, getString(R.string.meta_live));
                        shownJobId = null;
                        setExportEnabled(!text.isEmpty());
                        prog.setVisibility(View.GONE);
                    });
                    thread.quitSafely();
                });
            }, "tinyasr-live-stop").start();
        }
    }

    // --- keyboard & dictation ------------------------------------------------

    private void refreshImeStatus() {
        updateSetup();
    }

    private boolean micGranted() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean imeEnabled() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm == null) {
                return false;
            }
            for (android.view.inputmethod.InputMethodInfo info : imm.getEnabledInputMethodList()) {
                if (info.getId().startsWith(getPackageName())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            // settings shows the truth
        }
        return false;
    }

    private boolean imeSelected() {
        try {
            String cur = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.DEFAULT_INPUT_METHOD);
            return cur != null && cur.startsWith(getPackageName() + "/");
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * The four things that stand between an install and a working keyboard,
     * ticked from the real system state rather than from what the app hopes.
     */
    private void updateSetup() {
        if (imeStatus == null) {
            return;
        }
        boolean models = !packs.isEmpty() && ModelStore.hasVad(this);
        StringBuilder sb = new StringBuilder();
        sb.append(getString(R.string.setup_title)).append('\n');
        step(sb, micGranted(), R.string.setup_mic);
        step(sb, models, R.string.setup_models);
        step(sb, imeEnabled(), R.string.setup_ime);
        step(sb, imeSelected(), R.string.setup_selected);
        sb.append(imeEnabled() ? getString(R.string.keyboard_enabled)
                : getString(R.string.keyboard_disabled));
        imeStatus.setText(sb);
    }

    private void step(StringBuilder sb, boolean ok, int label) {
        sb.append(ok ? "\u2713 " : "\u25CB ").append(getString(label)).append('\n');
    }

    private void click(int id, Runnable action) {
        View v = findViewById(id);
        if (v != null) {
            v.setOnClickListener(x -> action.run());
        }
    }

    private void openImeSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
        Toast.makeText(this, R.string.keyboard_disabled, Toast.LENGTH_LONG).show();
    }

    private void showImePicker() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showInputMethodPicker();
            }
        } catch (Throwable t) {
            openImeSettings();
        }
    }

    private void openSttSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
        Toast.makeText(this, R.string.stt_hint, Toast.LENGTH_LONG).show();
    }

    // --- model downloads -----------------------------------------------------

    /**
     * Fetches the pack list. The "foss" flavor has no network permission, so
     * it says so and points at the import button instead of failing with an
     * exception nobody can act on.
     */
    private void loadCatalog() {
        if (remoteStatus == null || remoteBox == null) {
            return;
        }
        if (ModelStore.hasBundled(this)) {
            remoteBox.removeAllViews();
            remoteStatus.setText(R.string.catalog_bundled);
            return;
        }
        if (!getResources().getBoolean(R.bool.network_downloads)) {
            remoteStatus.setText(R.string.catalog_offline_build);
            return;
        }
        remoteStatus.setText(R.string.catalog_loading);
        remoteBox.removeAllViews();
        final String url = ModelCatalog.url(this);
        new Thread(() -> {
            try {
                final List<ModelCatalog.Entry> entries = ModelCatalog.fetch(url);
                runOnUiThread(() -> showCatalog(entries));
            } catch (Exception e) {
                final String why = message(e);
                runOnUiThread(() -> {
                    if (remoteStatus != null) {
                        remoteStatus.setText(getString(R.string.catalog_failed, why));
                    }
                });
            }
        }, "goftar-catalog").start();
    }

    private void showCatalog(List<ModelCatalog.Entry> entries) {
        if (remoteBox == null) {
            return;
        }
        remoteStatus.setText(getString(R.string.downloads_hint));
        remoteBox.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(this);
        for (ModelCatalog.Entry entry : entries) {
            View row = inflater.inflate(R.layout.item_model, remoteBox, false);
            TextView name = row.findViewById(R.id.name);
            TextView sub = row.findViewById(R.id.sub);
            Button btn = row.findViewById(R.id.downloadBtn);
            boolean installed = new File(ModelStore.dir(this), entry.file).isFile();
            name.setText(entry.name);
            String detail = entry.sizeLabel();
            if (!entry.langs.isEmpty()) {
                detail = entry.langs + " \u00b7 " + detail;
            }
            sub.setText(detail);
            btn.setText(installed ? R.string.installed : R.string.download);
            btn.setEnabled(!installed);
            btn.setOnClickListener(v -> startDownload(entry, btn));
            remoteBox.addView(row);
        }
    }

    private void startDownload(final ModelCatalog.Entry entry, final Button btn) {
        if (download != null) {
            download.cancel();
        }
        btn.setEnabled(false);
        final String label = entry.name;
        download = ModelDownloader.start(this, entry, new ModelDownloader.Listener() {
            @Override
            public void progress(long done, long total) {
                if (total <= 0) {
                    return;
                }
                final int pct = (int) Math.min(100, done * 100 / total);
                runOnUiThread(() -> btn.setText(getString(R.string.download_progress, label, pct)));
            }

            @Override
            public void done(File file) {
                runOnUiThread(() -> {
                    btn.setText(R.string.installed);
                    Toast.makeText(MainActivity.this,
                            getString(R.string.download_done, entry.file), Toast.LENGTH_SHORT).show();
                    // A new pack invalidates the cached language list.
                    for (File p : ModelStore.packs(MainActivity.this)) {
                        prefs.setLangs(p, "");
                    }
                    refreshModels();
                });
            }

            @Override
            public void error(String why) {
                runOnUiThread(() -> {
                    btn.setEnabled(true);
                    btn.setText(R.string.download);
                    Toast.makeText(MainActivity.this,
                            getString(R.string.download_failed, why), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    // --- vocabulary & diagnostics --------------------------------------------

    private void saveCatalogUrl() {
        EditText field = findViewById(R.id.catalogUrl);
        if (field == null) {
            return;
        }
        prefs.setCatalogUrl(field.getText().toString());
        Toast.makeText(this, R.string.catalog_url_saved, Toast.LENGTH_SHORT).show();
        loadCatalog();
    }

    private void saveVocabulary() {
        if (vocab == null) {
            return;
        }
        prefs.setReplacements(vocab.getText().toString());
        Toast.makeText(this, R.string.vocab_saved, Toast.LENGTH_SHORT).show();
    }

    private void showDiagnostics() {
        StringBuilder sb = new StringBuilder();
        sb.append("ABI: ").append(Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "?");
        sb.append("\nAndroid ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        int v = -1;
        try {
            v = TinyAsr.nativeVersion();
        } catch (Throwable ignored) {
            // library missing on this ABI
        }
        sb.append("Engine: ").append(v < 0 ? "unavailable" : "v" + v).append('\n');
        for (File p : ModelStore.packs(this)) {
            sb.append(p.getName()).append(' ')
                    .append(String.format(Locale.US, "%.1f MB", p.length() / 1048576.0))
                    .append(" \u00b7 ").append(ModelStore.fingerprint(p)).append('\n');
        }
        sb.append(ModelStore.VAD).append(": ")
                .append(ModelStore.hasVad(this) ? "ok" : "missing").append('\n');
        sb.append("Mic: ").append(micGranted() ? "granted" : "denied").append('\n');
        sb.append("Keyboard: ").append(imeEnabled() ? "enabled" : "disabled")
                .append(imeSelected() ? ", selected" : "").append('\n');
        sb.append("Catalog: ").append(ModelCatalog.url(this)).append('\n');
        String marker = prefs.lastCrash();
        sb.append("Last native marker: ").append(marker == null ? "none" : marker);
        new AlertDialog.Builder(this)
                .setTitle(R.string.diagnostics)
                .setMessage(sb.toString())
                .setPositiveButton(R.string.copy_text, (d, w) -> copyText(sb.toString()))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void copyText(String value) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("goftar", value));
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show();
        }
    }

    /** Long queues outlive battery optimisation; ask once, without nagging. */
    private void askBattery() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
                Toast.makeText(this, R.string.battery_already, Toast.LENGTH_SHORT).show();
                return;
            }
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, R.string.battery_denied, Toast.LENGTH_LONG).show();
        }
    }

    // --- maintenance ---------------------------------------------------------

    private void confirmRemoveModels() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.remove_models)
                .setMessage(R.string.remove_models_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.remove, (d, w) -> {
                    ModelStore.clear(this);
                    prefs.clearLastResult();
                    Toast.makeText(this, R.string.models_removed, Toast.LENGTH_SHORT).show();
                    refreshModels();
                })
                .show();
    }

    private void copyLog() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("tinyasr log",
                    ModelStore.readLog(this)));
            Toast.makeText(this, R.string.log_copied, Toast.LENGTH_SHORT).show();
        }
    }

    // --- permissions ---------------------------------------------------------

    private void requestPermissionsIfNeeded() {
        List<String> want = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            want.add(Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            want.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!want.isEmpty()) {
            requestPermissions(want.toArray(new String[0]), REQ_PERMS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMS) {
            refreshImeStatus();
        }
    }

    private static String message(Throwable t) {
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }
}
