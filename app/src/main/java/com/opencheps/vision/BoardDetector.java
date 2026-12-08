package com.opencheps.vision;

import android.graphics.Bitmap;
import android.util.Log;

/**
 * Finds the 8x8 checkerboard in a captured frame.
 *
 * v0.4 changes (see CHANGES.md):
 *  - The board side is now ANY integer number of pixels, not a multiple of 8 that
 *    is also strictly smaller than the image. The old code could not represent a
 *    board that fills the whole screen width (very common on phones): with a
 *    143 px wide work image it could only try 136 px or 144 px boards, picked 136
 *    (-5 %) and shifted it, so every square was sampled off-centre and the
 *    overlay frame/arrows were drawn in the wrong place.
 *  - Boards may touch the image edges (x + side == width is legal).
 *  - Search + refinement run at the capture resolution (no second down-scale),
 *    refinement goes down to 1 px steps.
 */
public class BoardDetector {

    public static class Board {
        public final int left, top, side;
        public final float square;
        public final double confidence;
        public Board(int left, int top, int side, double confidence) {
            this.left = left; this.top = top; this.side = side;
            this.square = side / 8f;
            this.confidence = confidence;
        }
    }

    private static final String TAG = "OC/Detector";
    private static final double ACCEPT_THRESHOLD = 18.0;
    private static final double TRACK_THRESHOLD  = 30.0;

    public static Board locate(Bitmap src) { return locate(src, null); }

    /** Fast path: if hint is given, search only near the previous board first. */
    public static Board locate(Bitmap src, Board hint) {
        if (src == null) return null;
        long t0 = System.nanoTime();

        final int W = src.getWidth(), H = src.getHeight();
        int[] argb = new int[W * H];
        src.getPixels(argb, 0, W, 0, 0, W, H);

        final int Wp = W + 1;
        final int[] gray = new int[W * H];
        final long[] ii = new long[Wp * (H + 1)];
        for (int y = 0; y < H; y++) {
            long row = 0;
            int srcBase = y * W;
            int dstBase = (y + 1) * Wp;
            int prevBase = y * Wp;
            for (int x = 0; x < W; x++) {
                int p = argb[srcBase + x];
                int g = (((p >> 16) & 0xFF) * 299 + ((p >> 8) & 0xFF) * 587 + (p & 0xFF) * 114) / 1000;
                gray[srcBase + x] = g;
                row += g;
                ii[dstBase + x + 1] = ii[prevBase + x + 1] + row;
            }
        }

        // ---- tracking fast path ------------------------------------------------
        if (hint != null && hint.side > 0) {
            Candidate c = climb(ii, Wp, W, H,
                    new Candidate(hint.left, hint.top, hint.side,
                            score(ii, Wp, W, H, hint.left, hint.top, hint.side)),
                    Math.max(4, hint.side / 16));
            if (c.score >= TRACK_THRESHOLD) {
                c = alignBest(ii, Wp, W, H, gray, c);
                Log.d(TAG, "track: score=" + c.score);
                return new Board(c.x, c.y, c.side, c.score);
            }
        }

        // ---- full search ---------------------------------------------------------
        final int minDim = Math.min(W, H);
        final int minSide = Math.max(64, minDim / 3);
        final int maxSide = minDim;                       // may fill the whole width
        final int sizeStep = Math.max(4, (maxSide - minSide) / 28);

        Candidate best = null;
        for (int s = maxSide; s >= minSide; s -= sizeStep) {
            int posStep = Math.max(3, Math.round(s / 16f));
            int maxY = H - s, maxX = W - s;
            for (int y = 0; ; y += posStep) {
                if (y > maxY) y = maxY;
                for (int x = 0; ; x += posStep) {
                    if (x > maxX) x = maxX;
                    double sc = score(ii, Wp, W, H, x, y, s);
                    if (best == null || sc > best.score) best = new Candidate(x, y, s, sc);
                    if (x >= maxX) break;
                }
                if (y >= maxY) break;
            }
        }
        if (best == null) return null;

        Candidate refined = climb(ii, Wp, W, H, best, Math.max(6, best.side / 12));
        refined = alignBest(ii, Wp, W, H, gray, refined);

        Log.d(TAG, "locate: " + W + "x" + H + " best=" + refined.score
                + " bbox=(" + refined.x + "," + refined.y + ",s=" + refined.side + ")"
                + " in " + (System.nanoTime() - t0) / 1_000_000 + " ms");

        if (refined.score < ACCEPT_THRESHOLD) return null;
        return new Board(refined.x, refined.y, refined.side, refined.score);
    }

