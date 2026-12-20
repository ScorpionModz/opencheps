import android.graphics.Bitmap;
import com.opencheps.engine.CarballoEngine;
import com.opencheps.engine.Pv;
import com.opencheps.util.Side;
import com.opencheps.vision.*;

import java.awt.Rectangle;
import java.util.*;

/**
 * The situations that made it fail mid-game, on the real theme at the real capture size:
 * misreads that persist, a popup covering part of the board, pressing Recalibrate in the middle of a game.
 * (The decision flow below mirrors ScreenCaptureService.analyseFrame; the pieces it calls are the real ones.)
 *   java -Djava.awt.headless=true -cp ... MidGameCheck tools/sample/checkmate_start.png
 */
public class MidGameCheck {
    static int fails = 0;
    static void check(String n, boolean ok, String x) { if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + n + (x.isEmpty() ? "" : "  [" + x + "]")); }
    static final String START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";
    static final Random rnd = new Random(21);

    /** Same as the service: candidate / noise / explain / resync, on the real classifier. */
    static class Mirror {
        final PieceClassifier pc; final boolean wb; BoardDetector.Board board;
        ChessRules.State tracked; TypeTrust trust = TypeTrust.allVerified(); char[] cand; int repeats; boolean force;
        int popupAdoptions;                 // times it adopted a board with holes (must stay 0)
        Mirror(PieceClassifier pc, boolean wb, BoardDetector.Board b) { this.pc = pc; this.wb = wb; this.board = b; }

        boolean[] mask() { return trust == null ? null : trust.screenMask(wb); }
        char[] fixedNoise;                  // the same misreads on every frame of a ply (a static screen reads the same twice)
        String frame(Bitmap bmp, Integer noiseK) {
            BoardDetector.Board nb = BoardDetector.locate(bmp, board); if (nb != null) board = nb;
            if (force) {
                char[][] fresh = pc.classifyBoardConstrained(bmp, board);
                Side m = pc.lastMoveMover(bmp, board, fresh);
                Resync.Result r = Resync.resolve(ChessRules.fromGrid(fresh, wb), tracked, m == null ? null : m == Side.WHITE);
                if (r == null) return "unreadable";
                trust = TypeTrust.afterResync(tracked, trust, r.state); tracked = r.state; force = false; cand = null; repeats = 0;
                pc.commitConfirmed(ChessRules.toGrid(tracked.b, wb), bmp, board, mask());
                return "resynced";
            }
            char[][] grid = pc.classifyBoard(bmp, board);
            char[] wp = ChessRules.fromGrid(grid, wb);
            if (noiseK != null && noiseK > 0) { if (fixedNoise == null) fixedNoise = new char[0]; wp = applyNoise(wp, noiseK); }
            if (tracked != null && Arrays.equals(wp, tracked.b)) { cand = null; repeats = 0; pc.commitConfirmed(ChessRules.toGrid(tracked.b, wb), bmp, board, mask()); return "ok"; }
            if (tracked != null) {
                int soft = ChessRules.softDifferences(tracked.b, wp);
                if (soft > 0 && soft <= 4) {
                    int[] fix = trust.correctable(tracked.b, wp);
                    if (fix.length == 0) { cand = null; repeats = 0; pc.commitConfirmed(ChessRules.toGrid(tracked.b, wb), bmp, board, mask()); return "noise"; }
                    // a type that was only READ from the screen may be corrected - once enough identical frames agree
                    if (!Arrays.equals(wp, cand)) { cand = wp.clone(); repeats = 1; return "saw change"; }
                    repeats++;
                    if (repeats < trust.framesNeeded(fix)) return "saw change";
                    char[] fixedB = tracked.b.clone(); for (int sq : fix) fixedB[sq] = wp[sq];
                    ChessRules.State ns = new ChessRules.State(fixedB, tracked.whiteToMove, tracked.wK, tracked.wQ, tracked.bK, tracked.bQ, tracked.ep);
                    if (!ChessRules.isLegalPosition(ns)) ns = ChessRules.withTurn(ns, !ns.whiteToMove);      // our idea of whose turn it is was a guess
                    if (FenBuilder.validate(ChessRules.toGrid(fixedB, true)).ok && ChessRules.isLegalPosition(ns)) {
                        tracked = ns; trust = trust.adopted(fix); cand = null; repeats = 0;
                        pc.commitConfirmed(ChessRules.toGrid(tracked.b, wb), bmp, board, mask());
                        return "types corrected";
                    }
                    cand = null; repeats = 0; return "noise";
                }
            }
            if (!Arrays.equals(wp, cand)) { cand = wp.clone(); repeats = 1; return "saw change"; }
            repeats++;
            if (tracked != null) {
                ChessRules.Explained x = ChessRules.explainEither(tracked, wp, 3, 2);
                if (x != null) { trust = trust.afterMoves(x); tracked = x.end; cand = null; repeats = 0; pc.commitConfirmed(ChessRules.toGrid(tracked.b, wb), bmp, board, mask()); return "followed"; }
            }
            if (repeats >= 3) {
                // read it from scratch with the one-king rule first; the cached read is the fallback
                Resync.Result r = null;
                char[][] fr = pc.classifyBoardConstrained(bmp, board);
                if (fr != null) { Side m2 = pc.lastMoveMover(bmp, board, fr); r = Resync.resolve(ChessRules.fromGrid(fr, wb), tracked, m2 == null ? null : m2 == Side.WHITE); }
                if (r == null) { Side m = pc.lastMoveMover(bmp, board, grid); r = Resync.resolve(wp, tracked, m == null ? null : m == Side.WHITE); }
                if (r == null) return "unreadable";
                trust = TypeTrust.afterResync(tracked, trust, r.state); tracked = r.state; cand = null; repeats = 0;
                pc.commitConfirmed(ChessRules.toGrid(tracked.b, wb), bmp, board, mask());
                return "resynced";
            }
            return "unclear";
        }
    }

    static final Map<String,int[]> noiseSquares = new HashMap<>();
    static int noiseSeed = 0;
    static char[] applyNoise(char[] wp, int k) {
        // choose the squares/types from the placement itself so the same input gives the same misreads
        Random r = new Random(Arrays.hashCode(wp) * 31L + noiseSeed + k);
        return ResyncCheckSupport.soften(wp, k, r);
    }

    static class ResyncCheckSupport {
        static char[] soften(char[] p, int k, Random r) {
            char[] q = p.clone(); List<Integer> occ = new ArrayList<>();
            for (int i = 0; i < 64; i++) if (q[i] != '.' && Character.toLowerCase(q[i]) != 'k') occ.add(i);
            Collections.shuffle(occ, r);
            for (int j = 0; j < k && j < occ.size(); j++) { int i = occ.get(j); boolean w = Character.isUpperCase(q[i]); char[] kinds = "pnbrq".toCharArray(); char n;
                do { n = kinds[r.nextInt(kinds.length)]; } while (n == Character.toLowerCase(q[i])); q[i] = w ? Character.toUpperCase(n) : n; }
            return q;
        }
    }

    static Bitmap shot(RealTheme th, char[] b, boolean wb, ChessRules.Move last, Rectangle popup) {
        Set<Integer> hl = new HashSet<>();
        if (last != null) for (int sq : new int[]{last.from, last.to}) { int r = sq / 8, f = sq % 8; hl.add((wb ? r : 7 - r) * 8 + (wb ? f : 7 - f)); }
        return new Bitmap(RealTheme.capture(th.render(b, wb, hl, 0xF5F56A, popup)));
    }

    /** scenario flags */
    static int[] play(RealTheme th, CarballoEngine eng, int game, boolean noise, boolean popups, boolean recal) throws Exception {
        boolean wb = game % 2 == 0;
        char[] start = ChessRules.parseFen(START).b;
        Bitmap first = shot(th, start, wb, null, null);
        BoardDetector.Board board = BoardDetector.locate(first);
        PieceClassifier pc = new PieceClassifier();
        if (board == null || !pc.tryBootstrap(first, board)) return new int[]{0, 0, 0, 1};
        Mirror mir = new Mirror(pc, wb, board);
        mir.tracked = pc.bootstrapState(); mir.trust = TypeTrust.allVerified();
        ChessRules.State truth = ChessRules.parseFen(START); List<String> hist = new ArrayList<>();
        int plies = 0, rightAtEnd = 0, unreadableFrames = 0;
        for (int ply = 0; ply < 70; ply++) {
            List<ChessRules.Move> legal = ChessRules.legalMoves(truth); if (legal.isEmpty()) break;
            ChessRules.Move m;
            if (rnd.nextInt(4) == 0 || ply < 4) m = legal.get(rnd.nextInt(legal.size()));
            else { List<Pv> p = eng.topMoves(START, hist, 25, 1); m = p.isEmpty() ? legal.get(0) : ChessRules.parseUci(truth, p.get(0).uci); }
            hist.add(ChessRules.uci(m)); truth = ChessRules.apply(truth, m); plies++;

            boolean doNoise = noise && rnd.nextInt(100) < 35, doPopup = popups && rnd.nextInt(100) < 30, doRecal = recal && rnd.nextInt(100) < 12;
            Bitmap clean = shot(th, truth.b, wb, m, null);
            if (doPopup) {                                  // a box over a 3x2 block of squares, for a few frames
                int c0 = rnd.nextInt(6), r0 = rnd.nextInt(7);
                Rectangle box = new Rectangle(RealTheme.L + c0 * RealTheme.C, RealTheme.T + r0 * RealTheme.C, 3 * RealTheme.C, 2 * RealTheme.C);
                Bitmap covered = shot(th, truth.b, wb, m, box);
                for (int k = 0; k < 4; k++) { String st = mir.frame(covered, null); if (st.equals("unreadable")) unreadableFrames++; }
            }
            if (doRecal) { mir.tracked = null; mir.trust = null; mir.cand = null; mir.force = true; }       // the Recalibrate button
            int noiseK = doNoise ? 1 + rnd.nextInt(3) : 0;
            noiseSeed = rnd.nextInt(1000);
            StringBuilder seq = new StringBuilder();
            for (int k = 0; k < 9; k++) {
                String st = mir.frame(clean, noiseK > 0 && k < 3 ? noiseK : null);        // the same misreads for 3 frames, then clean
                seq.append(st).append(" | ");
                if (st.equals("unreadable")) unreadableFrames++;
            }
            if (Boolean.getBoolean("verbose") && mir.tracked != null && !Arrays.equals(mir.tracked.b, truth.b)) {
                StringBuilder d = new StringBuilder();
                for (int i = 0; i < 64; i++) if (mir.tracked.b[i] != truth.b[i]) d.append(ChessRules.squareName(i)).append(":true=").append(truth.b[i]).append(",tracked=").append(mir.tracked.b[i]).append(" ");
                System.out.println("  WRONG ply " + ply + " move " + ChessRules.uci(m) + " noiseK=" + noiseK + " popup=" + doPopup + " recal=" + doRecal + "\n     frames: " + seq + "\n     diff: " + d);
            }
            if (mir.tracked != null && Arrays.equals(mir.tracked.b, truth.b)) rightAtEnd++;
        }
        return new int[]{plies, rightAtEnd, unreadableFrames, 0};
    }

    public static void main(String[] a) throws Exception {
        RealTheme th = new RealTheme(a.length > 0 ? a[0] : "tools/sample/checkmate_start.png");
        CarballoEngine eng = new CarballoEngine(8);
        Object[][] scen = {
            {"plain play", false, false, false, 2},
            {"misreads that persist for several frames", true, false, false, 2},
            {"a popup covering 6 squares for several frames", false, true, false, 3},
            {"Recalibrate pressed in the middle of the game", false, false, true, 2},
            {"all of them mixed", true, true, true, 3},
        };
        for (Object[] sc : scen) {
            int plies = 0, right = 0, unread = 0, failedCal = 0;
            for (int g = 0; g < (Integer) sc[4]; g++) {
                int[] r = play(th, eng, g, (Boolean) sc[1], (Boolean) sc[2], (Boolean) sc[3]);
                plies += r[0]; right += r[1]; unread += r[2]; failedCal += r[3];
            }
            check(sc[0] + ": the tracker is right after " + plies + " plies", failedCal == 0 && right >= plies * 0.985, right + "/" + plies + "  (unreadable frames: " + unread + ")");
        }
        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
