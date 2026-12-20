package com.opencheps.vision;

import android.graphics.Bitmap;
import android.util.Log;

import com.opencheps.util.Side;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class PieceClassifier {

    private static final String TAG = "OC/Classifier";

    // ------------------------------------------------------------------------------
    // Known calibration positions
    //
    // v0.4: the old code only accepted the pure starting position. That can never
    // work when you play BLACK against a bot / opponent that has already made its
    // first move, or when you press Start one move too late. We now accept
    //   * the starting position                                  (1 hypothesis)
    //   * start + one White move                                 (20)
    //   * start + one White move + one Black reply               (400)
    // and pick the one whose piece-occupancy pattern matches the screen. Piece
    // identities for the templates come from that hypothesis.
    // ------------------------------------------------------------------------------
    private static final String START =
            "rnbqkbnr" + "pppppppp" + "........" + "........" +
            "........" + "........" + "PPPPPPPP" + "RNBQKBNR";   // White at the bottom

    private static final class Hyp {
        final char[] cells;     // white-POV, index = row*8+file, row 0 = rank 8
        final Side stm;
        final int plies;
        Hyp(char[] c, Side s, int p) { cells = c; stm = s; plies = p; }
    }

    private static final List<Hyp> HYPS = buildHypotheses();

    private static List<Hyp> buildHypotheses() {
        List<Hyp> out = new ArrayList<>();
        char[] start = START.toCharArray();
        out.add(new Hyp(start, Side.WHITE, 0));
        for (char[] w : firstMoves(start, true)) {
            out.add(new Hyp(w, Side.BLACK, 1));
            for (char[] b : firstMoves(w, false)) out.add(new Hyp(b, Side.WHITE, 2));
        }
        return out;
    }

    /** All pawn pushes (1 or 2 squares) and knight developing moves of one side. */
    private static List<char[]> firstMoves(char[] pos, boolean white) {
        List<char[]> res = new ArrayList<>();
        char pawn = white ? 'P' : 'p', knight = white ? 'N' : 'n';
        int pawnRow = white ? 6 : 1, dir = white ? -1 : 1;
        for (int f = 0; f < 8; f++) {
            for (int step = 1; step <= 2; step++) {
                char[] n = pos.clone();
                n[pawnRow * 8 + f] = '.';
                n[(pawnRow + dir * step) * 8 + f] = pawn;
                res.add(n);
            }
        }
        int knightRow = white ? 7 : 0;
        int[][] kn = { {1, -1}, {1, 1}, {6, -1}, {6, 1} };   // {file, +-1 file}, 2 rows forward
        for (int[] k : kn) {
            char[] n = pos.clone();
            n[knightRow * 8 + k[0]] = '.';
            n[(knightRow + dir * 2) * 8 + (k[0] + k[1])] = knight;
            res.add(n);
        }
        return res;
    }

    private SquareSampler.Sample[] templates;
    private SquareSampler.Sample[] previousFrame;
    private char[] previousLabels;
    private char[] labels;
    private float pieceColorThreshold;
    private float frameChangeThreshold;
    private final float[] whiteLum = new float[2];   // [parity] 0 = light square, 1 = dark
    private final float[] blackLum = new float[2];
    private boolean trained;
    /** Something was learned since the last save: the service writes the calibration out again. */
    private boolean dirty;
    private Side bootstrapSide;
    private Side bootstrapStm = Side.WHITE;
    private char[][] bootstrapGrid;
    private String bootstrapFailure = "";
    private ChessRules.State bootstrapState;
    // background colour of an EMPTY light / dark square, to spot the last-move highlight
    private final float[][] bgRef = new float[2][3];
    private float highlightThreshold = 0.12f;
    private boolean bgReady;
    /** Background luminance of every square in the calibration frame (corner patches). */
    private final float[] tmplBg = new float[64];
    /** Average (piece luminance - its square's background) of white / black pieces at calibration. */
    private float whiteRel = 0.3f, blackRel = -0.3f;
    /**
     * Templates learned DURING the game: the first time a piece kind is confirmed (by the move
     * tracker) on a square colour it had no template for (the king / queen after they cross
     * to the other colour, or any kind after a mid-game start).
     */
    private final List<float[]> exFeat = new ArrayList<>();
    private final List<Character> exLabel = new ArrayList<>();
    private final List<Float> exBg = new ArrayList<>();
    private final List<Integer> exParity = new ArrayList<>();
    // typeHasSame[colour 0=white 1=black][parity][pieceType]: is there a template of that kind?
    private final boolean[][][] typeHasSame = new boolean[2][2][6];
    /**
     * Kinds that only have a SYNTHETIC template on a square colour (see synthesizeMissing): the real
     * one is learned as soon as the move tracker confirms that kind there, and replaces it.
     */
    private final boolean[][][] typeHasSynth = new boolean[2][2][6];
    private final List<Boolean> exSynth = new ArrayList<>();

    public boolean isTrained() { return trained; }
    public Side bootstrapSide() { return bootstrapSide; }
    /** Whose turn it is in the position that was used for calibration. */
    public Side bootstrapStm() { return bootstrapStm; }
    /** The calibration position as seen on screen (row 0 = top row of the screen). */
    public char[][] bootstrapGrid() { return bootstrapGrid; }
    /** Why the last tryBootstrap() said no (for the status line). */
    public String bootstrapFailure() { return bootstrapFailure; }
    public float frameChangeThreshold() { return frameChangeThreshold; }
    /** The calibration position with side to move, castling rights and en passant (White POV). */
    public ChessRules.State bootstrapState() { return bootstrapState; }

    /** Calibrate from the starting position (or after one / two opening moves). */
    public synchronized boolean tryBootstrap(Bitmap bmp, BoardDetector.Board board) {
        return bootstrapImpl(bmp, board, HYPS, 32, null, null);
    }

    /**
     * Calibrate from a position the user typed / pasted (any point in a game). The screen
     * must show exactly that position, in either orientation.
     */
    public synchronized boolean tryBootstrapFromPosition(Bitmap bmp, BoardDetector.Board board,
                                                         ChessRules.State pos, Side bottomHint) {
        int n = 0;
        for (char c : pos.b) if (c != '.') n++;
        if (n < 2 || n > 62) { bootstrapFailure = "position has " + n + " pieces?"; return false; }
        List<Hyp> one = new ArrayList<>();
        one.add(new Hyp(pos.b.clone(), pos.whiteToMove ? Side.WHITE : Side.BLACK, -1));
        return bootstrapImpl(bmp, board, one, n, bottomHint, pos);
    }

    private boolean bootstrapImpl(Bitmap bmp, BoardDetector.Board board, List<Hyp> hyps,
                                  int pieceCount, Side bottomHint, ChessRules.State exact) {
        if (board == null) return false;
        SquareSampler.Sample[] samples = sampleAll(bmp, board);
        if (samples == null) return false;

        // 1) occupancy = the busiest squares (a known position has exactly pieceCount pieces)
        //
        // Flat 2D themes (e.g. Checkmate) have weaker edges than 3D pieces, so the old
        // 1.6x gap between the weakest "piece" and strongest "empty" rejected valid boards.
        // We now:
        //   a) score squares by edge + contrast vs board median (pieces stand out either way)
        //   b) accept a softer gap (1.20x), or the largest relative gap near the cut
        //   c) for the classic 32-piece start, prefer the outer ranks pattern if ranked cut is weak
        Integer[] order = new Integer[64];
        for (int i = 0; i < 64; i++) order[i] = i;
        final SquareSampler.Sample[] sm = samples;
        float[] occScore = new float[64];
        float medLum = 0;
        for (int i = 0; i < 64; i++) medLum += sm[i].meanLum;
        medLum /= 64f;
        for (int i = 0; i < 64; i++) {
            // Contrast vs board median helps flat pieces that have low edge energy
            float contrast = Math.abs(sm[i].meanLum - medLum);
            occScore[i] = sm[i].edgeEnergy + 0.35f * contrast;
        }
        Arrays.sort(order, (a, b) -> Float.compare(occScore[b], occScore[a]));
        float eLast = occScore[order[pieceCount - 1]];   // weakest "piece"
        float eNext = occScore[order[pieceCount]];       // strongest "empty"

        // Soft gap, or largest relative gap within ±4 of the expected cut
        float gapRatio = eNext > 1e-6f ? eLast / eNext : 99f;
        int cut = pieceCount;
        float bestGap = gapRatio;
        for (int k = Math.max(pieceCount - 4, 8); k <= Math.min(pieceCount + 4, 56); k++) {
            float hi = occScore[order[k - 1]];
            float lo = occScore[order[k]];
            float r = lo > 1e-6f ? hi / lo : 99f;
            if (r > bestGap) { bestGap = r; cut = k; }
        }
        boolean gapOk = bestGap >= 1.20f || (eLast > eNext + 0.015f);

        boolean[] occ = new boolean[64];
        if (gapOk) {
            for (int i = 0; i < pieceCount; i++) occ[order[i]] = true;
        } else if (pieceCount == 32) {
            // Fallback for start position: outer two ranks are always occupied (both orientations)
            Log.i(TAG, "bootstrap soft-fallback outer ranks: eLast=" + eLast + " eNext=" + eNext
                    + " gap=" + bestGap);
            for (int r : new int[]{0, 1, 6, 7})
                for (int f = 0; f < 8; f++) occ[r * 8 + f] = true;
            // Require those ranks to look busier than the middle on average
            float outer = 0, mid = 0; int no = 0, nm = 0;
            for (int i = 0; i < 64; i++) {
                int r = i / 8;
                if (r <= 1 || r >= 6) { outer += occScore[i]; no++; }
                else { mid += occScore[i]; nm++; }
            }
            outer /= Math.max(1, no); mid /= Math.max(1, nm);
            if (outer < mid * 1.05f + 0.005f) {
                bootstrapFailure = String.format(
                        "can't find %d pieces · eLast=%.3f gap=%.2f (cover/theme?)",
                        pieceCount, eLast, bestGap);
                Log.i(TAG, "bootstrap reject: outer=" + outer + " mid=" + mid
                        + " eLast=" + eLast + " eNext=" + eNext + " gap=" + bestGap);
                return false;
            }
        } else {
            bootstrapFailure = String.format(
                    "can't find %d pieces · eLast=%.3f gap=%.2f (cover/theme?)",
                    pieceCount, eLast, bestGap);
            Log.i(TAG, "bootstrap reject: eLast=" + eLast + " eNext=" + eNext + " gap=" + bestGap);
            return false;
        }

        // 2) which known position / orientation has exactly this occupancy?
        int bestHyp = -1; boolean bestFlipped = false; int found = 0;
        float topAvg = 0, botAvg = 0;
        for (int f = 0; f < 8; f++) {
            for (int r : new int[]{0, 1}) topAvg += samples[r * 8 + f].meanLum;
            for (int r : new int[]{6, 7}) botAvg += samples[r * 8 + f].meanLum;
        }
        boolean preferWhiteBottom = bottomHint != null ? bottomHint == Side.WHITE : botAvg > topAvg;
        for (int h = 0; h < hyps.size(); h++) {
            for (int flip = 0; flip < 2; flip++) {
                if (matchesOccupancy(hyps.get(h).cells, flip == 1, occ)) {
                    found++;
                    boolean whiteBottom = flip == 0;
                    // if both orientations fit (symmetric positions) use the preferred one
                    if (bestHyp < 0 || whiteBottom == preferWhiteBottom) {
                        bestHyp = h; bestFlipped = flip == 1;
                    }
                }
            }
        }
        if (bestHyp < 0) {
            bootstrapFailure = exact != null
                    ? "screen doesn't match the position you entered"
                    : "need the start position (or after the 1st move)";
            Log.i(TAG, "bootstrap reject: occupancy matches no known position");
            return false;
        }

        Hyp hyp = hyps.get(bestHyp);
        char[] map = new char[64];
        for (int r = 0; r < 8; r++) for (int f = 0; f < 8; f++) {
            map[r * 8 + f] = bestFlipped ? hyp.cells[(7 - r) * 8 + (7 - f)] : hyp.cells[r * 8 + f];
        }

        float maxEmpty = 0, minOcc = Float.MAX_VALUE;
        for (int i = 0; i < 64; i++) {
            float e = samples[i].edgeEnergy;
            if (map[i] == '.') maxEmpty = Math.max(maxEmpty, e);
            else               minOcc = Math.min(minOcc, e);
        }
        pieceColorThreshold = (maxEmpty + minOcc) * 0.5f;

        templates = samples;
        labels = map;
        bootstrapSide = bestFlipped ? Side.BLACK : Side.WHITE;
        bootstrapStm = hyp.stm;
        bootstrapGrid = new char[8][8];
        for (int i = 0; i < 64; i++) bootstrapGrid[i / 8][i % 8] = map[i];

        // 3) per-square-colour brightness of white / black pieces (a white piece on a
        //    dark square is not as bright as one on a light square)
        float[] ws = new float[2], bs = new float[2];
        int[] wn = new int[2], bn = new int[2];
        float wAll = 0, bAll = 0; int wAllN = 0, bAllN = 0;
        for (int i = 0; i < 64; i++) {
            char c = labels[i];
            if (c == '.') continue;
            int p = parity(i);
            float lum = samples[i].meanLum;
            if (Character.isUpperCase(c)) { ws[p] += lum; wn[p]++; wAll += lum; wAllN++; }
            else                          { bs[p] += lum; bn[p]++; bAll += lum; bAllN++; }
        }
        for (int p = 0; p < 2; p++) {
            whiteLum[p] = wn[p] > 0 ? ws[p] / wn[p] : (wAllN > 0 ? wAll / wAllN : 0.7f);
            blackLum[p] = bn[p] > 0 ? bs[p] / bn[p] : (bAllN > 0 ? bAll / bAllN : 0.3f);
        }

        // castling rights / en passant of the calibration position (exact when typed in)
        if (exact != null) {
            bootstrapState = exact;
        } else {
            boolean[] cr = ChessRules.guessCastling(hyp.cells);
            bootstrapState = new ChessRules.State(hyp.cells.clone(), hyp.stm == Side.WHITE,
                    cr[0], cr[1], cr[2], cr[3], -1);
        }

        // which piece kinds have a template on which square colour (see classifyOne)
        for (boolean[][] a2 : typeHasSame) for (boolean[] a1 : a2) Arrays.fill(a1, false);
        for (int i = 0; i < 64; i++) {
            char c = labels[i];
            if (c == '.') continue;
            int t = "pnbrqk".indexOf(Character.toLowerCase(c));
            if (t >= 0) typeHasSame[Character.isUpperCase(c) ? 0 : 1][parity(i)][t] = true;
        }

        // background colour of empty light / dark squares (for the last-move highlight cue)
        calibrateBackground(bmp, board);
        calibrateRelative(bmp, board, samples);
        exFeat.clear(); exLabel.clear(); exBg.clear(); exParity.clear(); exSynth.clear();
        for (boolean[][] a2 : typeHasSynth) for (boolean[] a1 : a2) Arrays.fill(a1, false);
        synthesizeMissing();

        previousFrame = samples;
        previousLabels = labels.clone();

        // 4) "has this square changed since the last frame" threshold. Robust: the
        //    MEDIAN pair distance of same-colour empty squares, so a yellow last-move
        //    highlight on one empty square cannot inflate it and hide real moves.
        List<Float> dists = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            if (labels[i] != '.') continue;
            for (int j = i + 1; j < 64; j++) {
                if (labels[j] != '.' || parity(i) != parity(j)) continue;
                dists.add(SquareSampler.lumDistance(samples[i].feature, samples[j].feature));
            }
        }
        float noise = 0;
        if (!dists.isEmpty()) {
            java.util.Collections.sort(dists);
            noise = dists.get(dists.size() / 2);
        }
        frameChangeThreshold = Math.max(0.3f, noise * 3f + 0.1f);

        trained = true;
        dirty = true;
        bootstrapFailure = "";
        Log.i(TAG, "BOOTSTRAPPED side=" + bootstrapSide + " plies=" + hyp.plies + " fromFen=" + (exact != null)
                + " stm=" + hyp.stm + " ambiguous=" + (found > 1)
                + " thr=" + pieceColorThreshold + " frameChangeThr=" + frameChangeThreshold);
        return true;
    }

    private float[][] sampleCorners(Bitmap bmp, BoardDetector.Board board) {
        float[][] c = new float[64][];
        for (int r = 0; r < 8; r++) {
            for (int f = 0; f < 8; f++) {
                c[r * 8 + f] = SquareSampler.cornerColor(bmp,
                        board.left + f * board.square, board.top + r * board.square, board.square);
            }
        }
        return c;
    }

    private static float lum(float[] rgb) { return 0.299f * rgb[0] + 0.587f * rgb[1] + 0.114f * rgb[2]; }

    /**
     * Learn how bright pieces are RELATIVE to their own square's background. That stays true
     * when the background changes (last-move highlight), which absolute brightness does not.
     */
    private void calibrateRelative(Bitmap bmp, BoardDetector.Board board, SquareSampler.Sample[] samples) {
        float[][] corners = sampleCorners(bmp, board);
        float ws = 0, bs = 0; int wn = 0, bn = 0;
        for (int i = 0; i < 64; i++) {
            tmplBg[i] = lum(corners[i]);
            char c = labels[i];
            if (c == '.') continue;
            float rel = samples[i].meanLum - tmplBg[i];
            if (Character.isUpperCase(c)) { ws += rel; wn++; } else { bs += rel; bn++; }
        }
        whiteRel = wn > 0 ? ws / wn : 0.3f;
        blackRel = bn > 0 ? bs / bn : -0.3f;
    }

    /** Squared distance between two squares' features after removing the background difference. */
    private static float shiftedDistance(float[] a, float[] b, float shift) {
        float sum = 0;
        int n = Math.min(a.length, b.length);
        for (int i = 0; i < n; i++) {
            float d = a[i] - b[i] - shift;
            sum += d * d;
        }
        return sum;
    }

    private static float median(List<Float> v) {
        java.util.Collections.sort(v);
        return v.get(v.size() / 2);
    }

    private static float rgbDist(float[] a, float[] b) {
        float dr = a[0] - b[0], dg = a[1] - b[1], db = a[2] - b[2];
        return (float) Math.sqrt(dr * dr + dg * dg + db * db);
    }

    private void calibrateBackground(Bitmap bmp, BoardDetector.Board board) {
        bgReady = false;
        float[][] corners = sampleCorners(bmp, board);
        for (int p = 0; p < 2; p++) {
            List<Float> r = new ArrayList<>(), g = new ArrayList<>(), b = new ArrayList<>();
            for (int i = 0; i < 64; i++) {
                if (labels[i] != '.' || parity(i) != p) continue;
                r.add(corners[i][0]); g.add(corners[i][1]); b.add(corners[i][2]);
            }
            if (r.size() < 4) return;                 // too few empty squares to learn from
            bgRef[p][0] = median(r); bgRef[p][1] = median(g); bgRef[p][2] = median(b);
        }
        List<Float> d = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            if (labels[i] == '.') d.add(rgbDist(corners[i], bgRef[parity(i)]));
        }
        float noise = d.isEmpty() ? 0f : median(d);   // median: a highlighted empty square can't inflate it
        highlightThreshold = Math.max(0.09f, noise * 4f + 0.04f);
        bgReady = true;
    }

    /**
     * Who made the LAST move, read from the move highlight most chess apps draw on the
     * "from" and "to" squares: exactly two squares with a different background colour, one
     * empty (where the piece left) and one holding the piece that moved. Returns that
     * piece's colour, or null when the screen shows no such pair (no highlight, a piece
     * selected, castling, ...). Only a hint: never used against what the move tracking knows.
     * @param grid the position on screen (row 0 = top), same orientation as the board
     */
    public synchronized Side lastMoveMover(Bitmap bmp, BoardDetector.Board board, char[][] grid) {
        if (!trained || !bgReady || grid == null || board.square < 8) return null;
        float[][] corners = sampleCorners(bmp, board);
        int hlCount = 0, emptyHl = 0, occupiedHl = 0;
        char moved = 0;
        for (int i = 0; i < 64; i++) {
            if (rgbDist(corners[i], bgRef[parity(i)]) <= highlightThreshold) continue;
            hlCount++;
            char c = grid[i / 8][i % 8];
            if (c == 0 || c == '.') emptyHl++; else { occupiedHl++; moved = c; }
            if (hlCount > 2) return null;
        }
        if (hlCount != 2 || emptyHl != 1 || occupiedHl != 1) return null;
        return Character.isUpperCase(moved) ? Side.WHITE : Side.BLACK;
    }

    private static boolean matchesOccupancy(char[] cells, boolean flipped, boolean[] occ) {
        for (int r = 0; r < 8; r++) for (int f = 0; f < 8; f++) {
            char c = flipped ? cells[(7 - r) * 8 + (7 - f)] : cells[r * 8 + f];
            if ((c != '.') != occ[r * 8 + f]) return false;
        }
        return true;
    }

    private static int parity(int idx) { return ((idx / 8) + (idx % 8)) & 1; }

    /**
     * Read the board again from scratch: ignores the "this square looks the same as in the last
     * confirmed frame" shortcut, so a label that was wrong and then kept for many frames is replaced.
     * Used when the tracker has lost the thread.
     */
    public synchronized char[][] classifyBoardFresh(Bitmap bmp, BoardDetector.Board board) {
        return classifyBoardImpl(bmp, board, false);
    }

    /**
     * A fresh read that also uses what is known for certain: each side has exactly ONE king. When a colour
     * ends up with no king (it was read as a rook / knight / ... because it stands on a square colour it
     * never stood on at the start) or two, the squares are re-decided by how well each fits a king.
     * Used when (re)synchronising, where there is no previous position to lean on.
     */
    public synchronized char[][] classifyBoardConstrained(Bitmap bmp, BoardDetector.Board board) {
        if (!trained) return null;
        SquareSampler.Sample[] samples = sampleAll(bmp, board);
        if (samples == null) return null;
        float[][] corners = bgReady ? sampleCorners(bmp, board) : null;
        char[][] grid = new char[8][8];
        float[][] cost = new float[64][];
        boolean[] white = new boolean[64];
        for (int r = 0; r < 8; r++) for (int f = 0; f < 8; f++) {
            int idx = r * 8 + f;
            float bg = Float.NaN; boolean hl = false;
            if (corners != null) { bg = lum(corners[idx]); hl = rgbDist(corners[idx], bgRef[parity(idx)]) > highlightThreshold; }
            float[] c = newCosts(); boolean[] w = new boolean[1];
            grid[r][f] = classifyDetailed(samples[idx], r, f, bg, hl, c, w);
            cost[idx] = c; white[idx] = w[0];
        }
        enforceOneKing(grid, cost, white, true);
        enforceOneKing(grid, cost, white, false);
        return grid;
    }

    private static void enforceOneKing(char[][] g, float[][] cost, boolean[] white, boolean whiteSide) {
        final char king = whiteSide ? 'K' : 'k';
        List<Integer> kings = new ArrayList<>(), mine = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            char c = g[i / 8][i % 8];
            if (c == '.' || c == 0) continue;
            if (Character.isUpperCase(c) != whiteSide) continue;
            mine.add(i);
            if (c == king) kings.add(i);
        }
        if (kings.size() == 1) return;
        if (kings.isEmpty()) {
            // the piece that regrets being a king the least
            int best = -1; float bestRegret = Float.MAX_VALUE;
            for (int i : mine) {
                float kc = cost[i][5];
                if (kc == Float.MAX_VALUE) continue;
                float min = Float.MAX_VALUE; for (int t = 0; t < 6; t++) min = Math.min(min, cost[i][t]);
                float regret = kc - min;
                if (regret < bestRegret) { bestRegret = regret; best = i; }
            }
            if (best >= 0) g[best / 8][best % 8] = king;
        } else {
            int keep = kings.get(0);
            for (int i : kings) if (cost[i][5] < cost[keep][5]) keep = i;
            for (int i : kings) {
                if (i == keep) continue;
                int bt = 0; float bc = Float.MAX_VALUE;
                for (int t = 0; t < 5; t++) if (cost[i][t] < bc) { bc = cost[i][t]; bt = t; }
                char ch = "pnbrq".charAt(bt);
                g[i / 8][i % 8] = whiteSide ? Character.toUpperCase(ch) : ch;
            }
        }
    }

    public synchronized char[][] classifyBoard(Bitmap bmp, BoardDetector.Board board) {
        return classifyBoardImpl(bmp, board, true);
    }

    private char[][] classifyBoardImpl(Bitmap bmp, BoardDetector.Board board, boolean useCache) {
        if (!trained) return null;
        SquareSampler.Sample[] samples = sampleAll(bmp, board);
        if (samples == null) return null;

        char[][] grid = new char[8][8];
        float[][] corners = bgReady ? sampleCorners(bmp, board) : null;
        for (int r = 0; r < 8; r++) {
            for (int f = 0; f < 8; f++) {
                int idx = r * 8 + f;
                if (useCache && previousFrame != null && previousLabels != null && previousFrame[idx] != null) {
                    float fd = SquareSampler.lumDistance(
                            samples[idx].feature, previousFrame[idx].feature);
                    if (fd < frameChangeThreshold) {
                        grid[r][f] = previousLabels[idx];
                        continue;
                    }
                }
                float bg = Float.NaN;
                boolean hl = false;
                if (corners != null) {
                    bg = lum(corners[idx]);
                    hl = rgbDist(corners[idx], bgRef[parity(idx)]) > highlightThreshold;
                }
                grid[r][f] = classifyOne(samples[idx], r, f, bg, hl);
            }
        }
        return grid;
    }

    public synchronized void commitConfirmed(char[][] grid, Bitmap bmp, BoardDetector.Board board) {
        commitConfirmed(grid, bmp, board, null);
    }

    /**
     * @param reread  (optional, indexed like the screen: row*8+file) squares whose piece TYPE is only a reading
     *                from the screen, not verified by the move logic. Their labels are NOT cached - the next frame
     *                reads them again from scratch - and nothing is learned from them. Without this a misread
     *                that the tracker adopted would be handed back as "confirmed" and could never be corrected.
     */
    public synchronized void commitConfirmed(char[][] grid, Bitmap bmp, BoardDetector.Board board, boolean[] reread) {
        if (!trained || grid == null) return;
        SquareSampler.Sample[] samples = sampleAll(bmp, board);
        if (samples == null) return;
        SquareSampler.Sample[] cached = samples.clone();
        if (reread != null) for (int i = 0; i < 64; i++) if (reread[i]) cached[i] = null;
        previousFrame = cached;
        if (previousLabels == null) previousLabels = new char[64];
        for (int r = 0; r < 8; r++) {
            for (int f = 0; f < 8; f++) {
                previousLabels[r * 8 + f] = grid[r][f] == 0 ? '.' : grid[r][f];
            }
        }
        learnMissingTemplates(grid, bmp, board, samples, reread);
    }

    /** grid is the tracker's TRUE position: learn kinds that have no template on this square colour yet. */
    private void learnMissingTemplates(char[][] grid, Bitmap bmp, BoardDetector.Board board,
                                       SquareSampler.Sample[] samples, boolean[] reread) {
        float[][] corners = null;
        for (int r = 0; r < 8; r++) {
            for (int f = 0; f < 8; f++) {
                char c = grid[r][f] == 0 ? '.' : grid[r][f];
                if (c == '.') continue;
                if (reread != null && reread[r * 8 + f]) continue;           // only a reading, not verified: never learn from it
                int t = "pnbrqk".indexOf(Character.toLowerCase(c));
                int col = Character.isUpperCase(c) ? 0 : 1;
                int par = (r + f) & 1;
                if (t < 0 || typeHasSame[col][par][t]) continue;
                if (samples[r * 8 + f].edgeEnergy < pieceColorThreshold) continue;     // not clearly a piece
                if (corners == null) corners = sampleCorners(bmp, board);
                removeSynthetic(c, par);
                exFeat.add(samples[r * 8 + f].feature);
                exLabel.add(c);
                exBg.add(lum(corners[r * 8 + f]));
                exParity.add(par);
                exSynth.add(false);
                typeHasSame[col][par][t] = true;
                typeHasSynth[col][par][t] = false;
                dirty = true;
                Log.i(TAG, "learned template " + c + " on " + (par == 0 ? "light" : "dark") + " squares");
            }
        }
    }

    /** Raw per-square features of a frame (used by the service to see "did anything move?"). */
    public SquareSampler.Sample[] sampleBoard(Bitmap bmp, BoardDetector.Board board) {
        return sampleAll(bmp, board);
    }

    /** How many squares differ between two frames, using the calibrated noise level. */
    public int countChangedSquares(SquareSampler.Sample[] a, SquareSampler.Sample[] b) {
        if (a == null || b == null) return 64;
        float thr = Math.max(0.3f, frameChangeThreshold);
        int n = 0;
        for (int i = 0; i < 64; i++) {
            if (SquareSampler.lumDistance(a[i].feature, b[i].feature) >= thr) n++;
        }
        return n;
    }

    private SquareSampler.Sample[] sampleAll(Bitmap bmp, BoardDetector.Board board) {
        if (board.square < 8) return null;
        int rad = Math.max(4, (int) (board.square * 0.32f));
        SquareSampler.Sample[] samples = new SquareSampler.Sample[64];
        for (int r = 0; r < 8; r++) {
            for (int f = 0; f < 8; f++) {
                int cx = Math.round(board.left + (f + 0.5f) * board.square);
                int cy = Math.round(board.top  + (r + 0.5f) * board.square);
                samples[r * 8 + f] = SquareSampler.sample(bmp, cx, cy, rad);
            }
        }
        return samples;
    }

    /**
     * @param bg          luminance of this square's own background (NaN when unknown)
     * @param highlighted the background differs from a plain square of this colour (last-move
     *                    highlight): a piece standing there is brighter overall, so judge it
     *                    against ITS background instead of the plain-square average.
     */
    private char classifyOne(SquareSampler.Sample s, int r, int f, float bg, boolean highlighted) {
        return classifyDetailed(s, r, f, bg, highlighted, null, null);
    }

    /**
     * @param costsOut  (optional) receives, for the colour that was chosen, the best match distance for
     *                  each piece kind p n b r q k (Float.MAX_VALUE when that kind has no template)
     * @param whiteOut  (optional) receives whether the chosen colour is White
     */
    private char classifyDetailed(SquareSampler.Sample s, int r, int f, float bg, boolean highlighted,
                                  float[] costsOut, boolean[] whiteOut) {
        if (s.edgeEnergy < pieceColorThreshold) return '.';

        int p = (r + f) & 1;
        // 1) colour cue from brightness
        float dW, dB;
        if (highlighted && !Float.isNaN(bg)) {
            float rel = s.meanLum - bg;
            dW = Math.abs(rel - whiteRel);
            dB = Math.abs(rel - blackRel);
        } else {
            dW = Math.abs(s.meanLum - whiteLum[p]);
            dB = Math.abs(s.meanLum - blackLum[p]);
        }
        boolean cueWhite = dW < dB;
        float lo = Math.min(dW, dB), hi = Math.max(dW, dB);
        boolean ambiguous = hi < 1e-4f || lo / hi > 0.5f;      // thin pieces with outlines sit in between

        // 2) best template of the cued colour; when the brightness cue is unsure also the other
        //    colour, and the better SHAPE match decides.
        float[] dist = new float[1];
        float[] t1 = costsOut != null ? newCosts() : null;
        char c1 = bestTemplate(s, p, bg, cueWhite, dist, t1);
        if (!ambiguous) {
            if (costsOut != null) System.arraycopy(t1, 0, costsOut, 0, 6);
            if (whiteOut != null) whiteOut[0] = cueWhite;
            return c1;
        }
        float d1 = dist[0];
        float[] t2 = costsOut != null ? newCosts() : null;
        char c2 = bestTemplate(s, p, bg, !cueWhite, dist, t2);
        boolean second = (c2 != 0 && dist[0] < d1) || c1 == 0;
        if (costsOut != null) System.arraycopy(second && c2 != 0 ? t2 : t1, 0, costsOut, 0, 6);
        if (whiteOut != null) whiteOut[0] = second && c2 != 0 ? !cueWhite : cueWhite;
        return second ? (c2 != 0 ? c2 : (cueWhite ? 'P' : 'p')) : c1;
    }

    private static float[] newCosts() {
        float[] c = new float[6];
        java.util.Arrays.fill(c, Float.MAX_VALUE);
        return c;
    }

    /** Nearest template of one colour; returns 0 when the colour has none usable. dist[0] = its distance. */
    private char bestTemplate(SquareSampler.Sample s, int p, float bg, boolean white, float[] dist, float[] byType) {
        float best = Float.MAX_VALUE;
        char bestC = 0;
        int colour = white ? 0 : 1;
        for (int i = 0; i < templates.length; i++) {
            char tc = labels[i];
            if (tc == '.') continue;
            if (Character.isUpperCase(tc) != white) continue;
            float penalty = 1f;
            if (parity(i) != p) {
                // Different square colour: only allowed for a piece kind that has NO template on
                // this square colour (a lone king, a queen, or any kind after a mid-game start).
                int t = "pnbrqk".indexOf(Character.toLowerCase(tc));
                if (t < 0 || typeHasSame[colour][p][t] || typeHasSynth[colour][p][t]) continue;
                penalty = 1.35f;
            }
            // Backgrounds differ (other square colour, or a highlight): compare the pieces, not
            // the backgrounds. With equal backgrounds the shift is ~0 and this is the old distance.
            float shift = Float.isNaN(bg) ? 0f : bg - tmplBg[i];
            float d = (Math.abs(shift) > 0.02f
                    ? shiftedDistance(s.feature, templates[i].feature, shift)
                    : SquareSampler.lumDistance(s.feature, templates[i].feature)) * penalty;
            if (d < best) { best = d; bestC = tc; }
            if (byType != null) { int ti = "pnbrqk".indexOf(Character.toLowerCase(tc)); if (ti >= 0 && d < byType[ti]) byType[ti] = d; }
        }
        // templates learned during the game (always on this square colour)
        for (int i = 0; i < exFeat.size(); i++) {
            char tc = exLabel.get(i);
            if (Character.isUpperCase(tc) != white || exParity.get(i) != p) continue;
            float shift = Float.isNaN(bg) ? 0f : bg - exBg.get(i);
            float d = Math.abs(shift) > 0.02f
                    ? shiftedDistance(s.feature, exFeat.get(i), shift)
                    : SquareSampler.lumDistance(s.feature, exFeat.get(i));
            if (d < best) { best = d; bestC = tc; }
            if (byType != null) { int ti = "pnbrqk".indexOf(Character.toLowerCase(tc)); if (ti >= 0 && d < byType[ti]) byType[ti] = d; }
        }
        dist[0] = best;
        return bestC;
    }

    /** Debug text for one square (used by the desktop tools). */
    public synchronized String debugInfo(Bitmap bmp, BoardDetector.Board board, int r, int f) {
        SquareSampler.Sample[] sm = sampleAll(bmp, board);
        float[][] corners = sampleCorners(bmp, board);
        int i = r * 8 + f;
        return "meanLum=" + sm[i].meanLum + " edge=" + sm[i].edgeEnergy + " thr=" + pieceColorThreshold
                + " bg=" + lum(corners[i]) + " hl=" + (rgbDist(corners[i], bgRef[parity(i)]) > highlightThreshold)
                + " whiteRel=" + whiteRel + " blackRel=" + blackRel
                + " whiteLum[p]=" + whiteLum[parity(i)] + " blackLum[p]=" + blackLum[parity(i)];
    }

    // ------------------------------------------------------------------ remembering the board's look

    private static final int MAGIC = 0x4F434341;      // "OCCA"
    private static final int FORMAT = 3;               // bump when the features / thresholds change meaning

    public synchronized boolean isDirty() { return dirty; }
    public synchronized void markClean() { dirty = false; }

    /**
     * Everything learned about how this board's pieces look (templates, brightness / background
     * references, thresholds, templates learned during play), or null before calibration. Saved by the
     * service so that a restart - or a recalibration - in the middle of a game needs no starting position.
     */
    public synchronized byte[] exportCalibration() {
        if (!trained || templates == null || labels == null) return null;
        try {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(160 * 1024);
            java.io.DataOutputStream o = new java.io.DataOutputStream(bo);
            o.writeInt(MAGIC); o.writeInt(FORMAT);
            o.writeFloat(pieceColorThreshold); o.writeFloat(frameChangeThreshold); o.writeFloat(highlightThreshold);
            o.writeFloat(whiteRel); o.writeFloat(blackRel); o.writeBoolean(bgReady);
            for (int p = 0; p < 2; p++) { o.writeFloat(whiteLum[p]); o.writeFloat(blackLum[p]); for (int c = 0; c < 3; c++) o.writeFloat(bgRef[p][c]); }
            o.writeInt(templates.length);
            for (int i = 0; i < templates.length; i++) {
                o.writeChar(labels[i]); o.writeFloat(tmplBg[i]);
                writeSample(o, templates[i]);
            }
            for (int c = 0; c < 2; c++) for (int p = 0; p < 2; p++) for (int t = 0; t < 6; t++) o.writeBoolean(typeHasSame[c][p][t]);
            for (int c = 0; c < 2; c++) for (int p = 0; p < 2; p++) for (int t = 0; t < 6; t++) o.writeBoolean(typeHasSynth[c][p][t]);
            o.writeInt(exFeat.size());
            for (int i = 0; i < exFeat.size(); i++) {
                o.writeChar(exLabel.get(i)); o.writeFloat(exBg.get(i)); o.writeInt(exParity.get(i)); o.writeBoolean(exSynth.get(i));
                o.writeInt(exFeat.get(i).length); for (float f : exFeat.get(i)) o.writeFloat(f);
            }
            o.flush();
            return bo.toByteArray();
        } catch (Exception e) {
            Log.w(TAG, "exportCalibration failed: " + e);
            return null;
        }
    }

    private static void writeSample(java.io.DataOutputStream o, SquareSampler.Sample s) throws java.io.IOException {
        o.writeInt(s.feature.length); for (float f : s.feature) o.writeFloat(f);
        o.writeFloat(s.meanR); o.writeFloat(s.meanG); o.writeFloat(s.meanB); o.writeFloat(s.meanLum); o.writeFloat(s.edgeEnergy);
    }

    private static SquareSampler.Sample readSample(java.io.DataInputStream in) throws java.io.IOException {
        int n = in.readInt();
        if (n < 16 || n > 4096) throw new java.io.IOException("bad feature length " + n);
        float[] f = new float[n]; for (int i = 0; i < n; i++) f[i] = in.readFloat();
        return new SquareSampler.Sample(f, in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat());
    }

    /** Restore a saved calibration. Returns false (and changes nothing) for anything that is not a valid one. */
    public synchronized boolean importCalibration(byte[] data) {
        if (data == null || data.length < 64) return false;
        try {
            java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(data));
            if (in.readInt() != MAGIC || in.readInt() != FORMAT) return false;
            float pct = in.readFloat(), fct = in.readFloat(), hlt = in.readFloat(), wr = in.readFloat(), br = in.readFloat();
            boolean bgr = in.readBoolean();
            float[] wl = new float[2], bl = new float[2]; float[][] bg = new float[2][3];
            for (int p = 0; p < 2; p++) { wl[p] = in.readFloat(); bl[p] = in.readFloat(); for (int c = 0; c < 3; c++) bg[p][c] = in.readFloat(); }
            int n = in.readInt();
            if (n != 64) return false;
            SquareSampler.Sample[] tp = new SquareSampler.Sample[n]; char[] lb = new char[n]; float[] tb = new float[n];
            for (int i = 0; i < n; i++) { lb[i] = in.readChar(); tb[i] = in.readFloat(); tp[i] = readSample(in); }
            boolean[][][] ths = new boolean[2][2][6];
            for (int c = 0; c < 2; c++) for (int p = 0; p < 2; p++) for (int t = 0; t < 6; t++) ths[c][p][t] = in.readBoolean();
            boolean[][][] ths2 = new boolean[2][2][6];
            for (int c = 0; c < 2; c++) for (int p = 0; p < 2; p++) for (int t = 0; t < 6; t++) ths2[c][p][t] = in.readBoolean();
            int ne = in.readInt();
            if (ne < 0 || ne > 64) return false;
            List<float[]> ef = new ArrayList<>(); List<Character> el = new ArrayList<>(); List<Float> eb = new ArrayList<>(); List<Integer> ep = new ArrayList<>(); List<Boolean> es = new ArrayList<>();
            for (int i = 0; i < ne; i++) {
                el.add(in.readChar()); eb.add(in.readFloat()); ep.add(in.readInt()); es.add(in.readBoolean());
                int fl = in.readInt(); if (fl < 16 || fl > 4096) return false;
                float[] f = new float[fl]; for (int k = 0; k < fl; k++) f[k] = in.readFloat(); ef.add(f);
            }
            if (!(pct > 0 && pct < 1.5f) || !(fct > 0 && fct < 5f) || !(hlt > 0 && hlt < 1f)) return false;
            for (int i = 0; i < n; i++) if ("PNBRQKpnbrqk.".indexOf(lb[i]) < 0) return false;
            int pieces = 0; for (char ch : lb) if (ch != '.') pieces++;
            if (pieces < 8) return false;                       // not a calibration of a real board
            // commit
            templates = tp; labels = lb; System.arraycopy(tb, 0, tmplBg, 0, 64);
            pieceColorThreshold = pct; frameChangeThreshold = fct; highlightThreshold = hlt;
            whiteRel = wr; blackRel = br; bgReady = bgr;
            for (int p = 0; p < 2; p++) { whiteLum[p] = wl[p]; blackLum[p] = bl[p]; System.arraycopy(bg[p], 0, bgRef[p], 0, 3); }
            for (int c = 0; c < 2; c++) for (int p = 0; p < 2; p++) System.arraycopy(ths[c][p], 0, typeHasSame[c][p], 0, 6);
            exFeat.clear(); exLabel.clear(); exBg.clear(); exParity.clear(); exSynth.clear();
            exFeat.addAll(ef); exLabel.addAll(el); exBg.addAll(eb); exParity.addAll(ep); exSynth.addAll(es);
            for (int c = 0; c < 2; c++) for (int p = 0; p < 2; p++) System.arraycopy(ths2[c][p], 0, typeHasSynth[c][p], 0, 6);
            previousFrame = null; previousLabels = null;        // the first read after a restore is a full read
            bootstrapSide = null; bootstrapGrid = null; bootstrapState = null;
            trained = true;
            dirty = false;
            return true;
        } catch (Exception e) {
            Log.w(TAG, "importCalibration refused: " + e);
            return false;
        }
    }

    /**
     * How different do the empty squares of this board look from the board that was calibrated?
     * ~0 = the same theme; > 0.1 = a different board / theme (do not trust the saved calibration).
     * Median of the square-corner colours per square colour: pieces and a last-move highlight (2 squares)
     * cannot move a median.
     */
    public synchronized float themeDistance(Bitmap bmp, BoardDetector.Board board) {
        if (!bgReady) return Float.MAX_VALUE;
        float[][] corners = sampleCorners(bmp, board);
        float worst = 0;
        for (int p = 0; p < 2; p++) {
            List<Float> r = new ArrayList<>(), g = new ArrayList<>(), b = new ArrayList<>();
            for (int i = 0; i < 64; i++) if (parity(i) == p) { r.add(corners[i][0]); g.add(corners[i][1]); b.add(corners[i][2]); }
            float[] med = {median(r), median(g), median(b)};
            worst = Math.max(worst, rgbDist(med, bgRef[p]));
        }
        return worst;
    }

    /** Drop the synthetic template(s) of this piece letter on this square colour (a real one replaces them). */
    private void removeSynthetic(char piece, int parity) {
        for (int k = exLabel.size() - 1; k >= 0; k--) {
            if (exSynth.get(k) && exLabel.get(k) == piece && exParity.get(k) == parity) {
                exFeat.remove(k); exLabel.remove(k); exBg.remove(k); exParity.remove(k); exSynth.remove(k);
            }
        }
    }

    /**
     * A piece kind that only appeared on ONE square colour in the starting position (the kings and the
     * queens, always) has no template for the other colour - so it is read badly the first time it steps
     * there, mid-game above all. Build that template by lifting the piece off its own background and
     * putting it on the other one: background pixels (close to the source square's background) are
     * replaced by the other colour's background, piece pixels are kept.
     */
    private void synthesizeMissing() {
        if (!bgReady || templates == null) return;
        for (int c = 0; c < 2; c++) for (int p = 0; p < 2; p++) for (int t = 0; t < 6; t++) {
            if (typeHasSame[c][p][t]) continue;
            int q = 1 - p;
            char letter = "pnbrqk".charAt(t);
            if (c == 0) letter = Character.toUpperCase(letter);
            float[] src = null; float bgFrom = 0;
            for (int i = 0; i < 64 && src == null; i++) {
                if (labels[i] == letter && parity(i) == q) { src = templates[i].feature; bgFrom = tmplBg[i]; }
            }
            for (int k = 0; k < exFeat.size() && src == null; k++) {
                if (!exSynth.get(k) && exLabel.get(k) == letter && exParity.get(k) == q) { src = exFeat.get(k); bgFrom = exBg.get(k); }
            }
            if (src == null) continue;
            float bgTo = lum(bgRef[p]);
            float[] out = src.clone();
            for (int i = 0; i < out.length; i++) if (Math.abs(out[i] - bgFrom) < 0.05f) out[i] = bgTo;
            exFeat.add(out); exLabel.add(letter); exBg.add(bgTo); exParity.add(p); exSynth.add(true);
            typeHasSynth[c][p][t] = true;
        }
    }

    public synchronized void reset() {
        templates = null;
        labels = null;
        previousFrame = null;
        previousLabels = null;
        trained = false;
        bootstrapSide = null;
        bootstrapGrid = null;
        bootstrapStm = Side.WHITE;
        bootstrapState = null;
        bgReady = false;
        exFeat.clear(); exLabel.clear(); exBg.clear(); exParity.clear(); exSynth.clear();
        for (boolean[][] a2 : typeHasSynth) for (boolean[] a1 : a2) Arrays.fill(a1, false);
        dirty = false;
    }
}
