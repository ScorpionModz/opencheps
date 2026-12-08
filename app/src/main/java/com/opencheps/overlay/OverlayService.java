package com.opencheps.overlay;

import android.app.Service;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;
import android.view.Gravity;
import android.view.WindowManager;

import androidx.annotation.Nullable;

import java.util.List;

public class OverlayService extends Service {

    private static final String TAG = "OC/Overlay";
    private static OverlayService instance;

    private WindowManager wm;
    private ArrowOverlayView arrows;
    private FloatingPanel panel;

    @Nullable @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        arrows = new ArrowOverlayView(this);

        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 0;
        lp.y = 0;
        // Let the window extend into the notch / status-bar area so that (0,0) of the
        // overlay is (0,0) of the screen. ArrowOverlayView also compensates for any
        // remaining offset via getLocationOnScreen().
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }

        try { wm.addView(arrows, lp); }
        catch (Exception e) { Log.e(TAG, "addView arrows failed", e); }

        panel = new FloatingPanel(this);
        panel.attach();
    }

    @Override public void onDestroy() {
        try { if (arrows != null) wm.removeView(arrows); } catch (Exception ignored) {}
        if (panel != null) panel.detach();
        instance = null;
        super.onDestroy();
    }

    public static FloatingPanel panel() {
        return instance == null ? null : instance.panel;
    }

    public static void pushArrows(List<ArrowOverlayView.Arrow> a, Rect bounds) {
        if (instance == null) return;
        instance.arrows.setBoardBounds(bounds);
        instance.arrows.setArrows(a);
    }

    public static void setBoardBounds(Rect bounds) {
        if (instance != null) instance.arrows.setBoardBounds(bounds);
    }

    public static void setBoardFrameColor(int color) {
        if (instance != null) instance.arrows.setBoardFrameColor(color);
    }

    /** True when arrows are currently drawn on top of the board. */
    public static boolean hasArrows() {
        return instance != null && instance.arrows.hasArrows();
    }

    /**
     * Hide / show everything the overlay draws. MediaProjection captures our own
     * overlay, so the service hides it for a moment before grabbing a frame that
     * it is going to analyse.
     */
    public static void setCaptureHidden(boolean hidden) {
        if (instance != null) instance.arrows.setSuppressed(hidden);
    }

    public static void clearArrowsOnly() {
        if (instance != null) instance.arrows.clearArrowsOnly();
    }

    public static void clearAll() {
        if (instance != null) instance.arrows.clearAll();
    }
}