    /** Hill-climb on (x, y, side) with shrinking steps down to 1 px. */
    private static Candidate climb(long[] ii, int Wp, int W, int H, Candidate start, int firstStep) {
        Candidate best = start;
        for (int step = firstStep; step >= 1; step = step / 2) {
            boolean improved = true;
            int guard = 0;
            while (improved && guard++ < 24) {
                improved = false;
                Candidate round = best;
                for (int ds = -step; ds <= step; ds += step) {
                    for (int dy = -step; dy <= step; dy += step) {
                        for (int dx = -step; dx <= step; dx += step) {
                            if (dx == 0 && dy == 0 && ds == 0) continue;
                            int s = best.side + ds;
                            int x = best.x + dx, y = best.y + dy;
                            if (s < 64 || x < 0 || y < 0 || x + s > W || y + s > H) continue;
                            double sc = score(ii, Wp, W, H, x, y, s);
                            if (sc > round.score) round = new Candidate(x, y, s, sc);
                        }
                    }
                }
                if (round != best) { best = round; improved = true; }
            }
            if (step == 1) break;
        }
        return best;
    }

    /** Welch-style separability of the 32 light vs 32 dark squares. */
    private static double score(long[] ii, int Wp, int W, int H, int x0, int y0, int side) {
        if (x0 < 0 || y0 < 0 || x0 + side > W || y0 + side > H) return 0;
        final double cell = side / 8.0;
        final int samp  = Math.max(2, (int) Math.round(cell / 5.0));
        final int inset = Math.max(2, (int) Math.round(cell / 6.0));

        double[] light = new double[32];
        double[] dark  = new double[32];
        double[] c = new double[4];
        int li = 0, di = 0;

        for (int r = 0; r < 8; r++) {
            int ty = (int) Math.round(y0 + r * cell);
            int by = (int) Math.round(y0 + (r + 1) * cell);
            for (int f = 0; f < 8; f++) {
                int lx = (int) Math.round(x0 + f * cell);
                int rx = (int) Math.round(x0 + (f + 1) * cell);

                c[0] = boxMean(ii, Wp, W, H, lx + inset,        ty + inset,        samp);
                c[1] = boxMean(ii, Wp, W, H, rx - inset - samp, ty + inset,        samp);
                c[2] = boxMean(ii, Wp, W, H, lx + inset,        by - inset - samp, samp);
                c[3] = boxMean(ii, Wp, W, H, rx - inset - samp, by - inset - samp, samp);
                sort4(c);
                double median = (c[1] + c[2]) * 0.5;

                if (((r + f) & 1) == 0) light[li++] = median;
                else                    dark[di++]  = median;
            }
        }

        double meanL = mean(light), meanD = mean(dark);
        double sigmaL = std(light, meanL), sigmaD = std(dark, meanD);
        double sep = Math.abs(meanL - meanD);
        return sep * sep / (4.0 + sigmaL + sigmaD);
    }

    /**
     * Final alignment. First the periodic-edge fit (robust to pieces); the older per-line strip
     * fit only if that one is refused.
     */
    private static Candidate alignBest(long[] ii, int Wp, int W, int H, int[] gray, Candidate c) {
        Candidate p = alignByProfiles(ii, Wp, W, H, gray, c);
        if (p != c) return alignToGridLines(ii, Wp, W, H, p);       // polish by 1-2 px
        return alignToGridLines(ii, Wp, W, H, c);
    }

