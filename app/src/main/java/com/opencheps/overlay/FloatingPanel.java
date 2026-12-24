package com.opencheps.overlay;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.TextView;

import com.opencheps.R;
import com.opencheps.util.Prefs;
import com.opencheps.util.Side;

/**
 * The small floating control panel.
 *
 * It must NEVER sit on the chess board: the screen capture sees overlays too, so a panel over the
 * board hides pieces and calibration / tracking fail ("can't find 32 pieces"). {@link #keepOffBoard}
 * therefore moves it above or below the board whenever they overlap (and shrinks it to a bubble when
 * there is no room), and the card has a fixed width so it always fits the screen.
 */
public class FloatingPanel {

    public interface Listener {
        void onPauseToggle(boolean paused);
        void onStop();
        void onRecalibrate();
        void onSideChange(Side newSide);
        /** The user tapped STOCKFISH or CARBALLO on the panel (switch engines mid-session). */
        void onEngineChange(String engineId);
        /** BULLET / BLITZ / CLASSIC tapped (see Pace). */
        void onPaceChange(String paceId);
    }

    /** Colour of the status dot. */
    private static final int OK = 0xFF9DB88A, WARN = 0xFFD6A64A, BAD = 0xFFE08D79, IDLE = 0xFF8E887C;   // sage / amber / terracotta / stone
    private static final int BRASS = 0xFFC9A96A, ON_BRASS = 0xFF1A1408, MUTED_TEXT = 0xFFB4AEA2;

    private final Context ctx;
    private final WindowManager wm;
    private View root, card, bubble, dot, bubbleDot, resultBox;
    private WindowManager.LayoutParams lp;
    private TextView statusTv, evalTv, moveTv, squaresTv, oppTv, bubbleMove, sideWhiteTv, sideBlackTv;
    private TextView engSfTv, engCbTv, paceBulletTv, paceBlitzTv, paceClassicTv;
    private String paceId = "classic";
    private String engineId = Prefs.ENGINE_STOCKFISH;
    private View bubbleIcon;
    private ImageButton toggleBtn;
    private boolean paused = false;
    private boolean collapsed = false;           // the bubble is what is on screen
    private boolean dragging = false;
    private boolean userCollapsed = false;       // the user pressed minimise
    private boolean settingsOpen = false;        // gear: side + engine rows
    private View settingsBox;
    private int lastCardH;                       // height of the expanded card when last measured
    private long lastDockMs;
    private Side userSide = Side.WHITE;
    private int screenW, screenH;
    private Rect lastBoard;
    private Listener listener;

    public FloatingPanel(Context ctx) {
        this.ctx = ctx;
        this.wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
    }

    public void setListener(Listener l) { this.listener = l; }

    private int dp(float v) { return Math.round(v * ctx.getResources().getDisplayMetrics().density); }

