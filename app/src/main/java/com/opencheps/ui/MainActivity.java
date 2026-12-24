package com.opencheps.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

import com.opencheps.R;
import com.opencheps.capture.ScreenCaptureService;
import com.opencheps.util.Prefs;
import com.opencheps.vision.ChessRules;

public class MainActivity extends AppCompatActivity {

    private Button btnOverlay, btnStart, btnStop;
    private TextView statusTv, thinkTv, multiPvTv;
    private SeekBar thinkBar;
    private EditText fenInput;
    private TextView fenStatus;
    private RadioGroup sideGroup;
    private RadioButton sideWhite, sideBlack;
    private RadioGroup engineGroup;
    private RadioButton engineStockfish, engineCarballo;
    private TextView engineNote, lastExitNote, batteryNote;
    private Button btnBattery;
    private android.widget.CheckBox deepenCheck;
    private RadioGroup paceGroup;
    private RadioButton paceBullet, paceBlitz, paceClassic;
    private TextView paceNote;
    private MediaProjectionManager mpm;

    private final ActivityResultLauncher<Intent> projectionLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
                if (r.getResultCode() == Activity.RESULT_OK && r.getData() != null) {
                    String side = sideBlack.isChecked() ? "b" : "w";
                    Prefs.setUserSide(this, side);
                    Intent svc = new Intent(this, ScreenCaptureService.class);
                    svc.putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, r.getResultCode());
                    svc.putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, r.getData());
                    svc.putExtra(ScreenCaptureService.EXTRA_USER_SIDE, side);
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
                    else startService(svc);
                    statusTv.setText(R.string.status_running);
                    btnStop.setEnabled(true);
                    btnStart.setEnabled(false);
                    moveTaskToBack(true);
                } else {
                    toast("Screen capture not granted");
                }
            });

    @Override protected void onCreate(Bundle s) {
        super.onCreate(s);
        setContentView(R.layout.activity_main);
        mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);

        btnOverlay = findViewById(R.id.btnOverlay);
        btnStart   = findViewById(R.id.btnStart);
        btnStop    = findViewById(R.id.btnStop);
        statusTv   = findViewById(R.id.status);
        thinkTv    = findViewById(R.id.thinkLabel);
        multiPvTv  = findViewById(R.id.multiPvLabel);
        thinkBar   = findViewById(R.id.thinkBar);
        fenInput   = findViewById(R.id.fenInput);
        fenStatus  = findViewById(R.id.fenStatus);
        sideGroup  = findViewById(R.id.sideGroup);
        sideWhite  = findViewById(R.id.sideWhite);
        sideBlack  = findViewById(R.id.sideBlack);
        engineGroup     = findViewById(R.id.engineGroup);
        engineStockfish = findViewById(R.id.engineStockfish);
        engineCarballo  = findViewById(R.id.engineCarballo);
        engineNote      = findViewById(R.id.engineNote);
        lastExitNote    = findViewById(R.id.lastExitNote);
        batteryNote     = findViewById(R.id.batteryNote);
        btnBattery      = findViewById(R.id.btnBattery);
        deepenCheck     = findViewById(R.id.deepenCheck);
        paceGroup   = findViewById(R.id.paceGroup);
        paceBullet  = findViewById(R.id.paceBullet);
        paceBlitz   = findViewById(R.id.paceBlitz);
        paceClassic = findViewById(R.id.paceClassic);
        paceNote    = findViewById(R.id.paceNote);
        String curPace = Prefs.pace(this);
        if ("bullet".equals(curPace)) paceBullet.setChecked(true);
        else if ("blitz".equals(curPace)) paceBlitz.setChecked(true);
        else paceClassic.setChecked(true);
        updatePaceUi();
        paceGroup.setOnCheckedChangeListener((g, id) -> {
            Prefs.setPace(this, id == R.id.paceBullet ? "bullet" : (id == R.id.paceBlitz ? "blitz" : "classic"));
            updatePaceUi();
        });
        deepenCheck.setChecked(Prefs.deepen(this));
        deepenCheck.setOnCheckedChangeListener((b, on) -> Prefs.setDeepen(this, on));
        btnBattery.setOnClickListener(v -> openBatterySettings());

        SharedPreferences sp = Prefs.get(this);
        int think = sp.getInt(Prefs.KEY_THINK_MS, 1500);
        String side = sp.getString(Prefs.KEY_USER_SIDE, "w");

        thinkBar.setMax(3000);
        thinkBar.setProgress(think);
        thinkTv.setText(thinkLabelText(think));
        multiPvTv.setText(R.string.arrows_label_one);
        if ("b".equals(side)) sideBlack.setChecked(true); else sideWhite.setChecked(true);

        thinkBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int v, boolean u) {
                int t = Math.max(300, v);
                thinkTv.setText(thinkLabelText(t));
                sp.edit().putInt(Prefs.KEY_THINK_MS, t).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar b) {}
            @Override public void onStopTrackingTouch(SeekBar b) {}
        });
        String pendingFen = Prefs.startFen(this);
        fenInput.setText(pendingFen);
        if (!pendingFen.isEmpty()) fenStatus.setText("Saved — used for the next game you start.");
        findViewById(R.id.btnFenSave).setOnClickListener(v -> {
            String text = fenInput.getText().toString().trim();
            if (text.isEmpty()) { Prefs.setStartFen(this, ""); fenStatus.setText("No position — new game."); return; }
            ChessRules.State st = ChessRules.parseFen(text);
            if (st == null) {
                fenStatus.setText("Not a valid position. Check the FEN (8 ranks, one king each).");
                return;
            }
            Prefs.setStartFen(this, text);
            fenStatus.setText("Saved · " + (st.whiteToMove ? "White" : "Black")
                    + " to move. Now press Start.");
        });
        findViewById(R.id.btnFenClear).setOnClickListener(v -> {
            fenInput.setText("");
            Prefs.setStartFen(this, "");
            fenStatus.setText("Cleared — new game.");
        });
        if (Prefs.ENGINE_CARBALLO.equals(Prefs.engine(this))) engineCarballo.setChecked(true);
        else engineStockfish.setChecked(true);
        updateEngineNote();
        engineGroup.setOnCheckedChangeListener((g, id) -> {
            Prefs.setEngine(this, id == R.id.engineCarballo ? Prefs.ENGINE_CARBALLO : Prefs.ENGINE_STOCKFISH);
            updateEngineNote();
        });
        sideGroup.setOnCheckedChangeListener((g, id) -> {
            Prefs.setUserSide(this, id == R.id.sideBlack ? "b" : "w");
        });

        findViewById(R.id.btnShareLog).setOnClickListener(v -> {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_SUBJECT, "OpenCheps debug log");
            send.putExtra(Intent.EXTRA_TEXT, com.opencheps.util.ExitReasons.describe(this) + "\n" + com.opencheps.util.DebugLog.dump());
            startActivity(Intent.createChooser(send, "Share debug log"));
        });

        btnOverlay.setOnClickListener(v -> requestOverlay());
        btnStart.setOnClickListener(v -> {
            if (!Settings.canDrawOverlays(this)) { toast("Grant overlay permission first (step 2)"); return; }
            projectionLauncher.launch(mpm.createScreenCaptureIntent());
        });
        btnStop.setOnClickListener(v -> {
            stopService(new Intent(this, ScreenCaptureService.class));
            statusTv.setText(R.string.status_idle);
            btnStop.setEnabled(false);
            btnStart.setEnabled(true);
        });

        if (Build.VERSION.SDK_INT >= 33) {
            ActivityCompat.requestPermissions(this,
                    new String[]{ android.Manifest.permission.POST_NOTIFICATIONS }, 1);
        }
    }

    /** The think-time slider and "keep thinking" only apply to Classic; say what the chosen speed does. */
    private void updatePaceUi() {
        String p = Prefs.pace(this);
        boolean classic = "classic".equals(p);
        paceNote.setText("bullet".equals(p) ? R.string.pace_note_bullet : ("blitz".equals(p) ? R.string.pace_note_blitz : R.string.pace_note_classic));
        thinkBar.setEnabled(classic);
        thinkBar.setAlpha(classic ? 1f : 0.4f);
        deepenCheck.setEnabled(classic);
        deepenCheck.setAlpha(classic ? 1f : 0.4f);
    }

    private boolean ignoringBatteryOptimizations() {
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    /** Ask Android to stop restricting OpenCheps in the background (phones often close it otherwise). */
    private void openBatterySettings() {
        try {
            Intent i = ignoringBatteryOptimizations()
                    ? new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    : new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            android.net.Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {}
        }
    }

    private void refreshBackgroundInfo() {
        boolean ok = ignoringBatteryOptimizations();
        btnBattery.setText(ok ? R.string.battery_ok : R.string.battery_allow);
        batteryNote.setText(ok ? R.string.battery_note_ok : R.string.battery_note_restricted);
        String why = com.opencheps.util.ExitReasons.summary(this);
        lastExitNote.setVisibility(why == null ? android.view.View.GONE : android.view.View.VISIBLE);
        if (why != null) lastExitNote.setText(why + " Allow unrestricted battery use below, and lock the app in recent apps.");
    }

    /** Say whether Stockfish is actually inside this build (a local build may lack the 114 MB file). */
    private void updateEngineNote() {
        boolean carballo = engineCarballo.isChecked();
        boolean hasSf = new java.io.File(getApplicationInfo().nativeLibraryDir, "libstockfish.so").exists();
        engineNote.setText(carballo ? R.string.engine_note_carballo
                : (hasSf ? R.string.engine_note_stockfish_ok : R.string.engine_note_stockfish_missing));
    }

    private String thinkLabelText(int ms) {
        String depth;
        if (ms < 500)       depth = "fast";
        else if (ms < 1000) depth = "balanced";
        else if (ms < 2000) depth = "deep";
        else                depth = "very deep";
        return "Think time: " + ms + " ms — " + depth;
    }

    @Override protected void onResume() {
        super.onResume();
        boolean overlay = Settings.canDrawOverlays(this);
        btnOverlay.setEnabled(!overlay);
        btnOverlay.setText(overlay
                ? getString(R.string.overlay_granted)
                : getString(R.string.grant_overlay));
        btnStart.setEnabled(overlay);
        refreshBackgroundInfo();
    }

    private void requestOverlay() {
        Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + getPackageName()));
        startActivity(i);
    }

    private void toast(String m) { Toast.makeText(this, m, Toast.LENGTH_SHORT).show(); }
}