    /**
     * Board edges give 7 evenly spaced columns (and rows) of strong light/dark transitions;
     * piece edges are scattered. Add up the horizontal-gradient strength of every pixel column
     * (and vertical-gradient of every row) over the board area and find the start + cell size
     * whose 7 interior lines collect the most edge strength. Pieces cannot line up that way.
     */
    private static Candidate alignByProfiles(long[] ii, int Wp, int W, int H, int[] gray, Candidate c) {
        final double cell0 = c.side / 8.0;
        final int margin = (int) Math.ceil(cell0 * 0.75);
        int xa = Math.max(1, c.x - margin), xb = Math.min(W - 2, c.x + c.side + margin);
        int ya = Math.max(1, c.y - margin), yb = Math.min(H - 2, c.y + c.side + margin);
        // rows / columns the board is expected to cover (profiles are summed over these only)
        int rowFrom = Math.max(1, c.y + (int) (cell0 * 0.1)), rowTo = Math.min(H - 2, c.y + c.side - (int) (cell0 * 0.1));
        int colFrom = Math.max(1, c.x + (int) (cell0 * 0.1)), colTo = Math.min(W - 2, c.x + c.side - (int) (cell0 * 0.1));
        if (rowTo <= rowFrom || colTo <= colFrom) return c;

        double[] colProf = new double[W];
        double[] rowProf = new double[H];
        for (int y = rowFrom; y <= rowTo; y++) {
            int base = y * W;
            for (int x = xa; x <= xb; x++) colProf[x] += Math.abs(gray[base + x + 1] - gray[base + x - 1]);
        }
        for (int x = colFrom; x <= colTo; x++) {
            for (int y = ya; y <= yb; y++) rowProf[y] += Math.abs(gray[(y + 1) * W + x] - gray[(y - 1) * W + x]);
        }
        // a grid line is 1-3 px wide after scaling: smooth by 3 so 1 px of rounding does not matter
        double[] colS = smooth3(colProf, W), rowS = smooth3(rowProf, H);

        double bestTotal = -1, bestCell = cell0;
        int bestSx = c.x, bestSy = c.y;
        double cLo = cell0 * 0.94, cHi = cell0 * 1.06;
        for (double cell = cLo; cell <= cHi; cell += 0.25) {
            // best start for columns
            double bx = -1; int sx = c.x;
            for (int s0 = (int) Math.round(c.x - cell0 * 0.6); s0 <= c.x + cell0 * 0.6; s0++) {
                double t = 0;
                for (int k = 1; k <= 7; k++) {
                    int px = (int) Math.round(s0 + k * cell);
                    if (px < 1 || px >= W - 1) { t = -1; break; }
                    t += colS[px];
                }
                if (t > bx) { bx = t; sx = s0; }
            }
            double by = -1; int sy = c.y;
            for (int s0 = (int) Math.round(c.y - cell0 * 0.6); s0 <= c.y + cell0 * 0.6; s0++) {
                double t = 0;
                for (int k = 1; k <= 7; k++) {
                    int py = (int) Math.round(s0 + k * cell);
                    if (py < 1 || py >= H - 1) { t = -1; break; }
                    t += rowS[py];
                }
                if (t > by) { by = t; sy = s0; }
            }
            if (bx < 0 || by < 0) continue;
            if (bx + by > bestTotal) { bestTotal = bx + by; bestCell = cell; bestSx = sx; bestSy = sy; }
        }
        if (bestTotal < 0) return c;
        int side = (int) Math.round(bestCell * 8);
        int x = bestSx, y = bestSy;
        if (x < 0 || y < 0 || x + side > W || y + side > H) {
            // board touching the image edge: keep it inside
            x = Math.max(0, Math.min(W - side, x)); y = Math.max(0, Math.min(H - side, y));
            if (side > Math.min(W, H) || side < 64) return c;
        }
        double before = score(ii, Wp, W, H, c.x, c.y, c.side);
        double after = score(ii, Wp, W, H, x, y, side);
        // The checker score is a poor judge between two nearby alignments (it is flat there and
        // can even prefer the wrong one), so only refuse a result that stopped looking like a board.
        if (after < before * 0.05 || after < ACCEPT_THRESHOLD) return c;
        return new Candidate(x, y, side, after);
    }

    private static double[] smooth3(double[] a, int n) {
        double[] o = new double[n];
        for (int i = 1; i < n - 1; i++) o[i] = (a[i - 1] + a[i] + a[i + 1]) / 3.0;
        return o;
    }

    // ---------------------------------------------------------------------------
    // Sub-pixel-ish alignment on the 7+7 interior grid lines.
    // The coarse checker score is flat near its maximum (it only looks at 4 tiny
    // boxes per square), which leaves 1-3 % errors. Real boards have crisp edges
    // between every light/dark pair, so we maximise the edge contrast measured
    // exactly on the predicted grid lines. Strips sit near the top/bottom (or
    // left/right) of each square so pieces in the middle do not matter.
    // ---------------------------------------------------------------------------
    private static Candidate alignToGridLines(long[] ii, int Wp, int W, int H, Candidate c) {
        Candidate best = new Candidate(c.x, c.y, c.side, gridLineScore(ii, Wp, W, H, c.x, c.y, c.side));
        final int maxMove = Math.max(3, (int) (c.side / 8f / 3f));   // never drift further than 1/3 cell
        final double origScore = score(ii, Wp, W, H, c.x, c.y, c.side);
        int maxStep = Math.max(2, maxMove / 2);
        for (int step = maxStep; step >= 1; step = step / 2) {
            boolean improved = true;
            int guard = 0;
            while (improved && guard++ < 30) {
                improved = false;
                Candidate round = best;
                for (int ds = -step; ds <= step; ds += step)
                    for (int dy = -step; dy <= step; dy += step)
                        for (int dx = -step; dx <= step; dx += step) {
                            if (dx == 0 && dy == 0 && ds == 0) continue;
                            int s = best.side + ds, x = best.x + dx, y = best.y + dy;
                            if (s < 64 || x < 0 || y < 0 || x + s > W || y + s > H) continue;
                            if (Math.abs(x - c.x) > maxMove || Math.abs(y - c.y) > maxMove
                                    || Math.abs(s - c.side) > maxMove * 2) continue;
                            double sc = gridLineScore(ii, Wp, W, H, x, y, s);
                            if (sc > round.score) round = new Candidate(x, y, s, sc);
                        }
                if (round != best) { best = round; improved = true; }
            }
            if (step == 1) break;
        }
        // keep the checker score as the reported confidence; refuse the alignment
        // if it made the checkerboard evidence clearly worse (arrows, banners...)
        double after = score(ii, Wp, W, H, best.x, best.y, best.side);
        if (after < origScore * 0.6) return c;
        return new Candidate(best.x, best.y, best.side, after);
    }

