package com.opencheps.capture;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.opencheps.R;
import com.opencheps.engine.CarballoEngine;
import com.opencheps.engine.Engine;
import com.opencheps.engine.HybridEngine;
import com.opencheps.engine.Pv;
import com.opencheps.engine.StockfishEngine;
import com.opencheps.overlay.ArrowOverlayView;
import com.opencheps.overlay.FloatingPanel;
import com.opencheps.overlay.OverlayService;
import com.opencheps.util.DebugLog;
import com.opencheps.util.Prefs;
import com.opencheps.util.Side;
import com.opencheps.vision.BoardDetector;
import com.opencheps.vision.FenBuilder;
import com.opencheps.vision.ChessRules;
import com.opencheps.vision.PieceClassifier;
import com.opencheps.vision.SquareSampler;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class ScreenCaptureService extends Service {

    private static final String TAG = "OC/Capture";
    private static final String CHANNEL_ID = "opencheps_capture";

    public static final String EXTRA_RESULT_CODE = "result_code";
    public static final String EXTRA_RESULT_DATA = "result_data";
    public static final String EXTRA_USER_SIDE   = "user_side";
    public static final String ACTION_STOP       = "com.opencheps.STOP";

    private static final int[]   ARROW_COLORS = { 0xFF2E90E8, 0xFFD6A64A, 0xFF8FA7B8 };   // azure reads on cream, brown, green and grey boards
    private static final float[] ARROW_WIDTHS = { 18f, 13f, 10f };
    private static final long    SAMPLE_PERIOD_MS = 420;
    private static final int     LOST_BOARD_THRESHOLD = 8;
    private static final float   CAPTURE_MAX_EDGE = 640f;
    /** How long the overlay stays hidden before we grab a "clean" frame. */
    private static final long    CLEAN_SETTLE_MS = 180;   // long enough for the compositor to apply a hide (arrows / panel)
    /** While arrows are up we re-check with a clean frame at least this often. */
    private static final long    FORCE_CLEAN_EVERY_MS = 8000;   // the arrows vanish for ~180 ms at each clean frame: keep that rare
    /** Identical unclear frames before we trust the screen over our own state. */
    private static final int     RESYNC_AFTER = 3;
    /** Longest run of moves we try to explain between two confirmed frames (you + bot + you...). */
    private static final int     MAX_EXPLAIN_PLIES = 3;
    /**
     * After a re-sync the board alone may not say whose turn it is (no check, no last-move
     * highlight). If nothing moves for this long we assume the bot is waiting for YOU.
     */
    private static final long    TURN_GUESS_AFTER_MS = 3000;

    private MediaProjection projection;
    private VirtualDisplay   virtualDisplay;
    private ImageReader      reader;
    private HandlerThread    workerThread;
    private Handler          worker;
    private HandlerThread    engineThread;
    private Handler          engineHandler;

    private volatile Engine  engine;
    /** Pure-Java engine: the helper for the quick first arrow / safety net, and a choice of its own. */
    private CarballoEngine   carballo;
    /** Set when the running search was aborted on purpose (its empty answer is not an error). */
    private volatile boolean searchAborted;
    /** Why the service is stopping (for the debug log). */
    private String stopReason = "unknown";
    /** The system ended the screen capture: nothing is captured any more, but the panel stays to say so. */
    private volatile boolean captureEnded;

    private void stopWithReason(String why) {
        stopReason = why;
        DebugLog.add("stopping: " + why);
        stopSelf();
    }

    /**
     * Android ended the screen capture (the user tapped the cast chip, the screen locked, another app
     * started casting, ...). Do NOT silently remove everything - that looked like "the overlay just
     * disappears". Keep the panel up and say what happened; the user restarts from OpenCheps.
     */
    private void onProjectionStopped() {
        if (destroyed || captureEnded) return;
        captureEnded = true;
        DebugLog.add("MediaProjection stopped by Android / the user - capture ended");
        if (worker != null) worker.removeCallbacksAndMessages(null);
        abortEngine();
        OverlayService.clearAll();
        panelStatus("Screen capture was stopped by Android — open OpenCheps and tap Start again");
        // do not leave a dead panel around forever
        new Handler(getMainLooper()).postDelayed(() -> { if (!destroyed) stopWithReason("capture ended 5 min ago"); }, 5 * 60_000L);
    }
    private volatile boolean destroyed;
    private volatile boolean engineReady;
    private volatile boolean engineBusy = false;
    private PieceClassifier  classifier;
    private Bitmap reusableBmp;

    private int captureW, captureH, density;
    private int screenW, screenH;
    private float capToScreenX = 1f, capToScreenY = 1f;
    private volatile boolean busy = false;
    private volatile boolean paused = false;

    private Side userSide = Side.WHITE;

    private char[][] confirmedGrid;
    private char[][] candidateGrid;
    private int candidateRepeats;
    /** The position we are tracking: placement + side to move + castling + en passant. */
    private ChessRules.State tracked;
    /** False right after a re-sync when the turn could not be read from the board. */
    private boolean turnKnown = false;
    private long turnGuessAtMs = 0;
    private String lastEngineFen = "";
    private String lastDisplayedArrowFen = "";
    /**
     * Game record for the engine: the position we started tracking from and every move played
     * since (UCI). Stockfish then sees repetitions and the 50-move counter.
     */
    private String gameBaseFen = null;
    private final List<String> gameMoves = new ArrayList<>();
    /** What the opponent played last (SAN), "" when unknown (a re-sync lost the moves). */
    private String lastOppMove = "";
    private int lostBoardCount = 0;
    private BoardDetector.Board lastKnownBoard;
    // arrows-on-screen change detector (see needsCleanFrame)
    private SquareSampler.Sample[] arrowSig;
    private long lastCleanMs = 0;
    private List<ArrowOverlayView.Arrow> currentArrows = new ArrayList<>();

    @Nullable @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopWithReason("Stop in the notification");
            return START_NOT_STICKY;
        }

        // A MediaProjection grant cannot be re-used after the process was killed, and
        // START_STICKY used to hand us a null intent here (-> NullPointerException).
        if (intent == null) {
            stopWithReason("restarted without a screen-capture grant");
            return START_NOT_STICKY;
        }

        startInForeground();

        int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        Intent data = intent.getParcelableExtra(EXTRA_RESULT_DATA);
        String sideStr = intent.getStringExtra(EXTRA_USER_SIDE);
        if (sideStr == null) sideStr = Prefs.userSide(this);
        userSide = "b".equals(sideStr) ? Side.BLACK : Side.WHITE;

        MediaProjectionManager mpm =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(resultCode, data);
        if (projection == null) {
            Log.e(TAG, "MediaProjection acquisition failed");
            stopWithReason("MediaProjection acquisition failed");
            return START_NOT_STICKY;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { onProjectionStopped(); }
        }, null);
        DebugLog.add("service started; side " + userSide + ", Android " + Build.VERSION.SDK_INT);

        workerThread = new HandlerThread("oc-worker", Thread.NORM_PRIORITY + 1);
        workerThread.start();
        worker = new Handler(workerThread.getLooper());

        engineThread = new HandlerThread("oc-engine", Thread.NORM_PRIORITY);
        engineThread.start();
        engineHandler = new Handler(engineThread.getLooper());

        classifier = new PieceClassifier();

        engineHandler.post(this::startChosenEngine);      // Stockfish takes a while to load: not on the sampling thread

        setupVirtualDisplay();
        wirePanel();
        worker.postDelayed(sampleLoop, 1000);
        panelStatus("Starting as " + userSide);
        return START_NOT_STICKY;
    }

    private void wirePanel() { wirePanel(0); }

    private void wirePanel(int attempt) {
        new Handler(getMainLooper()).postDelayed(() -> {
            FloatingPanel p = OverlayService.panel();
            if (p == null && attempt < 15) { wirePanel(attempt + 1); return; }   // overlay service not up yet
            if (p != null) {
                p.placeInitial(screenW, screenH);
                p.setUserSide(userSide);
                p.setEngine(Prefs.engine(getApplicationContext()));
                p.setListener(new FloatingPanel.Listener() {
                    @Override public void onPauseToggle(boolean isPaused) {
                        paused = isPaused;
                        if (isPaused) {
                            OverlayService.clearAll();
                            panelStatus("Paused");
                        } else {
                            lastEngineFen = "";
                            lastDisplayedArrowFen = "";
                            candidateGrid = null;
                            candidateRepeats = 0;
                            if (worker != null) worker.post(() -> drainReader());
                            panelStatus("Resumed");
                        }
                    }
                    @Override public void onStop() { stopWithReason("panel stop button"); }
                    @Override public void onRecalibrate() {
                        classifier.reset();
                        resetGameState();
                        OverlayService.clearAll();
                        panelStatus("Recalibrating · show starting position");
                    }
                    @Override public void onEngineChange(String engineId) {
                        // Mid-session switch: no need to Stop/Start the whole service
                        if (worker != null) worker.post(() -> {
                            abortEngine();                    // free the engine thread, then switch there
                            if (engineHandler != null) engineHandler.post(() -> switchEngine(engineId));
                        });
                    }
                    @Override public void onSideChange(Side newSide) {
                        userSide = newSide;
                        Prefs.setUserSide(getApplicationContext(),
                                newSide == Side.BLACK ? "b" : "w");
                        if (classifier.isTrained() && classifier.bootstrapSide() != newSide) {
                            classifier.reset();
                            resetGameState();
                            OverlayService.clearAll();
                            panelStatus("Switched to " + newSide + " · recalibrate");
                        } else {
                            lastEngineFen = "";
                            lastDisplayedArrowFen = "";
                            panelStatus("Now playing " + newSide);
                        }
                    }
                });
            }
        }, 400);
    }

    private void resetGameState() {
        confirmedGrid = null;
        candidateGrid = null;
        candidateRepeats = 0;
        lastEngineFen = "";
        lastDisplayedArrowFen = "";
        tracked = null;
        turnKnown = false;
        arrowSig = null;
        currentArrows = new ArrayList<>();
        gameBaseFen = null;
        gameMoves.clear();
        lastOppMove = "";
        abortEngine();
    }

    private final Runnable sampleLoop = new Runnable() {
        private long lastWatchdogMs;
        @Override public void run() {
            if (captureEnded || destroyed) return;
            try { if (!paused) sampleOnce(); else drainReader(); }
            catch (Throwable t) {
                Log.e(TAG, "sample error", t);
                DebugLog.add("sample error: " + t);
            }
            long now = SystemClock.uptimeMillis();
            if (now - lastWatchdogMs > 3000) {          // the system sometimes drops overlay windows
                lastWatchdogMs = now;
                OverlayService.ensureAttached();
            }
            if (worker != null) worker.postDelayed(this, SAMPLE_PERIOD_MS);
        }
    };

    private void drainReader() {
        if (reader == null) return;
        while (true) {
            Image im;
            try { im = reader.acquireNextImage(); }
            catch (Exception e) { break; }
            if (im == null) break;
            im.close();
        }
    }

    /** The last board frame that was analysed; see idleTick(). Only touched on the worker thread. */
    private Bitmap lastFrame;
    private boolean frameKept;

    private void setLastFrame(Bitmap b) {
        Bitmap old = lastFrame;
        lastFrame = b;
        if (old != null && old != b && !old.isRecycled()) old.recycle();
    }

    /**
     * Screen capture delivers a new frame ONLY when something on the screen changes. After a
     * move animation has finished nothing may change any more (no clock, no animation), so the
     * "second identical frame" the loop waits for never comes - and then the move is never
     * confirmed and no arrow ever appears. So when there is no new frame, the last frame IS
     * still the screen: look at it again.
     */
    private void idleTick() {
        if (paused || busy) return;
        Bitmap f = lastFrame;
        if (f == null || f.isRecycled() || !classifier.isTrained() || tracked == null
                || lastKnownBoard == null) return;
        busy = true;
        try {
            if (candidateGrid != null) {
                // a change is waiting to be confirmed by a second identical frame
                frameKept = false;
                analyseFrame(f);
            } else {
                boolean needGuess = !turnKnown && SystemClock.uptimeMillis() >= turnGuessAtMs;
                boolean needQuery = userToMove() && !engineBusy
                        && !ChessRules.toFen(tracked).equals(lastEngineFen);
                if (needGuess || needQuery) handleStablePosition(lastKnownBoard);
            }
        } catch (Exception e) {
            Log.w(TAG, "idle tick failed: " + e.getMessage(), e);
        } finally {
            busy = false;
        }
    }

    private void sampleOnce() {
        if (busy || reader == null) return;
        Image img;
        try { img = reader.acquireLatestImage(); }
        catch (Exception e) { return; }
        if (img == null) { idleTick(); return; }
        busy = true;
        Bitmap bmp = null;
        boolean keep = false;
        try {
            bmp = imageToBitmap(img);
            img.close();
            img = null;

            // MediaProjection captures OUR OWN overlay too. Arrows drawn over a piece make
            // it look like a different piece (your screenshot: Qd2 read as a pawn, d1/d3
            // read as pawns) and the board never matched again. So while arrows are up we
            // only look for "did anything under them move?" and, if so, hide the overlay
            // for ~130 ms and analyse a clean frame instead.
            // The same goes for our floating panel while calibrating: if it could cover the board
            // (it normally parks itself off the board), hide it for the frame so the starting
            // position is not partly covered.
            boolean arrowsUp = OverlayService.hasArrows();
            boolean panelMayCover = !classifier.isTrained() && OverlayService.panelMayCoverBoard();
            if (arrowsUp || panelMayCover) {
                if (classifier.isTrained() && arrowsUp && !needsCleanFrame(bmp)) return;
                bmp.recycle();
                bmp = grabCleanFrame();
                if (bmp == null) return;
            }

            frameKept = false;
            analyseFrame(bmp);
            keep = frameKept;
        } catch (Exception e) {
            Log.w(TAG, "loop iter failed: " + e.getMessage(), e);
        } finally {
            if (bmp != null && !bmp.isRecycled()) {
                if (keep) setLastFrame(bmp); else bmp.recycle();
            }
            if (img != null) try { img.close(); } catch (Exception ignored) {}
            busy = false;
        }
    }

    /** Everything done with one board frame (also called again for the SAME frame by idleTick). */
    private void analyseFrame(Bitmap bmp) throws Exception {
            BoardDetector.Board board = BoardDetector.locate(bmp, lastKnownBoard);

            if (board == null) {
                lostBoardCount++;
                if (lostBoardCount < LOST_BOARD_THRESHOLD) {
                    if (lostBoardCount == 1) panelStatus("Looking for board…");
                    return;
                }
                panelStatus("Board lost (" + lostBoardCount + ")");
                OverlayService.clearAll();
                return;
            }
            lostBoardCount = 0;
            if (lastKnownBoard == null || lastKnownBoard.left != board.left || lastKnownBoard.top != board.top
                    || lastKnownBoard.side != board.side) {
                DebugLog.add("board at " + board.left + "," + board.top + " side " + board.side
                        + " (capture " + captureW + "x" + captureH + ")");
            }
            lastKnownBoard = board;
            Rect screenBounds = boardBoundsOnScreen(board);
            OverlayService.setBoardBounds(screenBounds);
            // The capture sees our own panel: keep it off the board or pieces get hidden.
            FloatingPanel fp = OverlayService.panel();
            if (fp != null) fp.keepOffBoard(screenBounds);

            if (!engineReady) {
                panelStatus("Board found · waiting for engine");
                return;
            }

            if (!classifier.isTrained()) {
                // A position typed in on the main screen (mid-game start) is used once; without
                // one we calibrate from the starting position (or after 1-2 opening moves).
                ChessRules.State wanted = ChessRules.parseFen(Prefs.startFen(getApplicationContext()));
                boolean ok = wanted != null
                        ? classifier.tryBootstrapFromPosition(bmp, board, wanted, userSide)
                        : classifier.tryBootstrap(bmp, board);
                if (!ok) {
                    String why = classifier.bootstrapFailure();
                    panelStatus(why == null || why.isEmpty()
                            ? (wanted != null ? "Waiting for the board to match your position"
                                              : "Show the starting position to calibrate")
                            : "Calibrate: " + why);
                    OverlayService.setBoardFrameColor(0x66D6A64A);
                    return;
                }
                Side detected = classifier.bootstrapSide();
                if (detected != userSide) {
                    classifier.reset();
                    panelStatus("Board is " + detected + " at the bottom — flip board or change colour");
                    OverlayService.setBoardFrameColor(0x66E08D79);
                    return;
                }
                OverlayService.setBoardFrameColor(0x66C9A96A);
                if (wanted != null) Prefs.setStartFen(getApplicationContext(), "");   // used once
                // the calibration position may already contain the opponent's first move
                confirmedGrid = copyGrid(classifier.bootstrapGrid());
                tracked = classifier.bootstrapState();
                turnKnown = true;
                startGameRecord(tracked);
                lastEngineFen = "";
                candidateGrid = null;
                candidateRepeats = 0;
                panelStatus(engineLabel() + " · calibrated · you play " + userSide);
                handleStablePosition(board);
                return;
            }

            frameKept = true;                 // a real board frame: idleTick() may look at it again
            char[][] grid = classifier.classifyBoard(bmp, board);
            if (grid == null) return;

            grid = repairWithMoveLogic(confirmedGrid, grid);

            if (gridsEqual(grid, confirmedGrid)) {
                candidateGrid = null;
                candidateRepeats = 0;
                classifier.commitConfirmed(confirmedGrid, bmp, board);
                handleStablePosition(board);
                return;
            }

            // The screen no longer matches what the arrows were computed for: take them down
            // at once (they come back by themselves if the board turns out unchanged).
            if (!gridsEqual(grid, candidateGrid)) {
                candidateGrid = grid;
                candidateRepeats = 1;
                hideArrows();
                abortEngine();
                panelStatus("Saw change…");
                return;
            }
            candidateRepeats++;

            // Replay legal moves from the tracked position until the board matches: this
            // follows one move, but also "you moved and the bot already answered" (two moves
            // between two frames), castling, en passant and promotions, and it gives the exact
            // side to move afterwards.
            ChessRules.Explained played = explainChange(grid);
            if (played != null) {
                ChessRules.State next = played.end;
                StringBuilder mv = new StringBuilder();
                for (int i = 0; i < played.moves.size(); i++)
                    mv.append(ChessRules.san(played.before.get(i), played.moves.get(i))).append(' ');
                DebugLog.add("followed: " + mv.toString().trim() + " -> " + ChessRules.toFen(next));
                recordMoves(played);
                tracked = next;
                turnKnown = true;
                confirmedGrid = ChessRules.toGrid(next.b, whiteAtBottom());   // true pieces, repairs misreads
                classifier.commitConfirmed(confirmedGrid, bmp, board);
                candidateGrid = null;
                candidateRepeats = 0;
                lastEngineFen = "";            // drops any analysis still running for the old position
                handleStablePosition(board);
                return;
            }

            if (candidateRepeats >= RESYNC_AFTER) {
                DebugLog.add("UNEXPLAINED change: tracked=" + ChessRules.toFen(tracked)
                        + "  screen=" + new String(ChessRules.fromGrid(grid, whiteAtBottom())));
                if (resyncFromScreen(grid, bmp, board)) {
                    handleStablePosition(board);
                } else {
                    panelStatus("Position unclear (recalibrate?)");
                }
            } else {
                panelStatus("Unclear change…");
            }
    }

    /**
     * With arrows on screen: has any square changed since the previous arrows-on frame?
     * The arrows are static, so any difference is a real change (piece moved, animation).
     */
    private boolean needsCleanFrame(Bitmap bmp) {
        if (lastKnownBoard == null || !classifier.isTrained()) return true;
        long now = SystemClock.uptimeMillis();
        if (now - lastCleanMs > FORCE_CLEAN_EVERY_MS) return true;
        SquareSampler.Sample[] sig = classifier.sampleBoard(bmp, lastKnownBoard);
        SquareSampler.Sample[] prev = arrowSig;
        arrowSig = sig;
        if (prev == null) return false;               // first frame after new arrows = baseline
        return classifier.countChangedSquares(prev, sig) > 0;
    }

    /** Hide our overlay, wait for the compositor, grab a frame, show the overlay again. */
    private Bitmap grabCleanFrame() {
        OverlayService.setCaptureHidden(true);
        try {
            Thread.sleep(CLEAN_SETTLE_MS);
            Image im = reader.acquireLatestImage();
            if (im == null) return null;
            Bitmap b;
            try { b = imageToBitmap(im); } finally { im.close(); }
            lastCleanMs = SystemClock.uptimeMillis();
            arrowSig = null;
            return b;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            Log.w(TAG, "clean frame failed: " + e.getMessage());
            return null;
        } finally {
            OverlayService.setCaptureHidden(false);
        }
    }

    /**
     * Stockfish is a separate process that can die: start it again. Carballo is plain Java and
     * stays healthy, so when Stockfish cannot come back the session simply continues on Carballo.
     */
    private void restartEngine() {
        if (destroyed) return;
        HybridEngine h = engine instanceof HybridEngine ? (HybridEngine) engine : null;
        if (h == null || !h.hasStockfish()) { engineReady = true; return; }
        engineReady = false;
        StockfishEngine sf = new StockfishEngine();
        try {
            sf.start(getApplicationContext());
            h.setStockfish(sf);
            engineReady = true;
            panelStatus("Stockfish restarted");
        } catch (Throwable e) {
            try { sf.stop(); } catch (Throwable ignored) {}
            Log.e(TAG, "Stockfish restart failed, continuing on Carballo", e);
            DebugLog.add("Stockfish restart failed: " + e);
            switchedToCarballoBecauseStockfishFailed(h);
        }
    }

    private void switchedToCarballoBecauseStockfishFailed(HybridEngine h) {
        h.setStockfish(null);
        Prefs.setEngine(getApplicationContext(), Prefs.ENGINE_CARBALLO);
        FloatingPanel p = OverlayService.panel();
        if (p != null) p.setEngine(Prefs.ENGINE_CARBALLO);
        engineReady = true;
        panelStatus("Carballo ready (Stockfish failed) · you play " + userSide);
    }

    /**
     * Start Stockfish and give it to the hybrid engine.
     * @return null on success, otherwise a short human-readable reason (already in the debug log)
     */
    private String tryStartStockfish(HybridEngine h) {
        java.io.File bin = new java.io.File(getApplicationInfo().nativeLibraryDir, "libstockfish.so");
        if (!bin.exists()) {
            DebugLog.add("Stockfish not in this APK: " + bin + " missing");
            return "Stockfish is not in this APK (libstockfish.so missing)";
        }
        StockfishEngine sf = new StockfishEngine();
        try {
            sf.start(getApplicationContext());
            h.setStockfish(sf);
            return null;
        } catch (Throwable e) {
            try { sf.stop(); } catch (Throwable ignored) {}      // never leave a half-started process eating RAM
            String m = String.valueOf(e.getMessage());
            if (m.length() > 90) m = m.substring(0, 90);
            Log.w(TAG, "Stockfish failed to start: " + e);
            DebugLog.add("Stockfish failed to start: " + e);
            return "Stockfish failed to start (" + m + ")";
        }
    }

    /**
     * Start the engine chosen on the main screen. Carballo (pure Java) is always created: it gives the
     * instant first arrow, backs Stockfish up, and IS the engine when the user picks Carballo.
     */
    private void startChosenEngine() {
        String choice = Prefs.engine(getApplicationContext());
        try {
            carballo = new CarballoEngine(16);        // small hash: a phone running a chess app is short of memory
        } catch (Throwable t) {
            Log.e(TAG, "Carballo failed to start", t);
            DebugLog.add("Carballo failed to start: " + t);
            engineReady = false;
            panelStatus("Engine error: " + t.getMessage());
            return;
        }
        HybridEngine h = new HybridEngine(carballo, null);
        engine = h;
        if (Prefs.ENGINE_STOCKFISH.equals(choice)) {
            String why = tryStartStockfish(h);
            if (why != null) {
                Prefs.setEngine(getApplicationContext(), Prefs.ENGINE_CARBALLO);
                FloatingPanel p = OverlayService.panel();
                if (p != null) p.setEngine(Prefs.ENGINE_CARBALLO);
                engineReady = true;
                panelStatus("Carballo ready · " + why);
                return;
            }
        }
        engineReady = true;
        panelStatus(engineLabel() + " ready · you play " + userSide);
    }

    /** Switch Stockfish <-> Carballo from the panel without restarting the capture session. */
    private void switchEngine(String engineId) {
        if (destroyed) return;
        HybridEngine h = engine instanceof HybridEngine ? (HybridEngine) engine : null;
        if (h == null) return;
        Prefs.setEngine(getApplicationContext(), engineId);
        abortEngine();
        panelStatus("Switching to " + engineLabel(engineId) + "…");
        if (Prefs.ENGINE_CARBALLO.equals(engineId)) {
            h.setStockfish(null);                         // stops the Stockfish process
        } else {
            String why = tryStartStockfish(h);
            if (why != null) {
                h.setStockfish(null);
                Prefs.setEngine(getApplicationContext(), Prefs.ENGINE_CARBALLO);
                FloatingPanel p = OverlayService.panel();
                if (p != null) p.setEngine(Prefs.ENGINE_CARBALLO);
                engineReady = true;
                panelStatus("Carballo ready · " + why);
                return;
            }
        }
        lastEngineFen = "";                               // think again about the position on screen
        lastDisplayedArrowFen = "";
        OverlayService.clearArrowsOnly();
        panelStatus(engineLabel(engineId) + " ready · you play " + userSide);
    }

    private String engineLabel() { return engineLabel(Prefs.engine(getApplicationContext())); }

    private static String engineLabel(String id) {
        return Prefs.ENGINE_CARBALLO.equals(id) ? "Carballo" : "Stockfish";
    }

    /** Stop a running search: the screen changed, its answer would be thrown away anyway. */
    private void abortEngine() {
        Engine e = engine;
        if (e != null && engineBusy) { searchAborted = true; e.abortSearch(); }
    }

    private void startGameRecord(ChessRules.State from) {
        gameBaseFen = from == null ? null : ChessRules.toFen(from);
        gameMoves.clear();
        lastOppMove = "";
    }

    private char[][] copyGrid(char[][] g) {
        char[][] o = new char[8][8];
        for (int r = 0; r < 8; r++) o[r] = Arrays.copyOf(g[r], 8);
        return o;
    }

    private boolean whiteAtBottom() { return classifier.bootstrapSide() != Side.BLACK; }

    private char[][] whitePovGrid(char[][] g) {
        return whiteAtBottom() ? g : FenBuilder.flip(g);
    }

    /** It is your move: turn known, and the side to move is the colour you play. */
    private boolean userToMove() {
        return tracked != null && turnKnown && tracked.whiteToMove == (userSide == Side.WHITE);
    }

    private void hideArrows() {
        OverlayService.clearArrowsOnly();
        arrowSig = null;
    }

    /** Take the arrows down for good (opponent's turn / position changed). */
    private void dropArrows() {
        OverlayService.clearArrowsOnly();
        currentArrows = new ArrayList<>();
        lastDisplayedArrowFen = "";
        arrowSig = null;
    }

    /**
     * The board on screen equals the tracked position. Decide what to show: one arrow on
     * your turn, nothing on the opponent's - while we keep watching the board either way.
     */
    private void handleStablePosition(BoardDetector.Board board) {
        if (tracked == null) return;
        if (!turnKnown) {
            if (SystemClock.uptimeMillis() < turnGuessAtMs) {
                hideArrows();
                panelStatus("Checking whose turn it is…");
                return;
            }
            // Nothing moved for a few seconds and the board gave no hint: the bot answers fast,
            // so it is most likely waiting for you. A real move corrects this on the next frame.
            tracked = ChessRules.withTurn(tracked, userSide == Side.WHITE);
            turnKnown = true;
            startGameRecord(tracked);
            lastEngineFen = "";
            panelStatus(engineLabel() + " · your turn (assumed)");
        }
        if (userToMove()) {
            if (!ChessRules.toFen(tracked).equals(lastEngineFen)) {
                queryEngineAndRender(board);
            } else {
                repushCurrentArrows(board);
                panelStatus(engineLabel() + " · your turn");
            }
        } else {
            dropArrows();
            panelClearResult();
            panelStatus((tracked.whiteToMove ? Side.WHITE : Side.BLACK) + "'s turn — waiting");
        }
    }

    /** Which legal move sequence (1..3 plies) turns the tracked position into this screen? */
    private ChessRules.Explained explainChange(char[][] grid) {
        if (tracked == null) return null;
        char[] target = ChessRules.fromGrid(grid, whiteAtBottom());
        return ChessRules.explainEither(tracked, target, MAX_EXPLAIN_PLIES);
    }

    /**
     * Keep the game record (for the engine) and remember what the OPPONENT just played.
     * When the first move of the sequence belongs to a side that was not on move in our
     * tracked state (a wrong turn guess), the record is restarted from the position before it.
     */
    private void recordMoves(ChessRules.Explained played) {
        if (played.moves.isEmpty()) return;
        if (gameBaseFen == null || played.before.get(0).whiteToMove != tracked.whiteToMove) {
            startGameRecord(played.before.get(0));
        }
        boolean userIsWhite = userSide == Side.WHITE;
        String opp = "";
        for (int i = 0; i < played.moves.size(); i++) {
            ChessRules.State before = played.before.get(i);
            ChessRules.Move m = played.moves.get(i);
            boolean moverIsUser = before.whiteToMove == userIsWhite;
            if (!moverIsUser) opp = ChessRules.san(before, m);
            gameMoves.add(ChessRules.uci(m));
        }
        lastOppMove = opp;
    }

    /**
     * The tracked position cannot explain the screen (misread, missed moves, a new game):
     * take the screen as the truth and work out whose turn it is FROM THE BOARD:
     *  1. a side that is in check must be the side to move;
     *  2. otherwise the last-move highlight: the piece that just moved belongs to the side
     *     that is NOT to move;
     *  3. otherwise unknown - arrows stay off until a move shows whose turn it is, or until
     *     nothing has moved for TURN_GUESS_AFTER_MS.
     */
    private boolean resyncFromScreen(char[][] grid, Bitmap bmp, BoardDetector.Board board) {
        if (!FenBuilder.validate(whitePovGrid(grid)).ok) return false;
        char[] wp = ChessRules.fromGrid(grid, whiteAtBottom());
        boolean[] cr = ChessRules.guessCastling(wp);
        ChessRules.State asWhite = new ChessRules.State(wp, true,  cr[0], cr[1], cr[2], cr[3], -1);
        ChessRules.State asBlack = new ChessRules.State(wp, false, cr[0], cr[1], cr[2], cr[3], -1);
        boolean whiteOk = ChessRules.isLegalPosition(asWhite);
        boolean blackOk = ChessRules.isLegalPosition(asBlack);
        if (!whiteOk && !blackOk) return false;            // both kings attacked / bad read

        Boolean whiteMoves = null;
        if (whiteOk != blackOk) {
            whiteMoves = whiteOk;
        } else {
            Side mover = classifier.lastMoveMover(bmp, board, grid);
            if (mover != null) whiteMoves = (mover == Side.BLACK);
        }

        confirmedGrid = copyGrid(grid);
        classifier.commitConfirmed(confirmedGrid, bmp, board);
        candidateGrid = null;
        candidateRepeats = 0;
        lastEngineFen = "";
        dropArrows();
        abortEngine();
        if (whiteMoves != null) {
            tracked = whiteMoves ? asWhite : asBlack;
            startGameRecord(tracked);
            turnKnown = true;
            panelStatus("Re-synced · " + (whiteMoves ? "White" : "Black") + " to move");
        } else {
            tracked = userSide == Side.WHITE ? asWhite : asBlack;
            startGameRecord(null);
            turnKnown = false;
            turnGuessAtMs = SystemClock.uptimeMillis() + TURN_GUESS_AFTER_MS;
            panelStatus("Re-synced · checking whose turn…");
        }
        return true;
    }

    private void queryEngineAndRender(BoardDetector.Board board) {
        if (confirmedGrid == null || engineHandler == null || !userToMove()) return;
        FenBuilder.Validation v = FenBuilder.validate(whitePovGrid(confirmedGrid));
        if (!v.ok) {
            panelStatus("Invalid: " + v.reason);
            return;
        }
        if (!ChessRules.isLegalPosition(tracked)) {
            panelStatus("Position looks illegal (misread piece?)");
            return;
        }
        String fen = ChessRules.toFen(tracked);
        if (fen.equals(lastEngineFen)) {
            repushCurrentArrows(board);
            return;
        }
        if (engineBusy) {
            panelStatus(engineLabel() + " · analyzing…");
            return;
        }
        lastEngineFen = fen;

        final BoardDetector.Board boardSnap = board;
        final String fenSnap = fen;
        // base position + moves since: the engine sees repetitions and the 50-move rule
        final String baseSnap = gameBaseFen != null ? gameBaseFen : fen;
        final List<String> movesSnap = gameBaseFen != null
                ? new ArrayList<>(gameMoves) : new ArrayList<String>();
        final String oppSnap = lastOppMove;
        final ChessRules.State stateSnap = tracked;
        final Engine engSnap = engine;
        int thinkMs = Prefs.thinkMs(getApplicationContext());
        // Pure-Java Carballo benefits from a little extra wall time compared with native Stockfish
        if (Prefs.ENGINE_CARBALLO.equals(Prefs.engine(getApplicationContext()))) thinkMs = Math.min(4500, thinkMs + 350);
        final int think = thinkMs;
        final int multiPv = 1;                      // locked: single best move
        panelStatus(engineLabel() + " · analyzing… " + think + " ms");
        searchAborted = false;
        engineBusy = true;
        engineHandler.post(() -> {
            try {
                long t0 = System.currentTimeMillis();
                List<Pv> pvs;
                if (engSnap instanceof HybridEngine) {
                    HybridEngine hy = (HybridEngine) engSnap;
                    // quick Carballo answer first (arrow within ~0.2 s), the main engine replaces it
                    pvs = hy.topMoves(baseSnap, movesSnap, think, multiPv, quick -> {
                        if (worker != null) worker.post(() -> showEngineResult(quick, fenSnap, boardSnap,
                                stateSnap, oppSnap, "Carballo quick · refining…", false));
                    });
                    Exception pe = hy.takeStockfishError();
                    if (pe != null && !destroyed) {
                        Log.w(TAG, "Stockfish failed, Carballo answer used", pe);
                        DebugLog.add("Stockfish failed: " + pe);
                        restartEngine();
                    }
                } else {
                    pvs = engSnap.topMoves(baseSnap, movesSnap, think, multiPv);
                }
                final long dt = System.currentTimeMillis() - t0;
                if (pvs == null || pvs.isEmpty()) {
                    lastEngineFen = "";
                    // an aborted search returns nothing on purpose: the position changed, not an error
                    if (!searchAborted) panelStatus("No legal move (mate / stalemate / bad read)");
                    return;
                }
                final List<Pv> fin = pvs;
                if (worker != null) worker.post(() -> showEngineResult(fin, fenSnap, boardSnap,
                        stateSnap, oppSnap, engSnap.name() + " " + dt + " ms", true));
            } catch (Exception e) {
                Log.w(TAG, "engine query failed", e);
                DebugLog.add("engine error: " + e);
                lastEngineFen = "";           // otherwise this position is never retried
                if (!destroyed && !searchAborted) {
                    panelStatus("Engine error — restarting engine");
                    restartEngine();
                }
            } finally {
                engineBusy = false;
            }
        });
    }

    /** Runs on the worker thread: draw the arrow for this answer if the position is still current. */
    private void showEngineResult(List<Pv> pvs, String fenSnap, BoardDetector.Board boardSnap,
                                  ChessRules.State stateSnap, String oppSnap, String label, boolean isFinal) {
        if (!fenSnap.equals(lastEngineFen)) return;                  // superseded
        // The position moved on while the engine was thinking (the bot answered):
        // never draw an arrow for a position that is no longer on the board.
        if (!userToMove() || !fenSnap.equals(ChessRules.toFen(tracked))) return;
        if (candidateGrid != null) { if (isFinal) lastEngineFen = ""; return; }   // screen changing: redo
        currentArrows = buildArrows(pvs, boardSnap);
        lastDisplayedArrowFen = fenSnap;
        arrowSig = null;          // new arrows -> new baseline for needsCleanFrame()
        OverlayService.pushArrows(currentArrows, boardBoundsOnScreen(
                lastKnownBoard != null ? lastKnownBoard : boardSnap));
        Pv best = pvs.get(0);
        DebugLog.add("engine " + label + ": " + best.uci + " " + (best.mate ? "mate" : "cp") + " " + best.cp);
        String evalStr = best.mate
                ? (best.cp > 0 ? "mate in " : "mated in ") + Math.abs(plyToMate(best.cp))
                : String.format("%+.2f", best.cp / 100.0);
        String san = "";
        ChessRules.Move bm = ChessRules.parseUci(stateSnap, best.uci);
        if (bm != null) san = ChessRules.san(stateSnap, bm) + "  ";
        int sign = best.mate ? (best.cp > 0 ? 1 : -1) : (best.cp > 30 ? 1 : (best.cp < -30 ? -1 : 0));
        FloatingPanel fp = OverlayService.panel();
        if (fp != null) fp.setResult(oppSnap, san.trim(), formatUci(best.uci), evalStr, sign);
        panelStatus((isFinal ? "Your turn · " : "Your turn · ") + label);
    }

    private void repushCurrentArrows(BoardDetector.Board board) {
        if (currentArrows == null || currentArrows.isEmpty()) return;
        OverlayService.pushArrows(currentArrows, boardBoundsOnScreen(board));
    }

    private List<ArrowOverlayView.Arrow> buildArrows(
            List<Pv> pvs, BoardDetector.Board board) {
        List<ArrowOverlayView.Arrow> out = new ArrayList<>();
        Side persp = classifier.bootstrapSide();
        float cellX = board.square * capToScreenX;
        float cellY = board.square * capToScreenY;
        float cellAvg = (cellX + cellY) * 0.5f;
        float ox = board.left * capToScreenX;
        float oy = board.top  * capToScreenY;
        // Single best move only (the 2nd / 3rd arrows were removed on purpose).
        for (int i = 0; i < Math.min(1, pvs.size()); i++) {
            String uci = pvs.get(i).uci;
            if (uci == null || uci.length() < 4) continue;
            int fx = uci.charAt(0) - 'a', fy = 8 - (uci.charAt(1) - '0');
            int tx = uci.charAt(2) - 'a', ty = 8 - (uci.charAt(3) - '0');
            if (persp == Side.BLACK) {
                fx = 7 - fx; fy = 7 - fy; tx = 7 - tx; ty = 7 - ty;
            }
            float sx = ox + (fx + 0.5f) * cellX, sy = oy + (fy + 0.5f) * cellY;
            float ex = ox + (tx + 0.5f) * cellX, ey = oy + (ty + 0.5f) * cellY;
            String lbl = "★ " + uci;
            float width = Math.max(8f, ARROW_WIDTHS[i] * Math.min(1.5f, cellAvg / 60f));
            out.add(new ArrowOverlayView.Arrow(sx, sy, ex, ey, ARROW_COLORS[i], width, lbl));
        }
        return out;
    }

    private char[][] repairWithMoveLogic(char[][] prev, char[][] curr) {
        if (prev == null || curr == null) return curr;
        char emptiedPiece = 0;
        int emptiedCount = 0, filledCount = 0;
        int[] filledPos = null;
        for (int r = 0; r < 8; r++) {
            for (int f = 0; f < 8; f++) {
                char p = prev[r][f] == 0 ? '.' : prev[r][f];
                char c = curr[r][f] == 0 ? '.' : curr[r][f];
                if (p == c) continue;
                if (p != '.' && c == '.') {
                    if (emptiedCount == 0) emptiedPiece = p;
                    emptiedCount++;
                } else if (p == '.' && c != '.') {
                    filledCount++;
                    filledPos = new int[]{r, f};
                }
            }
        }
        if (emptiedCount == 1 && filledCount == 1 && filledPos != null) {
            char arrived = curr[filledPos[0]][filledPos[1]];
            if (Character.isUpperCase(arrived) == Character.isUpperCase(emptiedPiece)
                    && arrived != emptiedPiece) {
                boolean isPromotion = Character.toLowerCase(emptiedPiece) == 'p'
                        && (filledPos[0] == 0 || filledPos[0] == 7);
                if (!isPromotion) {
                    curr[filledPos[0]][filledPos[1]] = emptiedPiece;
                }
            }
        }
        return curr;
    }

    private boolean gridsEqual(char[][] a, char[][] b) {
        if (a == null || b == null) return false;
        for (int r = 0; r < 8; r++) if (!Arrays.equals(a[r], b[r])) return false;
        return true;
    }

    private int plyToMate(int cp) { return cp > 0 ? 100000 - cp : -(100000 + cp); }

    private String formatUci(String uci) {
        if (uci == null || uci.length() < 4) return uci == null ? "?" : uci;
        return uci.substring(0, 2) + "→" + uci.substring(2, 4)
                + (uci.length() > 4 ? "=" + Character.toUpperCase(uci.charAt(4)) : "");
    }

    private Rect boardBoundsOnScreen(BoardDetector.Board board) {
        return new Rect(
                Math.round(board.left * capToScreenX),
                Math.round(board.top  * capToScreenY),
                Math.round((board.left + board.side) * capToScreenX),
                Math.round((board.top  + board.side) * capToScreenY));
    }

    private void panelStatus(String s) {
        DebugLog.add("status: " + s);
        FloatingPanel p = OverlayService.panel();
        if (p != null) p.setStatus(s);
    }

    private void panelClearResult() {
        FloatingPanel p = OverlayService.panel();
        if (p != null) p.clearResult();
    }

    private void setupVirtualDisplay() {
        DisplayMetrics dm = new DisplayMetrics();
        ((WindowManager) getSystemService(WINDOW_SERVICE))
                .getDefaultDisplay().getRealMetrics(dm);
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;

        float maxEdge = Math.max(screenW, screenH);
        float scale = Math.min(1f, CAPTURE_MAX_EDGE / maxEdge);
        captureW = Math.round(screenW * scale);
        captureH = Math.round(screenH * scale);
        density  = dm.densityDpi;
        capToScreenX = (float) screenW / captureW;
        capToScreenY = (float) screenH / captureH;

        Log.i(TAG, "screen=" + screenW + "x" + screenH
                + " capture=" + captureW + "x" + captureH);

        reader = ImageReader.newInstance(captureW, captureH, PixelFormat.RGBA_8888, 4);
        virtualDisplay = projection.createVirtualDisplay(
                "OpenChepsVD", captureW, captureH, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.getSurface(), null, worker);
    }

    private Bitmap imageToBitmap(Image image) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer buf = plane.getBuffer();
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        int w = image.getWidth();
        int h = image.getHeight();
        int rowPadding = rowStride - pixelStride * w;
        int bitmapW = w + rowPadding / pixelStride;

        // Temporary stride-sized buffer (reused)
        Bitmap raw;
        if (reusableBmp != null
                && !reusableBmp.isRecycled()
                && reusableBmp.getWidth() == bitmapW
                && reusableBmp.getHeight() == h) {
            raw = reusableBmp;
        } else {
            if (reusableBmp != null && !reusableBmp.isRecycled()) reusableBmp.recycle();
            raw = Bitmap.createBitmap(bitmapW, h, Bitmap.Config.ARGB_8888);
            reusableBmp = raw;
        }
        buf.rewind();
        raw.copyPixelsFromBuffer(buf);

        // Always return a tight w×h copy so sampleOnce can safely recycle it
        if (bitmapW == w) {
            return raw.copy(Bitmap.Config.ARGB_8888, false);
        }
        return Bitmap.createBitmap(raw, 0, 0, w, h);
    }

    private void startInForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, getString(R.string.notif_channel),
                    NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Intent stopIntent = new Intent(this, ScreenCaptureService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.notif_title))
                .setContentText(getString(R.string.notif_text))
                .setSmallIcon(R.mipmap.ic_launcher)
                .setOngoing(true)
                .addAction(0, "Stop", stopPi)
                .build();

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(7, n);
        }
        startService(new Intent(this, com.opencheps.overlay.OverlayService.class));
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW) DebugLog.add("service: onTrimMemory level " + level);
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        DebugLog.add("service: onTaskRemoved (app swiped away from recents)");
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        DebugLog.add("ScreenCaptureService.onDestroy (" + stopReason + ")");
        destroyed = true;
        if (worker != null) worker.removeCallbacksAndMessages(null);
        if (engineHandler != null) engineHandler.removeCallbacksAndMessages(null);
        try { if (engine != null) engine.stop(); } catch (Exception ignored) {}
        if (virtualDisplay != null) virtualDisplay.release();
        if (reader != null) reader.close();
        if (projection != null) projection.stop();
        if (workerThread != null) workerThread.quitSafely();
        if (engineThread != null) engineThread.quitSafely();
        if (reusableBmp != null && !reusableBmp.isRecycled()) {
            reusableBmp.recycle();
            reusableBmp = null;
        }
        stopService(new Intent(this, com.opencheps.overlay.OverlayService.class));
        super.onDestroy();
    }
}
