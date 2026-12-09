package com.alonmeller.slil.app;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;

import com.alonmeller.slil.core.Const;
import com.alonmeller.slil.core.engine.Engine;
import com.alonmeller.slil.core.engine.Ops;
import com.alonmeller.slil.core.engine.RegionFx;
import com.alonmeller.slil.core.engine.UndoStack;
import com.alonmeller.slil.core.io.WavWriter;
import com.alonmeller.slil.core.model.Session;
import com.alonmeller.slil.core.model.Fades;
import com.alonmeller.slil.core.model.Regions;
import com.alonmeller.slil.core.model.SessionStore;
import com.alonmeller.slil.core.model.TrackState;
import com.alonmeller.slil.ui.Command;
import com.alonmeller.slil.ui.Panel;
import com.alonmeller.slil.ui.Strings;
import com.alonmeller.slil.ui.Theme;
import com.alonmeller.slil.ui.Timeline;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The app: holds the session, the panel and the audio loop, and answers the panel's requests. */
@SuppressWarnings("deprecation")       // the older system-UI and vibrator calls still cover Android 8
public final class MainActivity extends Activity implements Panel.Host, Engine.Listener, AudioIo.Events {
    private static final int REQ_MIC = 1, REQ_IMPORT = 2, REQ_SAVE = 3, REQ_OPEN_ZIP = 4, REQ_NOTIFY = 5;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService work = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "slil-work");
        t.setDaemon(true);
        return t;
    });

    private Prefs prefs;
    private SessionStore store;
    private volatile Session session;
    private Engine engine;
    private AudioIo io;
    private Panel panel;
    private PanelView view;
    private AudioService service;
    private boolean bound;
    private boolean micGranted;
    private File saveSource;
    private String saveName;
    private int importTrack = -1;
    private boolean sessionZipImport;
    private Dialogs.Progress progress;

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((AudioService.Local) binder).service();
            service.setStopHandler(() -> { if (engine != null) engine.stop(); });
            bound = true;
            syncService();
        }
        @Override public void onServiceDisconnected(ComponentName name) { service = null; bound = false; }
    };

    // ------------------------------------------------------------ lifecycle

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = new Prefs(this);
        applyLanguage();
        ShareProvider.cleanOld(this);
        store = new SessionStore(new File(getFilesDir(), "sessions"));
        engine = new Engine(new File(getCacheDir(), "undo"));
        engine.setListener(this);
        engine.start();
        openLastSession();
        panel = new Panel(engine, this);
        panel.desk = onADesk();
        applyTheme();
        view = new PanelView(this, panel);
        setContentView(view);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getWindow().getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        applySystemBars();
        io = new AudioIo(this, engine, prefs, this);
        micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        bindService(new Intent(this, AudioService.class), conn, Context.BIND_AUTO_CREATE);
        if (!micGranted) requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, REQ_MIC);
        else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
        }
        if (!prefs.seenHelp()) {
            prefs.setSeenHelp(true);
            main.post(this::openHelp);
        }
        handleIncoming(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncoming(intent);
    }

    /** A file was shared into the app, or opened with it. */
    private void handleIncoming(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        Uri uri = null;
        if (Intent.ACTION_SEND.equals(action)) {
            android.os.Parcelable p = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (p instanceof Uri) uri = (Uri) p;
        } else if (Intent.ACTION_VIEW.equals(action)) {
            uri = intent.getData();
        }
        if (uri == null) return;
        intent.setAction(null);
        final Uri u = uri;
        String type = intent.getType();
        boolean zip = (type != null && type.contains("zip")) || String.valueOf(u).toLowerCase(Locale.US).endsWith(".zip");
        main.post(() -> {
            if (zip) importZip(u);
            else { importTrack = -1; askImportTarget(u); }
        });
    }

    @Override protected void onStart() {
        super.onStart();
        io.start(micGranted);
        applyKeepAwake();
        applyDesk();
        tick();
    }

    @Override protected void onStop() {
        super.onStop();
        saveSoon();
        // While the tape is rolling the service keeps the audio alive in the background.
        if (!engine.isRolling()) io.stop();
    }

    @Override protected void onDestroy() {
        if (bound) { try { unbindService(conn); } catch (RuntimeException ignored) { } bound = false; }
        io.stop();
        engine.awaitIdle(2000);
        engine.shutdown();
        saveNow();
        if (session != null) session.close();
        work.shutdown();
        stopService(new Intent(this, AudioService.class));
        super.onDestroy();
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        applyTheme();
        applySystemBars();
        applyDesk();
        panel.relayout();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        // Coming back from a dialog or another app brings the bars back; hide them again.
        if (focused) applySystemBars();
    }

    private boolean landscape() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    /**
     * On its side the panel takes the whole screen, with the status and
     * navigation bars out of the way until swiped for. Upright they stay.
     */
    private void applySystemBars() {
        boolean full = landscape();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(!full);
            android.view.WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                if (full) {
                    c.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    c.hide(android.view.WindowInsets.Type.systemBars());
                } else {
                    c.show(android.view.WindowInsets.Type.systemBars());
                }
            }
        } else {
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
            if (full) {
                flags |= View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            }
            if (!panel.theme.dark) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
    }

    private void applyKeepAwake() {
        if (prefs.keepAwake()) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void applyLanguage() {
        int l = prefs.language();
        if (l == Prefs.LANG_AUTO) {
            String lang = Locale.getDefault().getLanguage();
            Strings.hebrew = "he".equals(lang) || "iw".equals(lang);
        } else {
            Strings.hebrew = l == Prefs.LANG_HE;
        }
    }

    /**
     * Whether to treat this as a desk: a big screen with a pointer and a
     * keyboard, which is what DeX gives a phone. Samsung says so in a field of
     * its own; Android says so for a desk dock; and a wide screen with a real
     * keyboard behaves like one whatever it calls itself.
     */
    private boolean onADesk() {
        int choice = prefs.deskMode();
        if (choice == 1) return true;
        if (choice == 2) return false;
        Configuration c = getResources().getConfiguration();
        if ((c.uiMode & Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_DESK) return true;
        try {
            java.lang.reflect.Field f = Configuration.class.getField("semDesktopModeEnabled");
            if (f.getInt(c) == 1) return true;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Not a Samsung, or the field is gone: go by the shape of the screen.
        }
        boolean big = c.smallestScreenWidthDp >= 600 && c.screenWidthDp >= 900;
        boolean keys = c.keyboard == Configuration.KEYBOARD_QWERTY
                && c.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO;
        return big && keys;
    }

    private void applyDesk() {
        boolean desk = onADesk();
        if (desk == panel.desk) return;
        panel.desk = desk;
        panel.relayout();
        if (desk && !prefs.seenDeskHint()) {
            prefs.setSeenDeskHint(true);
            toast("desk_hello");
        }
    }

    private void applyTheme() {
        int t = prefs.theme();
        boolean dark;
        if (t == Prefs.THEME_AUTO) {
            dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        } else {
            dark = t == Prefs.THEME_DARK;
        }
        panel.theme = dark ? Theme.dark() : Theme.light();
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(panel.theme.panel));
        getWindow().setStatusBarColor(panel.theme.panel);
        getWindow().setNavigationBarColor(panel.theme.panel);
        if (view != null) applySystemBars();
        panel.relayout();
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] granted) {
        if (req == REQ_MIC) {
            micGranted = granted.length > 0 && granted[0] == PackageManager.PERMISSION_GRANTED;
            if (!micGranted) toastText(Strings.get("mic_denied"));
            io.restart(micGranted);
            if (micGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
            }
        }
    }

    // --------------------------------------------------------------- session

    private void openLastSession() {
        String id = prefs.lastSession();
        Session s = null;
        if (id != null) s = tryOpen(id);
        if (s == null) {
            List<SessionStore.Info> list = store.list();
            if (!list.isEmpty()) s = tryOpen(list.get(0).id());
        }
        if (s == null) {
            try {
                s = store.create(Strings.get("session_default", 1));
            } catch (IOException e) {
                finish();
                return;
            }
        }
        session = s;
        prefs.setLastSession(s.dir.getName());
        engine.attach(s);
    }

    private Session tryOpen(String id) {
        try { return store.open(id); } catch (IOException e) { return null; }
    }

    /** Closes the current session and opens another. */
    private void switchTo(String id) {
        if (!engine.beginExclusive()) { toast("err_busy"); return; }
        try {
            saveNow();
            Session s = tryOpen(id);
            if (s == null) { toastText(Strings.get("failed", id)); return; }
            Session old = session;
            session = s;
            prefs.setLastSession(id);
            engine.attach(s);
            if (old != null) old.close();
            panel.invalidate();
        } finally {
            engine.endExclusive();
        }
    }

    private void saveSoon() { work.execute(this::saveNow); }

    private synchronized void saveNow() {
        Session s = session;
        if (s == null) return;
        try {
            if (engine.state() == Engine.STOPPED) s.state.position = (long) Math.max(0, engine.position());
            s.save();
        } catch (IOException ignored) {
            // A failed save of the settings must not interrupt playing.
        }
    }

    /** Runs every so often while the app is in front: keeps the service and the saved state in step. */
    private void tick() {
        syncService();
        if (session != null && session.isDirty() && !engine.isRolling()) saveSoon();
        main.postDelayed(this::tick, 1000);
    }

    private void syncService() {
        AudioService s = service;
        if (s == null) return;
        if (engine.isRolling()) startService(new Intent(this, AudioService.class));
        s.updateState(engine);
    }

    // ------------------------------------------------------------ Panel.Host

    @Override public void toggleArm(int t) {
        TrackState ts = session.state.tracks[t];
        if (!ts.arm && !micGranted) {
            requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        if (!engine.setArm(t, !ts.arm)) return;
        haptic();
        if (ts.arm && !engine.monitorAllowed() && !prefs.seenPhonesHint() && session.songFrames() > 0) {
            prefs.setSeenPhonesHint(true);
            toast("speaker_hint");
        }
        session.markDirty();
        panel.invalidate();
    }

    @Override public void undo() { undoRedo(true); }
    @Override public void redo() { undoRedo(false); }

    private void undoRedo(boolean isUndo) {
        int kind = isUndo ? engine.undoStack().undoKind() : engine.undoStack().redoKind();
        runJob(Strings.get("working"), pg -> {
            boolean ok = isUndo ? engine.undo() : engine.redo();
            if (ok) main.post(() -> toastText(Strings.get(isUndo ? "undone" : "redone", Strings.get("kind_" + kind))));
        });
    }

    @Override public void openMenu() {
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        add(items, acts, Strings.get("menu_sessions"), this::openSessions);
        add(items, acts, Strings.get("menu_new"), this::newSession);
        add(items, acts, Strings.get("menu_import"), () -> pickAudio(-1));
        add(items, acts, Strings.get("menu_export"), this::openExport);
        add(items, acts, Strings.get("menu_edit"), () -> openEdit(-1));
        add(items, acts, Strings.get("menu_merge"), this::openMerge);
        add(items, acts, Strings.get("menu_align"), this::openAlign);
        add(items, acts, Strings.get("menu_settings"), this::openSettings);
        add(items, acts, Strings.get("menu_help"), this::openHelp);
        add(items, acts, Strings.get("menu_about"), this::openAbout);
        Dialogs.menu(this, Strings.get("menu_title"), items, i -> acts.get(i).run());
    }

    private static void add(List<String> items, List<Runnable> acts, String label, Runnable r) {
        items.add(label);
        acts.add(r);
    }

    @Override public void openTrackMenu(int t) {
        TrackState ts = session.state.tracks[t];
        boolean has = session.tracks[t].frames() > 0;
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        add(items, acts, Strings.get("track_rename"), () -> Dialogs.text(this, Strings.get("track_name"), ts.name, false, s -> {
            ts.name = s;
            session.markDirty();
            panel.invalidate();
        }));
        if (io.inputChannels() > 1) {
            add(items, acts, Strings.get("track_input"), () -> pickInputChannel(t));
        }
        // Editing comes before everything that throws audio away.
        if (has) add(items, acts, Strings.get("track_erase"), () -> openEdit(t));
        add(items, acts, Strings.get("track_import"), () -> pickAudio(t));
        if (has) {
            add(items, acts, Strings.get("track_reverse"), () -> runJob(Strings.get("working"), pg -> Ops.reverseTrack(engine, t)));
            add(items, acts, Strings.get("track_clear"), () -> confirmTrack(t, "track_clear", () -> runJob(null, pg -> Ops.clearTrack(engine, t))));
            add(items, acts, Strings.get("track_merge"), () -> openMergeInto(t));
            add(items, acts, Strings.get("track_share"), () -> exportStem(t));
        }
        add(items, acts, Strings.get("track_reset"), () -> {
            ts.resetStrip();
            session.markDirty();
            panel.invalidate();
        });
        Dialogs.menu(this, Strings.get("track_title", t + 1), items, i -> acts.get(i).run());
    }

    // --------------------------------------------------------------- regions

    /** The clipboard: one copied region, kept as a file until another is copied. */
    private File clipFile() { return new File(getCacheDir(), "clip.wav"); }

    private boolean hasClip() { return clipFile().length() > 64; }

    /** Everything that can be done to the region a finger landed on. */
    @Override public void openRegion(final int track, final long frame) {
        final long len = session.tracks[track].frames();
        if (len == 0) { toast("region_empty"); openTrackMenu(track); return; }
        final long[] r = Ops.regionAt(session, track, frame);
        if (r == null) { openTrackMenu(track); return; }
        final long from = r[0], to = r[1];
        long[] splits = session.state.tracks[track].splits;
        int index = Regions.indexAt(splits, len, from);
        int total = Regions.count(splits, len);
        panel.select(track, from, to);

        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        add(items, acts, Strings.get("region_mark"), () -> {
            session.state.markA = from;
            session.state.markB = to;
            session.markDirty();
            haptic();
            panel.invalidate();
        });
        add(items, acts, Strings.get("region_play"), () -> {
            engine.locate(from);
            engine.play();
        });
        add(items, acts, Strings.get("region_split"), () -> runJob(null, pg -> {
            if (!Ops.splitAt(engine, track, frame)) main.post(() -> toast("region_cannot_split"));
        }));
        add(items, acts, Strings.get("region_join"), () -> runJob(null, pg -> {
            if (!Ops.joinAt(engine, track, from)) main.post(() -> toast("region_no_join"));
        }));
        add(items, acts, Strings.get("region_delete"), () ->
                runJob(null, pg -> Ops.deleteRegion(engine, track, from, to, pg)));
        add(items, acts, Strings.get("region_cut"), () ->
                runJob(Strings.get("working"), pg -> Ops.cutRange(engine, new int[] {track}, from, to, pg)));
        add(items, acts, Strings.get("region_fade_in"), () -> askFade(track, from, to, true));
        add(items, acts, Strings.get("region_fade_out"), () -> askFade(track, from, to, false));
        long[] fd = session.state.tracks[track].fades;
        if (Fades.inLen(fd, from, to) > 0 || Fades.outLen(fd, from, to) > 0) {
            add(items, acts, Strings.get("region_fade_shape"), () -> askFadeShape(track, from, to));
            add(items, acts, Strings.get("region_fade_clear"), () -> regionFade(track, from, to, 0, 0, 0, 0));
        }
        add(items, acts, Strings.get("region_gain"), () -> askGain(track, from, to));
        add(items, acts, Strings.get("region_normalize"), () -> fx(track, from, to, RegionFx.normalize()));
        add(items, acts, Strings.get("region_reverse"), () ->
                runJob(Strings.get("working"), pg -> Ops.reverseRegion(engine, track, from, to, pg)));
        add(items, acts, Strings.get("region_wear"), () ->
                fx(track, from, to, RegionFx.wear(Math.max(0.5f, session.state.tape))));
        add(items, acts, Strings.get("region_echo"), () -> fx(track, from, to, RegionFx.echo(session.state)));
        add(items, acts, Strings.get("region_copy"), () -> runJob(null, pg -> {
            long n = Ops.copyRegion(session, track, from, to, clipFile());
            main.post(() -> toastText(Strings.get("region_copied", Timeline.clock(n / (double) Const.SR, true))));
        }));
        add(items, acts, Strings.get("region_duplicate"), () ->
                runJob(Strings.get("working"), pg -> Ops.duplicateRange(engine, new int[] {track}, from, to, pg)));
        if (hasClip()) {
            add(items, acts, Strings.get("region_paste_over"), () ->
                    runJob(Strings.get("working"), pg -> Ops.pasteAt(engine, track, from, clipFile(), false, pg)));
            add(items, acts, Strings.get("region_paste_insert"), () ->
                    runJob(Strings.get("working"), pg -> Ops.pasteAt(engine, track, from, clipFile(), true, pg)));
        }
        add(items, acts, Strings.get("region_track_menu"), () -> openTrackMenu(track));
        add(items, acts, Strings.get("region_all_tracks"), () -> openEdit(-1));

        String nm = session.state.tracks[track].name;
        String title = Strings.get("region_title", track + 1, index, total)
                + (nm == null || nm.isEmpty() ? "" : " \u00B7 " + nm);
        String note = Strings.get("region_span",
                Timeline.clock(from / (double) Const.SR, true),
                Timeline.clock(to / (double) Const.SR, true),
                Timeline.clock((to - from) / (double) Const.SR, true));
        Dialogs.menu(this, title, note, items, i -> acts.get(i).run());
    }

    @Override public void regionFade(int track, long from, long to, long inLen, long outLen, int inShape, int outShape) {
        // Nothing is written to the tape, so this can happen while the tape rolls.
        Ops.setFade(engine, track, from, to, inLen, outLen, inShape, outShape);
        saveSoon();
        panel.invalidate();
    }

    @Override public void regionTrim(int track, long from, long to, long newFrom, long newTo) {
        runJob(null, pg -> {
            Ops.trimRegion(engine, track, from, to, newFrom, newTo, pg);
            main.post(() -> panel.select(track, newFrom, newTo));
        });
    }

    @Override public void regionMove(int track, long from, long to, long newStart) {
        runJob(null, pg -> {
            Ops.moveRegion(engine, track, from, to, newStart, pg);
            main.post(() -> panel.select(track, newStart, newStart + (to - from)));
        });
    }

    @Override public void regionRepeat(int track, long from, long to, int copies) {
        runJob(copies > 2 ? Strings.get("working") : null, pg ->
                Ops.repeatRegion(engine, track, from, to, copies, pg));
    }

    @Override public void regionDelete(int track, long from, long to) {
        // With ripple on, what follows moves up to fill the gap.
        if (session.state.ripple) {
            runJob(Strings.get("working"), pg -> Ops.cutRange(engine, new int[] {track}, from, to, pg));
        } else {
            runJob(null, pg -> Ops.deleteRegion(engine, track, from, to, pg));
        }
    }

    @Override public void regionCopy(int track, long from, long to, boolean andDelete) {
        runJob(null, pg -> {
            long n = Ops.copyRegion(session, track, from, to, clipFile());
            main.post(() -> toastText(Strings.get("region_copied", Timeline.clock(n / (double) Const.SR, true))));
            if (andDelete) {
                if (session.state.ripple) Ops.cutRange(engine, new int[] {track}, from, to, pg);
                else Ops.deleteRegion(engine, track, from, to, pg);
            }
        });
    }

    @Override public void regionPaste(int track, long at) {
        if (!hasClip()) { toast("region_nothing_copied"); return; }
        final boolean insert = session.state.ripple;
        runJob(null, pg -> Ops.pasteAt(engine, track, at, clipFile(), insert, pg));
    }

    @Override public void regionDuplicate(int track, long from, long to) {
        runJob(Strings.get("working"), pg -> Ops.duplicateRange(engine, new int[] {track}, from, to, pg));
    }

    @Override public void regionSplit(int track, long frame) {
        runJob(null, pg -> {
            if (!Ops.splitAt(engine, track, frame)) main.post(() -> toast("region_cannot_split"));
        });
    }

    /** Everything the app can do, with its shortcut beside it. */
    @Override public void openActionList() {
        List<Command> all = panel.commands();
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        for (Command c : all) {
            String key = c.shortcut();
            String mark = c.lit != null && c.lit.get() ? "\u2713  " : "";
            items.add(mark + Strings.get(c.id) + (key.isEmpty() ? "" : "\u2003\u00B7\u2003" + key));
            acts.add(c.run);
        }
        Dialogs.menu(this, Strings.get("actions_title"), Strings.get("actions_note"), items, i -> acts.get(i).run());
    }

    /** Runs an effect over one region and keeps the shown region in step. */
    private void fx(int track, long from, long to, RegionFx effect) {
        runJob(Strings.get("working"), pg -> Ops.applyFx(engine, track, from, to, effect, pg));
    }

    private static final double[] FADE_SECONDS = {0.05, 0.1, 0.25, 0.5, 1, 2, 4};

    private void askFade(int track, long from, long to, boolean in) {
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        long region = to - from;
        long[] fd = session.state.tracks[track].fades;
        final long other = in ? Fades.outLen(fd, from, to) : Fades.inLen(fd, from, to);
        final int shapeIn = Fades.inShape(fd, from, to), shapeOut = Fades.outShape(fd, from, to);
        for (double sec : FADE_SECONDS) {
            final long n = (long) (sec * Const.SR);
            if (n > region) break;
            add(items, acts, secs(sec), () ->
                    regionFade(track, from, to, in ? n : other, in ? other : n, shapeIn, shapeOut));
        }
        final long half = region / 2;
        add(items, acts, Strings.get("fade_whole"), () ->
                regionFade(track, from, to, in ? half : other, in ? other : half, shapeIn, shapeOut));
        Dialogs.menu(this, Strings.get(in ? "region_fade_in" : "region_fade_out").replace("\u2026", ""),
                Strings.get("fade_len_title"), items, i -> acts.get(i).run());
    }

    private static final int[] SHAPES = {80, 40, 0, -40, -80};
    private static final String[] SHAPE_NAMES = {"shape_early", "shape_soft", "shape_even", "shape_late", "shape_very_late"};

    /** How the fade rises, for when a finger is not precise enough. */
    private void askFadeShape(int track, long from, long to) {
        long[] fd = session.state.tracks[track].fades;
        final long inLen = Fades.inLen(fd, from, to), outLen = Fades.outLen(fd, from, to);
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        for (int i = 0; i < SHAPES.length; i++) {
            final int shape = SHAPES[i];
            add(items, acts, Strings.get(SHAPE_NAMES[i]), () ->
                    regionFade(track, from, to, inLen, outLen, shape, shape));
        }
        Dialogs.menu(this, Strings.get("shape_title"), Strings.get("shape_hint"), items, i -> acts.get(i).run());
    }

    private static String secs(double sec) {
        return sec < 1 ? String.format(Locale.US, "%.0f ms", sec * 1000) : String.format(Locale.US, "%.0f s", sec);
    }

    private static final double[] GAIN_STEPS = {12, 6, 3, 1, -1, -3, -6, -12, -24};

    private void askGain(int track, long from, long to) {
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        for (double db : GAIN_STEPS) {
            final double v = db;
            add(items, acts, String.format(Locale.US, "%+.0f dB", db), () -> fx(track, from, to, RegionFx.gain(v)));
        }
        Dialogs.menu(this, Strings.get("gain_title"), null, items, i -> acts.get(i).run());
    }

    /** The editing menu for the stretch between the marks. {@code track} -1 means every track. */
    @Override public void openEdit(int track) {
        if (!session.state.marksValid()) { toast("need_marks"); return; }
        final long a = session.state.markA, b = session.state.markB;
        final int[] tracks = track >= 0 ? new int[] {track} : allTracks();
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        String span = Timeline.clock(a / (double) Const.SR, true) + " \u2013 " + Timeline.clock(b / (double) Const.SR, true);
        add(items, acts, Strings.get("edit_cut"), () -> runJob(Strings.get("working"), pg -> Ops.cutRange(engine, tracks, a, b, pg)));
        add(items, acts, Strings.get("edit_erase"), () -> runJob(Strings.get("working"), pg -> {
            for (int t : tracks) Ops.eraseRange(engine, t, a, b);
        }));
        add(items, acts, Strings.get("edit_duplicate"), () -> runJob(Strings.get("working"), pg -> Ops.duplicateRange(engine, tracks, a, b, pg)));
        add(items, acts, Strings.get("edit_insert"), () -> runJob(Strings.get("working"), pg -> Ops.insertSilence(engine, tracks, a, b - a, pg)));
        add(items, acts, Strings.get("edit_trim"), () -> runJob(Strings.get("working"), pg -> Ops.trimTo(engine, tracks, a, b, pg)));
        if (track < 0) {
            for (int t = 0; t < Const.TRACKS; t++) {
                if (session.tracks[t].frames() == 0) continue;
                final int k = t;
                String nm = session.state.tracks[t].name;
                add(items, acts, Strings.get("edit_only_track", t + 1)
                        + (nm == null || nm.isEmpty() ? "" : " \u00B7 " + nm) + "\u2026", () -> openEdit(k));
            }
        }
        String title = (track < 0 ? Strings.get("edit_title") : Strings.get("edit_title_track", track + 1)) + "   " + span;
        String note = track < 0 ? Strings.get("edit_all_note") : Strings.get("edit_one_note");
        Dialogs.menu(this, title, note, items, i -> acts.get(i).run());
    }

    private int[] allTracks() {
        int[] all = new int[Const.TRACKS];
        for (int i = 0; i < Const.TRACKS; i++) all[i] = i;
        return all;
    }

    private void confirmTrack(int t, String what, Runnable run) {
        Dialogs.confirm(this, Strings.get("track_title", t + 1), Strings.get(what) + "?", Strings.get("ok"), run);
    }

    private void pickInputChannel(int t) {
        int n = Math.max(1, io.inputChannels());
        List<String> items = new ArrayList<>();
        for (int i = 0; i < n; i++) items.add(Strings.get("track_input_n", i + 1));
        Dialogs.menu(this, Strings.get("track_input"), items, i -> {
            session.state.tracks[t].input = i;
            session.markDirty();
            panel.invalidate();
        });
    }

    @Override public void openSessions() {
        List<SessionStore.Info> list = store.list();
        List<String> items = new ArrayList<>();
        for (SessionStore.Info i : list) {
            String when = i.seconds <= 0 ? Strings.get("session_empty") : Timeline.clock(i.seconds, false);
            boolean open = session != null && i.dir.equals(session.dir);
            items.add(i.name + "   · " + when + (open ? "  · " + Strings.get("session_current") : ""));
        }
        items.add(Strings.get("menu_new"));
        items.add(Strings.get("session_import_zip"));
        Dialogs.menu(this, Strings.get("sessions_title"), items, i -> {
            if (i == list.size()) { newSession(); return; }
            if (i == list.size() + 1) { openSessionZip(); return; }
            SessionStore.Info info = list.get(i);
            if (session != null && info.dir.equals(session.dir)) sessionActions(info, true);
            else sessionActions(info, false);
        });
    }

    private void sessionActions(SessionStore.Info info, boolean isOpen) {
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        if (!isOpen) add(items, acts, Strings.get("ok"), () -> switchTo(info.id()));
        add(items, acts, Strings.get("session_rename"), () -> Dialogs.text(this, Strings.get("session_name"), info.name, false, s -> {
            if (s.isEmpty()) return;
            if (isOpen) { session.state.name = s; session.markDirty(); saveSoon(); }
            else {
                try { store.rename(info, s); } catch (IOException e) { toastText(Strings.get("failed", e.getMessage())); }
            }
            panel.invalidate();
        }));
        add(items, acts, Strings.get("session_duplicate"), () -> {
            if (isOpen) saveNow();
            work.execute(() -> {
                try {
                    String id = store.duplicate(info, Strings.get("session_copy", info.name));
                    main.post(() -> switchTo(id));
                } catch (IOException e) {
                    main.post(() -> toastText(Strings.get("failed", e.getMessage())));
                }
            });
        });
        add(items, acts, Strings.get("export_session"), () -> exportSessionZip(info, isOpen));
        add(items, acts, Strings.get("delete"), () -> Dialogs.confirm(this, Strings.get("delete"),
                Strings.get("session_delete_q", info.name), Strings.get("delete"), () -> {
            if (isOpen) {
                List<SessionStore.Info> others = store.list();
                String next = null;
                for (SessionStore.Info o : others) if (!o.dir.equals(info.dir)) { next = o.id(); break; }
                if (next == null) {
                    try { next = store.create(Strings.get("session_default", others.size() + 1)).dir.getName(); }
                    catch (IOException e) { toastText(Strings.get("failed", e.getMessage())); return; }
                }
                switchTo(next);
            }
            store.delete(info);
            panel.invalidate();
        }));
        Dialogs.menu(this, info.name, items, i -> acts.get(i).run());
    }

    private void newSession() {
        Dialogs.text(this, Strings.get("session_name"), Strings.get("session_default", store.list().size() + 1), false, name -> {
            try {
                Session s = store.create(name.isEmpty() ? Strings.get("session_default", store.list().size() + 1) : name);
                String id = s.dir.getName();
                s.close();
                switchTo(id);
            } catch (IOException e) {
                toastText(Strings.get("failed", e.getMessage()));
            }
        });
    }

    @Override public void openHelp() { Dialogs.help(this, Guide.text()); }

    private void openAbout() {
        String version = "1.0";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException ignored) { }
        Dialogs.message(this, getString(com.alonmeller.slil.R.string.app_name), Strings.get("about_text", version));
    }

    @Override public void openInputMenu() {
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        int[] kinds = {Prefs.IN_AUTO, Prefs.IN_BUILTIN, Prefs.IN_WIRED, Prefs.IN_USB, Prefs.IN_BT};
        String[] keys = {"input_auto", "input_builtin", "input_wired", "input_usb", "input_bt"};
        for (int i = 0; i < kinds.length; i++) {
            final int k = kinds[i];
            String mark = prefs.inputChoice() == k ? "✓  " : "    ";
            add(items, acts, mark + Strings.get(keys[i]), () -> {
                prefs.setInputChoice(k);
                io.restart(micGranted);
            });
        }
        add(items, acts, (prefs.rawMic() ? "✓  " : "    ") + Strings.get("input_raw"), () -> {
            prefs.setRawMic(!prefs.rawMic());
            io.restart(micGranted);
            if (prefs.rawMic()) toast("input_raw_note");
        });
        Dialogs.menu(this, Strings.get("input_title"), items, i -> acts.get(i).run());
    }

    @Override public void editTempo() {
        Dialogs.text(this, Strings.get("tempo_title"), Panel.fmtBpm(session.state.bpm), true, s -> {
            try {
                double v = Double.parseDouble(s.replace(',', '.'));
                if (v >= 30 && v <= 300) {
                    session.state.bpm = v;
                    session.markDirty();
                    panel.invalidate();
                }
            } catch (NumberFormatException ignored) { }
        });
    }

    private void openSettings() {
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        String[] themes = {"set_theme_auto", "set_theme_light", "set_theme_dark"};
        for (int i = 0; i < themes.length; i++) {
            final int k = i;
            add(items, acts, (prefs.theme() == i ? "✓  " : "    ") + Strings.get("set_theme") + ": " + Strings.get(themes[i]), () -> {
                prefs.setTheme(k);
                applyTheme();
            });
        }
        String[] langs = {Strings.get("set_lang_auto"), "English", "עברית"};
        for (int i = 0; i < langs.length; i++) {
            final int k = i;
            add(items, acts, (prefs.language() == i ? "✓  " : "    ") + Strings.get("set_language") + ": " + langs[i], () -> {
                prefs.setLanguage(k);
                applyLanguage();
                panel.relayout();
            });
        }
        add(items, acts, (prefs.keepAwake() ? "✓  " : "    ") + Strings.get("set_awake"), () -> {
            prefs.setKeepAwake(!prefs.keepAwake());
            applyKeepAwake();
        });
        add(items, acts, (prefs.haptics() ? "✓  " : "    ") + Strings.get("set_haptics"), () -> prefs.setHaptics(!prefs.haptics()));
        String[] desks = {"set_desk_auto", "set_desk_on", "set_desk_off"};
        for (int i = 0; i < desks.length; i++) {
            final int k = i;
            add(items, acts, (prefs.deskMode() == i ? "✓  " : "    ") + Strings.get("set_desk") + ": " + Strings.get(desks[i]), () -> {
                prefs.setDeskMode(k);
                panel.desk = onADesk();
                panel.relayout();
            });
        }
        Dialogs.menu(this, Strings.get("settings_title"), items, i -> acts.get(i).run());
    }

    @Override public void toast(String key) { toastText(Strings.get(key)); }

    private void toastText(String s) {
        main.post(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show());
    }

    @Override public void haptic() {
        if (!prefs.haptics()) return;
        Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        if (v == null || !v.hasVibrator()) return;
        try { v.vibrate(VibrationEffect.createOneShot(12, 60)); } catch (RuntimeException ignored) { }
    }

    // ------------------------------------------------------- engine listener

    @Override public void onStopped() {
        main.post(() -> {
            syncService();
            saveSoon();
            panel.invalidate();
        });
    }

    @Override public void onTake(boolean recorded) {
        main.post(() -> {
            saveSoon();
            panel.invalidate();
        });
    }

    @Override public void onError(String code) {
        main.post(() -> {
            toastText(Strings.get("err_" + code));
            panel.invalidate();
        });
    }

    @Override public void onCalibrated(boolean ok, int frames, float confidence) {
        main.post(() -> {
            if (progress != null) { progress.dismiss(); progress = null; }
            if (ok) {
                prefs.setLatencyOffset(prefs.latencyOffset() + frames);
                toastText(Strings.get("align_ok", ms(prefs.latencyOffset())));
            } else {
                toastText(Strings.get("align_fail"));
            }
        });
    }

    private static String ms(int frames) {
        return String.format(Locale.US, "%.0f", frames * 1000.0 / Const.SR);
    }

    // ---------------------------------------------------------- audio events

    @Override public void onStarted(int inputChannels, String routeName, boolean monitorSafe) {
        main.post(() -> {
            panel.inputName = micGranted ? routeName : Strings.get("input_builtin");
            panel.invalidate();
        });
    }

    @Override public void onLost() {
        main.post(() -> {
            // The route changed under us (headphones pulled out, interface unplugged): start again.
            if (!isFinishing()) io.restart(micGranted);
        });
    }

    // ----------------------------------------------------------- background

    private interface Job { void run(Ops.Progress pg) throws IOException; }

    /** Runs a job off the main thread, with a progress box when it is given a title. */
    private void runJob(String title, Job job) {
        if (engine.isRolling()) { toast("err_busy"); return; }
        final Dialogs.Progress pg = title == null ? null : new Dialogs.Progress(this, title, null);
        panel.busy = true;
        panel.invalidate();
        work.execute(() -> {
            String error = null;
            try {
                job.run(new Ops.Progress() {
                    @Override public void update(float f) { if (pg != null) main.post(() -> pg.set(f)); }
                    @Override public boolean cancelled() { return pg != null && pg.cancelled; }
                });
            } catch (Ops.Cancelled c) {
                error = "";
            } catch (Ops.Busy b) {
                error = Strings.get("err_busy");
            } catch (IOException | RuntimeException e) {
                error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            final String err = error;
            main.post(() -> {
                panel.busy = false;
                if (pg != null) pg.dismiss();
                if (err != null && !err.isEmpty()) toastText(Strings.get("failed", err));
                panel.refreshSelection();
                panel.invalidate();
                saveSoon();
            });
        });
    }

    // --------------------------------------------------------------- merge

    private void openMerge() { openMergeInto(-1); }

    private void openMergeInto(int dest) {
        String[] boxes = new String[Const.TRACKS + 1];
        boolean[] checked = new boolean[Const.TRACKS + 1];
        String[] radios = new String[Const.TRACKS];
        for (int t = 0; t < Const.TRACKS; t++) {
            String nm = session.state.tracks[t].name;
            String label = Strings.get("track_title", t + 1) + (nm == null || nm.isEmpty() ? "" : " · " + nm);
            boolean has = session.tracks[t].frames() > 0;
            boxes[t] = label + (has ? "" : "  (" + Strings.get("track_empty") + ")");
            checked[t] = has && t != dest;
            radios[t] = label;
        }
        boxes[Const.TRACKS] = Strings.get("merge_echo");
        checked[Const.TRACKS] = true;
        int picked = dest >= 0 ? dest : firstEmptyOrLast();
        Dialogs.choices(this, Strings.get("merge_title"), Strings.get("merge_note"), boxes, checked,
                Strings.get("merge_dest"), radios, picked, (cb, radio) -> {
            boolean[] sources = new boolean[Const.TRACKS];
            int count = 0;
            for (int t = 0; t < Const.TRACKS; t++) {
                sources[t] = cb[t] && session.tracks[t].frames() > 0;
                if (sources[t]) count++;
            }
            if (count == 0 || radio < 0) { toast("merge_need"); return; }
            final boolean echo = cb[Const.TRACKS];
            final int to = radio;
            runJob(Strings.get("working"), pg -> Ops.merge(engine, sources, to, echo, pg));
        });
    }

    private int firstEmptyOrLast() {
        for (int t = 0; t < Const.TRACKS; t++) if (session.tracks[t].frames() == 0) return t;
        return Const.TRACKS - 1;
    }

    // -------------------------------------------------------------- import

    private void pickAudio(int track) {
        importTrack = track;
        sessionZipImport = false;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"audio/*", "video/*", "application/ogg"});
        startActivityForResult(i, REQ_IMPORT);
    }

    private void openSessionZip() {
        sessionZipImport = true;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        startActivityForResult(i, REQ_OPEN_ZIP);
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (req == REQ_IMPORT) askImportTarget(uri);
        else if (req == REQ_OPEN_ZIP) importZip(uri);
        else if (req == REQ_SAVE) saveTo(uri);
    }

    private void askImportTarget(Uri uri) {
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        long head = (long) Math.max(0, engine.position());
        if (importTrack >= 0) {
            final int t = importTrack;
            add(items, acts, Strings.get("import_at_start"), () -> startImport(uri, t, -1, 0));
            if (head > Const.SR / 10) add(items, acts, Strings.get("import_at_head"), () -> startImport(uri, t, -1, head));
        } else {
            for (int t = 0; t < Const.TRACKS; t++) {
                final int k = t;
                add(items, acts, Strings.get("track_title", t + 1), () -> startImport(uri, k, -1, 0));
            }
            for (int t = 0; t + 1 < Const.TRACKS; t += 2) {
                final int k = t;
                add(items, acts, Strings.get("import_stereo", t + 1, t + 2), () -> startImport(uri, k, k + 1, 0));
            }
        }
        Dialogs.menu(this, Strings.get("import_to"), items, i -> acts.get(i).run());
    }

    private void startImport(Uri uri, int t1, int t2, long at) {
        importTrack = t1;
        runJob(Strings.get("import_reading"), pg -> {
            File a = engine.undoStack().newFile(".imp");
            File b = t2 >= 0 ? engine.undoStack().newFile(".imp") : null;
            File[] dst = b == null ? new File[] {a} : new File[] {a, b};
            long frames = 0;
            try {
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IOException("cannot open");
                    frames = Ops.wavToTape(in, dst, pg);
                } catch (IOException notWav) {
                    if (notWav instanceof Ops.Cancelled) throw notWav;
                    // Not a WAV: let the phone's own decoders have a go.
                    frames = decodeWithPhone(uri, dst, pg);
                }
                if (frames <= 0) throw new IOException(Strings.get("import_bad"));
            } catch (Ops.Cancelled c) {
                for (File f : dst) f.delete();
                throw c;
            } catch (IOException | RuntimeException bad) {
                for (File f : dst) f.delete();
                throw new IOException(Strings.get("import_bad"));
            }
            int[] tracks = b == null ? new int[] {t1} : new int[] {t1, t2};
            Ops.importToTracks(engine, tracks, dst, at);
        });
    }

    /** Decodes anything the phone can read (MP3, M4A, OGG, the audio of a video...). */
    private long decodeWithPhone(Uri uri, File[] dst, Ops.Progress pg) throws IOException {
        try (android.os.ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r")) {
            if (pfd == null) throw new IOException("cannot open");
            android.media.MediaExtractor ex = new android.media.MediaExtractor();
            try {
                ex.setDataSource(pfd.getFileDescriptor());
                return Media.decodeToTape(ex, dst, pg);
            } finally {
                ex.release();
            }
        }
    }

    private void importZip(Uri uri) {
        runJob(Strings.get("import_reading"), pg -> {
            String name = displayName(uri);
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("cannot open");
                String id = Ops.importSessionZip(store, in, name);
                main.post(() -> switchTo(id));
            }
        });
    }

    private String displayName(Uri uri) {
        String name = Strings.get("session_default", store.list().size() + 1);
        try (android.database.Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (i >= 0) {
                    String n = c.getString(i);
                    if (n != null && !n.isEmpty()) {
                        int dot = n.lastIndexOf('.');
                        name = dot > 0 ? n.substring(0, dot) : n;
                    }
                }
            }
        } catch (RuntimeException ignored) { }
        return name;
    }

    // -------------------------------------------------------------- export

    private void openExport() {
        if (session.isEmpty()) { toast("nothing_to_export"); return; }
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        add(items, acts, Strings.get("export_mix_wav"), () -> exportMix(WavWriter.PCM24, false));
        add(items, acts, Strings.get("export_mix_wav16"), () -> exportMix(WavWriter.PCM16, false));
        add(items, acts, Strings.get("export_mix_m4a"), () -> exportMix(0, true));
        add(items, acts, Strings.get("export_stems"), this::exportAllStems);
        add(items, acts, Strings.get("export_session"), () -> exportSessionZip(null, true));
        Dialogs.menu(this, Strings.get("export_title"), items, i -> acts.get(i).run());
    }

    private String fileBase() {
        String n = session.state.name;
        if (n == null || n.trim().isEmpty()) n = "Slil";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n.length() && b.length() < 40; i++) {
            char c = n.charAt(i);
            b.append("\\/:*?\"<>|".indexOf(c) >= 0 ? ' ' : c);
        }
        return b.toString().trim();
    }

    private void exportMix(int format, boolean m4a) {
        final String name = fileBase() + (m4a ? ".m4a" : ".wav");
        runJob(Strings.get("export_rendering"), pg -> {
            File out = new File(ShareProvider.shareDir(this), name);
            if (m4a) Media.renderMixToM4a(session, out, pg);
            else if (Ops.exportMixWav(session, out, format, pg) <= 0) throw new IOException(Strings.get("nothing_to_export"));
            main.post(() -> offerFile(out));
        });
    }

    private void exportStem(int t) {
        if (session.tracks[t].frames() == 0) { toast("track_empty"); return; }
        String nm = session.state.tracks[t].name;
        final String name = fileBase() + " - " + (nm == null || nm.isEmpty() ? (t + 1) + "" : nm) + ".wav";
        runJob(Strings.get("export_rendering"), pg -> {
            File out = new File(ShareProvider.shareDir(this), name);
            Ops.exportTrackWav(session, t, out, WavWriter.PCM24, pg);
            main.post(() -> offerFile(out));
        });
    }

    private void exportAllStems() {
        runJob(Strings.get("export_rendering"), pg -> {
            List<Uri> uris = new ArrayList<>();
            int done = 0;
            for (int t = 0; t < Const.TRACKS; t++) {
                if (session.tracks[t].frames() == 0) continue;
                String nm = session.state.tracks[t].name;
                File out = new File(ShareProvider.shareDir(this), fileBase() + " - " + (t + 1)
                        + (nm == null || nm.isEmpty() ? "" : " " + nm) + ".wav");
                final int step = done;
                Ops.exportTrackWav(session, t, out, WavWriter.PCM24, new Ops.Progress() {
                    @Override public void update(float f) { pg.update((step + f) / Const.TRACKS); }
                    @Override public boolean cancelled() { return pg.cancelled(); }
                });
                uris.add(ShareProvider.uriFor(this, out));
                done++;
            }
            if (uris.isEmpty()) throw new IOException(Strings.get("nothing_to_export"));
            main.post(() -> shareMany(uris));
        });
    }

    private void exportSessionZip(SessionStore.Info info, boolean current) {
        final String name = (info != null ? info.name : fileBase()) + ".zip";
        runJob(Strings.get("export_rendering"), pg -> {
            File out = new File(ShareProvider.shareDir(this), name);
            Session s = current ? session : store.open(info.id());
            try (OutputStream o = new FileOutputStream(out)) {
                Ops.exportSessionZip(s, o, pg);
            } finally {
                if (!current) s.close();
            }
            main.post(() -> offerFile(out));
        });
    }

    /** Asks whether to share the finished file or save it on the phone. */
    private void offerFile(File f) {
        saveSource = f;
        saveName = f.getName();
        List<String> items = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        add(items, acts, Strings.get("share"), () -> shareOne(f));
        add(items, acts, Strings.get("save"), () -> {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(mimeOf(f.getName()))
                    .putExtra(Intent.EXTRA_TITLE, f.getName());
            startActivityForResult(i, REQ_SAVE);
        });
        Dialogs.menu(this, Strings.get("export_what"), items, i -> acts.get(i).run());
    }

    private static String mimeOf(String name) {
        String n = name.toLowerCase(Locale.US);
        if (n.endsWith(".wav")) return "audio/wav";
        if (n.endsWith(".m4a")) return "audio/mp4";
        if (n.endsWith(".zip")) return "application/zip";
        return "application/octet-stream";
    }

    private void shareOne(File f) {
        Uri u = ShareProvider.uriFor(this, f);
        Intent i = new Intent(Intent.ACTION_SEND)
                .setType(mimeOf(f.getName()))
                .putExtra(Intent.EXTRA_STREAM, u)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(i, Strings.get("share")));
    }

    private void shareMany(List<Uri> uris) {
        Intent i = new Intent(Intent.ACTION_SEND_MULTIPLE)
                .setType("audio/*")
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, new ArrayList<>(uris))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(i, Strings.get("share")));
    }

    private void saveTo(Uri uri) {
        final File src = saveSource;
        if (src == null) return;
        runJob(Strings.get("working"), pg -> {
            try (InputStream in = new FileInputStream(src); OutputStream out = getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new IOException("cannot write");
                byte[] buf = new byte[1 << 16];
                long total = Math.max(1, src.length()), done = 0;
                int r;
                while ((r = in.read(buf)) > 0) {
                    if (pg.cancelled()) throw new Ops.Cancelled();
                    out.write(buf, 0, r);
                    done += r;
                    pg.update(done / (float) total);
                }
            }
            main.post(() -> toastText(Strings.get("saved_to", saveName)));
        });
    }

    // ----------------------------------------------------------- alignment

    private void openAlign() {
        String body = Strings.get("align_text", panel.inputName, ms(prefs.latencyOffset()));
        new android.app.AlertDialog.Builder(this)
                .setTitle(Strings.get("align_title"))
                .setMessage(body)
                .setPositiveButton(Strings.get("align_start"), (d, w) -> runAlign())
                .setNeutralButton(Strings.get("align_manual"), (d, w) -> askAlignByHand())
                .setNegativeButton(Strings.get("close"), null)
                .show();
    }

    /** Typing the correction in by hand; zero puts it back to none. */
    private void askAlignByHand() {
        Dialogs.text(this, Strings.get("align_manual"), ms(prefs.latencyOffset()), true, s -> {
            try {
                double v = Double.parseDouble(s.replace(',', '.'));
                prefs.setLatencyOffset((int) Math.round(v * Const.SR / 1000.0));
                toastText(Strings.get("align_ok", ms(prefs.latencyOffset())));
            } catch (NumberFormatException ignored) {
                // Not a number: leave the correction as it was.
            }
        });
    }

    private void runAlign() {
        if (!micGranted) { toast("align_need_mic"); return; }
        if (!engine.startCalibration()) { toast("err_busy"); return; }
        progress = new Dialogs.Progress(this, Strings.get("align_title"), null);
        progress.setText(Strings.get("align_title"));
        final long started = System.currentTimeMillis();
        main.post(new Runnable() {
            @Override public void run() {
                if (progress == null) return;
                float f = (System.currentTimeMillis() - started) / 3500f;
                progress.set(f);
                if (f < 1.2f) main.postDelayed(this, 60);
            }
        });
    }
}