    @SuppressLint("ClickableViewAccessibility")
    public void attach() {
        if (root != null) return;
        root = LayoutInflater.from(ctx).inflate(R.layout.floating_panel, null);
        card        = root.findViewById(R.id.panelCard);
        bubble      = root.findViewById(R.id.panelBubble);
        dot         = root.findViewById(R.id.panelDot);
        bubbleDot   = root.findViewById(R.id.panelBubbleDot);
        bubbleIcon  = root.findViewById(R.id.panelBubbleIcon);
        bubbleMove  = root.findViewById(R.id.panelBubbleMove);
        resultBox   = root.findViewById(R.id.panelResult);
        settingsBox = root.findViewById(R.id.panelSettings);
        statusTv    = root.findViewById(R.id.panelStatus);
        evalTv      = root.findViewById(R.id.panelEval);
        moveTv      = root.findViewById(R.id.panelMove);
        squaresTv   = root.findViewById(R.id.panelSquares);
        oppTv       = root.findViewById(R.id.panelOpp);
        sideWhiteTv = root.findViewById(R.id.sideWhite);
        sideBlackTv = root.findViewById(R.id.sideBlack);
        engSfTv     = root.findViewById(R.id.engineStockfishPill);
        engCbTv     = root.findViewById(R.id.engineCarballoPill);
        paceBulletTv  = root.findViewById(R.id.paceBulletPill);
        paceBlitzTv   = root.findViewById(R.id.paceBlitzPill);
        paceClassicTv = root.findViewById(R.id.paceClassicPill);
        toggleBtn   = root.findViewById(R.id.panelToggle);
        ImageButton stopBtn  = root.findViewById(R.id.panelStop);
        ImageButton recalBtn = root.findViewById(R.id.panelRecal);
        ImageButton minBtn   = root.findViewById(R.id.panelCollapse);
        ImageButton gearBtn  = root.findViewById(R.id.panelSettingsBtn);

        toggleBtn.setOnClickListener(v -> {
            paused = !paused;
            toggleBtn.setImageResource(paused ? R.drawable.ic_play : R.drawable.ic_pause);
            toggleBtn.setBackgroundResource(paused ? R.drawable.panel_btn_alt : R.drawable.panel_btn);
            toggleBtn.setColorFilter(BRASS);
            if (paused) setStatus("Paused");
            if (listener != null) listener.onPauseToggle(paused);
        });
        stopBtn.setOnClickListener(v -> { if (listener != null) listener.onStop(); });
        recalBtn.setOnClickListener(v -> { if (listener != null) listener.onRecalibrate(); });
        minBtn.setOnClickListener(v -> { userCollapsed = true; root.post(this::applyDock); });
        bubble.setOnClickListener(v -> {
            userCollapsed = false;
            root.post(() -> {
                applyDock();
                // still a bubble after the tap = there is no room for the card next to the board
                root.postDelayed(() -> {
                    if (collapsed && root != null)
                        android.widget.Toast.makeText(ctx, "No room for the panel next to the board", android.widget.Toast.LENGTH_SHORT).show();
                }, 250);
            });
        });
        gearBtn.setOnClickListener(v -> setSettingsOpen(!settingsOpen));
        sideWhiteTv.setOnClickListener(v -> chooseSide(Side.WHITE));
        sideBlackTv.setOnClickListener(v -> chooseSide(Side.BLACK));
        if (paceBulletTv != null) paceBulletTv.setOnClickListener(v -> choosePace("bullet"));
        if (paceBlitzTv != null) paceBlitzTv.setOnClickListener(v -> choosePace("blitz"));
        if (paceClassicTv != null) paceClassicTv.setOnClickListener(v -> choosePace("classic"));
        if (engSfTv != null) engSfTv.setOnClickListener(v -> chooseEngine(Prefs.ENGINE_STOCKFISH));
        if (engCbTv != null) engCbTv.setOnClickListener(v -> chooseEngine(Prefs.ENGINE_CARBALLO));

        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = dp(12);
        lp.y = dp(56);          // under the status bar until the board is known

        // drag by touching anywhere that is not a button
        View.OnTouchListener drag = new View.OnTouchListener() {
            float dx, dy; int sx, sy; boolean moved;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        dx = e.getRawX(); dy = e.getRawY(); sx = lp.x; sy = lp.y; moved = false;
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.hypot(e.getRawX() - dx, e.getRawY() - dy) > dp(8)) {
                            moved = true; dragging = true;
                            lp.x = sx + (int) (e.getRawX() - dx);
                            lp.y = sy + (int) (e.getRawY() - dy);
                            try { wm.updateViewLayout(root, lp); } catch (Exception ignored) {}
                            return true;
                        }
                        return false;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        boolean consumed = moved;
                        if (dragging) {
                            dragging = false;
                            // a panel dropped on the board would blind the app: move it off again
                            root.postDelayed(FloatingPanel.this::applyDock, 400);
                        }
                        return consumed;
                    default:
                        return false;
                }
            }
        };
        root.setOnTouchListener(drag);
        bubble.setOnTouchListener(drag);

        try { wm.addView(root, lp); } catch (Exception ignored) {}
        renderSideToggle();
        renderEngineToggle();
        renderPaceToggle();
        setStatus("Starting…");
    }

    // ------------------------------------------------------------------ placement

    /** Tell the panel how big the screen is and put it in a safe starting spot (not over the board). */
    public void placeInitial(int screenWidth, int screenHeight) {
        this.screenW = screenWidth;
        this.screenH = screenHeight;
        if (root == null) return;
        root.post(this::applyDock);
    }

    /** Called with the board's rectangle (screen pixels) every time the board is located. */
    public void keepOffBoard(final Rect board) {
        if (root == null || board == null) return;
        boolean same = lastBoard != null && lastBoard.equals(board);
        long now = android.os.SystemClock.uptimeMillis();
        lastBoard = new Rect(board);
        if (same && now - lastDockMs < 2000) return;       // nothing changed: do not churn the window
        root.post(this::applyDock);
    }

    private PanelPlacement.Board boardOrNull() {
        Rect b = lastBoard;
        return b == null ? null : new PanelPlacement.Board(b.left, b.top, b.right, b.bottom);
    }

    /**
     * Put the panel where it neither covers the board nor flips between card and bubble.
     * All decisions are made by {@link PanelPlacement} (pure, unit-tested).
     */
    private void applyDock() {
        if (root == null || lp == null || dragging) return;
        lastDockMs = android.os.SystemClock.uptimeMillis();
        int sw = screenW > 0 ? screenW : ctx.getResources().getDisplayMetrics().widthPixels;
        int sh = screenH > 0 ? screenH : ctx.getResources().getDisplayMetrics().heightPixels;
        int cardW = dp(276);
        if (!collapsed && card.getHeight() > 0) lastCardH = card.getHeight();
        int cardH = lastCardH > 0 ? lastCardH : dp(170);
        if (!collapsed && root.getHeight() <= 0) { root.postDelayed(this::applyDock, 120); return; }

        PanelPlacement.Result r = PanelPlacement.place(sw, sh, dp(28), dp(8), lp.x, lp.y,
                cardW, cardH, dp(56), boardOrNull(), collapsed, userCollapsed);

        if (r.bubble && !collapsed && !userCollapsed && settingsOpen) {
            setSettingsOpen(false);                         // too tall with the settings: close them first
            return;
        }
        if (r.bubble != collapsed) {
            collapsed = r.bubble;
            card.setVisibility(collapsed ? View.GONE : View.VISIBLE);
            bubble.setVisibility(collapsed ? View.VISIBLE : View.GONE);
            root.post(this::applyDock);                     // size changed: place again once laid out
            return;
        }
        if (r.x != lp.x || r.y != lp.y) {
            lp.x = r.x; lp.y = r.y;
            try { wm.updateViewLayout(root, lp); } catch (Exception ignored) {}
        }
    }

    private void setSettingsOpen(boolean open) {
        settingsOpen = open;
        if (settingsBox != null) settingsBox.setVisibility(open ? View.VISIBLE : View.GONE);
        if (root != null) root.post(() -> { lastCardH = 0; root.post(this::applyDock); });
    }

    /**
     * Re-add the panel window if the system dropped it (some phones remove overlay windows when
     * the app is in the background or the network / display configuration changes).
     */
    public void ensureAttached() {
        if (root == null || lp == null) return;
        root.post(() -> {
            try {
                if (!root.isAttachedToWindow()) {
                    wm.addView(root, lp);
                    com.opencheps.util.DebugLog.add("panel window was gone - re-added");
                }
            } catch (Exception e) {
                com.opencheps.util.DebugLog.add("panel re-add failed: " + e);
            }
        });
    }

    // ------------------------------------------------------------------ content

    private void chooseSide(Side s) {
        if (s == userSide) return;
        userSide = s;
        renderSideToggle();
        if (listener != null) listener.onSideChange(s);
    }

    private void renderSideToggle() {
        if (sideWhiteTv == null || sideBlackTv == null) return;
        sideWhiteTv.post(() -> {
            styleChip(sideWhiteTv, userSide == Side.WHITE);
            styleChip(sideBlackTv, userSide == Side.BLACK);
        });
    }

    /** Selected = brass chip with dark text; unselected = hairline outline with muted text. */
    private static void styleChip(TextView t, boolean selected) {
        t.setBackgroundResource(selected ? R.drawable.pill_selected : R.drawable.pill_unselected);
        t.setTextColor(selected ? ON_BRASS : MUTED_TEXT);
    }

    private void chooseEngine(String id) {
        if (id == null || id.equals(engineId)) return;
        engineId = id;
        renderEngineToggle();
        if (listener != null) listener.onEngineChange(id);
    }

    private void renderEngineToggle() {
        if (engSfTv == null || engCbTv == null) return;
        engSfTv.post(() -> {
            boolean sf = Prefs.ENGINE_STOCKFISH.equals(engineId);
            styleChip(engSfTv, sf);
            styleChip(engCbTv, !sf);
        });
    }

    private void choosePace(String id) {
        if (id.equals(paceId)) return;
        paceId = id;
        renderPaceToggle();
        if (listener != null) listener.onPaceChange(id);
    }

    private void renderPaceToggle() {
        if (paceBulletTv == null) return;
        paceBulletTv.post(() -> {
            styleChip(paceBulletTv, "bullet".equals(paceId));
            styleChip(paceBlitzTv, "blitz".equals(paceId));
            styleChip(paceClassicTv, "classic".equals(paceId));
        });
    }

    /** Show which game speed is selected. */
    public void setPace(String id) {
        if (id == null) return;
        paceId = id;
        renderPaceToggle();
    }

    /** Show which engine is selected (also called by the service when it has to fall back). */
    public void setEngine(String id) {
        if (id == null) return;
        engineId = Prefs.ENGINE_CARBALLO.equals(id) ? Prefs.ENGINE_CARBALLO : Prefs.ENGINE_STOCKFISH;
        renderEngineToggle();
    }

    /**
     * Is the panel on top of the (known) board right now? An unknown board counts as "no": hiding the
     * panel on every capture while there is no board to protect (the chess app is not open yet) made
     * it blink forever.
     */
    public boolean mayCoverBoard() {
        if (root == null || lp == null) return false;
        int w = root.getWidth(), h = root.getHeight();
        if (w <= 0 || h <= 0) return false;
        return PanelPlacement.overlaps(lp.x, lp.y, w, h, boardOrNull());
    }

    /**
     * Main thread: make the panel invisible for a moment so the screen capture does not see it.
     * Only done when it really is over the board; a panel parked off the board is never hidden.
     */
    public void setCaptureHiddenNow(boolean hidden) {
        if (root == null) return;
        if (hidden && !mayCoverBoard()) return;
        root.setVisibility(hidden ? View.INVISIBLE : View.VISIBLE);
    }

    public void setUserSide(Side s) {
        userSide = s;
        renderSideToggle();
    }

    public boolean isPaused() { return paused; }

    /** Dot colour for a status text: green = working, amber = waiting / calibrating, red = problem. */
    static int toneFor(String s) {
        if (s == null) return IDLE;
        String t = s.toLowerCase();
        if (t.contains("error") || t.contains("lost") || t.contains("illegal") || t.contains("invalid")
                || t.contains("unclear") || t.contains("no legal") || t.contains("flip board")
                || t.contains("can't read")) return BAD;
        if (t.startsWith("calibrate") || t.contains("show the starting") || t.contains("looking")
                || t.contains("waiting") || t.contains("saw change") || t.contains("unclear change")
                || t.contains("analyzing") || t.contains("checking") || t.contains("starting")
                || t.contains("recalibrating") || t.contains("paused") || t.contains("opponent")
                || t.contains("re-reading") || t.contains("not visible") || t.contains("full recalibration")
                || t.contains("turn —")) return WARN;
        if (t.contains("your turn") || t.contains("calibrated") || t.contains("ready") || t.contains("re-synced")
                || t.contains("resumed") || t.contains("restarted")) return OK;
        return IDLE;
    }

    private void paintDots(int color) {
        ColorStateList c = ColorStateList.valueOf(color);
        if (dot != null) dot.setBackgroundTintList(c);
        if (bubbleDot != null) bubbleDot.setBackgroundTintList(c);
    }

    public void setStatus(final String s) {
        if (root == null) return;
        root.post(() -> {
            if (statusTv != null) statusTv.setText(s == null ? "" : s);
            paintDots(toneFor(s));
        });
    }

    /**
     * Show the opponent's last move and YOUR best move.
     * @param evalSign >0 good for you, <0 bad for you, 0 equal (colours the evaluation pill)
     */
    public void setResult(final String opponent, final String san, final String squares,
                          final String eval, final int evalSign) {
        if (root == null) return;
        root.post(() -> {
            if (oppTv != null) {
                boolean has = opponent != null && !opponent.isEmpty();
                oppTv.setVisibility(has ? View.VISIBLE : View.GONE);
                oppTv.setText(has ? "Opponent played " + opponent : "");
            }
            if (moveTv != null) moveTv.setText(san == null || san.isEmpty() ? "—" : san);
            if (squaresTv != null) squaresTv.setText(squares == null ? "" : squares);
            if (evalTv != null) {
                evalTv.setText(eval == null ? "" : eval);
                evalTv.setTextColor(evalSign > 0 ? OK : (evalSign < 0 ? BAD : WARN));
            }
            if (resultBox != null) resultBox.setVisibility(View.VISIBLE);
            if (bubbleMove != null && bubbleIcon != null) {
                bubbleMove.setText(san == null ? "" : san);
                bubbleMove.setVisibility(san == null || san.isEmpty() ? View.GONE : View.VISIBLE);
                bubbleIcon.setVisibility(san == null || san.isEmpty() ? View.VISIBLE : View.GONE);
            }
            root.post(this::applyDock);
        });
    }

    public void clearResult() {
        if (root == null) return;
        root.post(() -> {
            if (resultBox != null) resultBox.setVisibility(View.GONE);
            if (bubbleMove != null && bubbleIcon != null) {
                bubbleMove.setVisibility(View.GONE);
                bubbleIcon.setVisibility(View.VISIBLE);
            }
            root.post(this::applyDock);
        });
    }

    /** Older callers: free text for the evaluation pill (and show the result box). */
    public void setEval(final String s) {
        if (s == null || s.isEmpty()) { clearResult(); return; }
        if (root == null) return;
        root.post(() -> {
            if (evalTv != null) evalTv.setText(s);
            if (resultBox != null) resultBox.setVisibility(View.VISIBLE);
        });
    }

    public void detach() {
        if (root != null) {
            try { wm.removeView(root); } catch (Exception ignored) {}
            root = null;
        }
    }
}