    private static double gridLineScore(long[] ii, int Wp, int W, int H, int x0, int y0, int side) {
        final double cell = side / 8.0;
        final int bw = Math.max(2, (int) Math.round(cell / 8.0));        // box width across the line
        final int bh = Math.max(2, (int) Math.round(cell * 0.14));       // box length along the line
        double total = 0;
        for (int k = 1; k <= 7; k++) {
            int lineX = (int) Math.round(x0 + k * cell);
            int lineY = (int) Math.round(y0 + k * cell);
            for (int m = 0; m < 8; m++) {
                int cy0 = (int) Math.round(y0 + m * cell);
                int cx0 = (int) Math.round(x0 + m * cell);
                // vertical line k, cell row m: two strips (upper / lower part of the cell)
                int ya = cy0 + (int) Math.round(cell * 0.06);
                int yb = cy0 + (int) Math.round(cell * 0.80);
                total += Math.min(Math.abs(boxMean(ii, Wp, W, H, lineX - bw, ya, bw, bh)
                                         - boxMean(ii, Wp, W, H, lineX,      ya, bw, bh)),
                                  Math.abs(boxMean(ii, Wp, W, H, lineX - bw, yb, bw, bh)
                                         - boxMean(ii, Wp, W, H, lineX,      yb, bw, bh)));
                // horizontal line k, cell column m
                int xa = cx0 + (int) Math.round(cell * 0.06);
                int xb = cx0 + (int) Math.round(cell * 0.80);
                total += Math.min(Math.abs(boxMean(ii, Wp, W, H, xa, lineY - bw, bh, bw)
                                         - boxMean(ii, Wp, W, H, xa, lineY,      bh, bw)),
                                  Math.abs(boxMean(ii, Wp, W, H, xb, lineY - bw, bh, bw)
                                         - boxMean(ii, Wp, W, H, xb, lineY,      bh, bw)));
            }
        }
        return total;
    }

    private static double boxMean(long[] ii, int Wp, int W, int H, int x, int y, int w, int h) {
        if (x < 0) x = 0;
        if (y < 0) y = 0;
        int x2 = Math.min(W, x + w), y2 = Math.min(H, y + h);
        if (x2 <= x || y2 <= y) return 0;
        long sum = ii[y2 * Wp + x2] - ii[y * Wp + x2] - ii[y2 * Wp + x] + ii[y * Wp + x];
        return (double) sum / ((x2 - x) * (y2 - y));
    }

    private static void sort4(double[] a) {
        double t;
        if (a[0] > a[1]) { t = a[0]; a[0] = a[1]; a[1] = t; }
        if (a[2] > a[3]) { t = a[2]; a[2] = a[3]; a[3] = t; }
        if (a[0] > a[2]) { t = a[0]; a[0] = a[2]; a[2] = t; }
        if (a[1] > a[3]) { t = a[1]; a[1] = a[3]; a[3] = t; }
        if (a[1] > a[2]) { t = a[1]; a[1] = a[2]; a[2] = t; }
    }

    private static double mean(double[] a) {
        double s = 0; for (double v : a) s += v; return s / a.length;
    }

    private static double std(double[] a, double m) {
        double s = 0;
        for (double v : a) { double d = v - m; s += d * d; }
        return Math.sqrt(s / a.length);
    }

    private static double boxMean(long[] ii, int Wp, int W, int H, int x, int y, int s) {
        if (x < 0) x = 0;
        if (y < 0) y = 0;
        int x2 = Math.min(W, x + s), y2 = Math.min(H, y + s);
        if (x2 <= x || y2 <= y) return 0;
        long sum = ii[y2 * Wp + x2] - ii[y * Wp + x2] - ii[y2 * Wp + x] + ii[y * Wp + x];
        return (double) sum / ((x2 - x) * (y2 - y));
    }

    private static final class Candidate {
        final int x, y, side;
        final double score;
        Candidate(int x, int y, int side, double score) {
            this.x = x; this.y = y; this.side = side; this.score = score;
        }
    }
}
