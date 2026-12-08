package com.opencheps.engine;

import com.opencheps.vision.ChessRules;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Small chess engine in plain Java, used when libstockfish.so is not bundled (or fails).
 * Iterative deepening, PVS alpha-beta, transposition table, quiescence, null-move, LMR,
 * killer/history ordering, tapered piece-square eval with pawn structure terms.
 * Roughly club level on a phone: it never hangs pieces and finds short tactics and mates.
 *
 * Board: int[64], index = row*8+file, row 0 = rank 8 (same as ChessRules).
 * Pieces: 1..6 = white P N B R Q K, -1..-6 = black.
 */
public final class BuiltinEngine implements Engine {

    private static final int P = 1, N = 2, B = 3, R = 4, Q = 5, K = 6;
    private static final int INF = 32000, MATE = 30000, MAXPLY = 96;
    private static final int[] VAL = {0, 100, 320, 330, 500, 900, 0};

    // ---- precomputed geometry
    private static final int[][] KNIGHT_TO = new int[64][];
    private static final int[][] KING_TO = new int[64][];
    private static final int[][][] RAY = new int[64][8][];   // dirs 0..3 rook, 4..7 bishop
    private static final int[][] DIRS = {{-1,0},{1,0},{0,1},{0,-1},{-1,1},{-1,-1},{1,1},{1,-1}};
    private static final int[] CASTLE_MASK = new int[64];
    private static final long[][] ZP = new long[13][64];
    private static final long[] ZC = new long[16];
    private static final long[] ZEP = new long[8];
    private static final long ZSIDE;

    static {
        for (int sq = 0; sq < 64; sq++) {
            int r = sq / 8, f = sq % 8;
            List<Integer> kn = new ArrayList<>(), kg = new ArrayList<>();
            int[][] kd = {{1,2},{2,1},{-1,2},{-2,1},{1,-2},{2,-1},{-1,-2},{-2,-1}};
            for (int[] d : kd) {
                int rr = r + d[0], ff = f + d[1];
                if (rr >= 0 && rr < 8 && ff >= 0 && ff < 8) kn.add(rr * 8 + ff);
            }
            for (int dr = -1; dr <= 1; dr++) for (int df = -1; df <= 1; df++) {
                if (dr == 0 && df == 0) continue;
                int rr = r + dr, ff = f + df;
                if (rr >= 0 && rr < 8 && ff >= 0 && ff < 8) kg.add(rr * 8 + ff);
            }
            KNIGHT_TO[sq] = toArr(kn);
            KING_TO[sq] = toArr(kg);
            for (int d = 0; d < 8; d++) {
                List<Integer> ray = new ArrayList<>();
                int rr = r + DIRS[d][0], ff = f + DIRS[d][1];
                while (rr >= 0 && rr < 8 && ff >= 0 && ff < 8) { ray.add(rr * 8 + ff); rr += DIRS[d][0]; ff += DIRS[d][1]; }
                RAY[sq][d] = toArr(ray);
            }
            CASTLE_MASK[sq] = 15;
        }
        CASTLE_MASK[60] = 15 & ~(1 | 2); CASTLE_MASK[63] = 15 & ~1; CASTLE_MASK[56] = 15 & ~2;
        CASTLE_MASK[4]  = 15 & ~(4 | 8); CASTLE_MASK[7]  = 15 & ~4; CASTLE_MASK[0]  = 15 & ~8;
        Random rnd = new Random(0x0C4E55L);
        for (int p = 0; p < 13; p++) for (int s = 0; s < 64; s++) ZP[p][s] = rnd.nextLong();
        for (int i = 0; i < 16; i++) ZC[i] = rnd.nextLong();
        for (int i = 0; i < 8; i++) ZEP[i] = rnd.nextLong();
        ZSIDE = rnd.nextLong();
    }

    private static int[] toArr(List<Integer> l) {
        int[] a = new int[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i);
        return a;
    }

    // ---- piece-square tables (white's view, row 0 = rank 8)
    private static final int[] PST_P = {
        0,0,0,0,0,0,0,0, 50,50,50,50,50,50,50,50, 10,10,20,30,30,20,10,10, 5,5,10,25,25,10,5,5,
        0,0,0,20,20,0,0,0, 5,-5,-10,0,0,-10,-5,5, 5,10,10,-20,-20,10,10,5, 0,0,0,0,0,0,0,0};
    private static final int[] PST_N = {
        -50,-40,-30,-30,-30,-30,-40,-50, -40,-20,0,0,0,0,-20,-40, -30,0,10,15,15,10,0,-30, -30,5,15,20,20,15,5,-30,
        -30,0,15,20,20,15,0,-30, -30,5,10,15,15,10,5,-30, -40,-20,0,5,5,0,-20,-40, -50,-40,-30,-30,-30,-30,-40,-50};
    private static final int[] PST_B = {
        -20,-10,-10,-10,-10,-10,-10,-20, -10,0,0,0,0,0,0,-10, -10,0,5,10,10,5,0,-10, -10,5,5,10,10,5,5,-10,
        -10,0,10,10,10,10,0,-10, -10,10,10,10,10,10,10,-10, -10,5,0,0,0,0,5,-10, -20,-10,-10,-10,-10,-10,-10,-20};
    private static final int[] PST_R = {
        0,0,0,0,0,0,0,0, 5,10,10,10,10,10,10,5, -5,0,0,0,0,0,0,-5, -5,0,0,0,0,0,0,-5,
        -5,0,0,0,0,0,0,-5, -5,0,0,0,0,0,0,-5, -5,0,0,0,0,0,0,-5, 0,0,0,5,5,0,0,0};
    private static final int[] PST_Q = {
        -20,-10,-10,-5,-5,-10,-10,-20, -10,0,0,0,0,0,0,-10, -10,0,5,5,5,5,0,-10, -5,0,5,5,5,5,0,-5,
        0,0,5,5,5,5,0,-5, -10,5,5,5,5,5,0,-10, -10,0,5,0,0,0,0,-10, -20,-10,-10,-5,-5,-10,-10,-20};
    private static final int[] PST_KM = {
        -30,-40,-40,-50,-50,-40,-40,-30, -30,-40,-40,-50,-50,-40,-40,-30, -30,-40,-40,-50,-50,-40,-40,-30, -30,-40,-40,-50,-50,-40,-40,-30,
        -20,-30,-30,-40,-40,-30,-30,-20, -10,-20,-20,-20,-20,-20,-20,-10, 20,20,0,0,0,0,20,20, 20,30,10,0,0,10,30,20};
    private static final int[] PST_KE = {
        -50,-40,-30,-20,-20,-30,-40,-50, -30,-20,-10,0,0,-10,-20,-30, -30,-10,20,30,30,20,-10,-30, -30,-10,30,40,40,30,-10,-30,
        -30,-10,30,40,40,30,-10,-30, -30,-10,20,30,30,20,-10,-30, -30,-30,0,0,0,0,-30,-30, -50,-30,-30,-30,-30,-30,-30,-50};
    private static final int[][] PST = {null, PST_P, PST_N, PST_B, PST_R, PST_Q, PST_KM};
    private static final int[] PASSED = {0, 10, 15, 25, 45, 80, 120};

    // ---- position state
    private final int[] bd = new int[64];
    private int side = 1;                 // 1 white to move, -1 black
    private int castle, ep = -1, half;
    private long hash;
    private final int[] kingSq = new int[2];

    // ---- undo stack (game history + search)
    private int sp;
    private long[] posHash = new long[1024];
    private int[] uCap = new int[1024], uCastle = new int[1024], uEp = new int[1024], uHalf = new int[1024], uPiece = new int[1024];
    private int[] uKingW = new int[1024], uKingB = new int[1024];

    // ---- search state
    private final int[][] mv = new int[MAXPLY + 4][256];
    private final int[][] sc = new int[MAXPLY + 4][256];
    private final int[][] killer = new int[MAXPLY + 4][2];
    private final int[][] history = new int[2][4096];
    private static final int TT_BITS = 18;
    private final long[] ttKey = new long[1 << TT_BITS];
    private final int[] ttMove = new int[1 << TT_BITS];
    private final short[] ttScore = new short[1 << TT_BITS];
    private final byte[] ttDepth = new byte[1 << TT_BITS];
    private final byte[] ttFlag = new byte[1 << TT_BITS];   // 1 exact, 2 lower, 3 upper
    private long nodes, deadline;
    private volatile boolean abort;
    private boolean stop;
    private int rootDepthDone;

    @Override public String name() { return "Built-in engine"; }
    @Override public void abortSearch() { abort = true; }
    @Override public void stop() { abort = true; }
    public long lastNodes() { return nodes; }
    public int lastDepth() { return rootDepthDone; }

    // ====================================================== public API

    @Override
    public synchronized List<Pv> topMoves(String baseFen, List<String> moves, int movetimeMs, int multiPv) {
        abort = false;
        List<Pv> out = new ArrayList<>();
        ChessRules.State st = ChessRules.parseFen(baseFen);
        if (st == null) return out;
        int halfStart = 0;
        String[] parts = baseFen.trim().split("\\s+");
        if (parts.length >= 5) { try { halfStart = Integer.parseInt(parts[4]); } catch (Exception ignored) {} }
        int need = (moves == null ? 0 : moves.size()) + MAXPLY + 64;
        if (need > posHash.length) growStacks(need);
        load(st, halfStart);
        if (moves != null) {
            for (String u : moves) {
                int m = findMove(u);
                if (m == 0) { load(st, halfStart); break; }       // inconsistent list: ignore history
                make(m);
            }
        }
        // history before the root only matters for repetition; the search starts at sp0
        search(Math.max(10, movetimeMs - 15), out);
        return out;
    }

    /** Convenience for tests: search a FEN with no history. */
    public List<Pv> best(String fen, int ms) { return topMoves(fen, null, ms, 1); }

    /** Move-generator self test (used by tools/EngineCheck): number of leaf nodes at this depth. */
    public synchronized long perft(String fen, int depth) {
        ChessRules.State st = ChessRules.parseFen(fen);
        if (st == null) return -1;
        load(st, 0);
        return perftRec(depth, 0);
    }

    private long perftRec(int depth, int ply) {
        if (depth == 0) return 1;
        int n = gen(ply, false);
        long total = 0;
        for (int i = 0; i < n; i++) {
            int m = mv[ply][i];
            make(m);
            if (!attacked(kingSq[idx(-side)], side)) total += perftRec(depth - 1, ply + 1);
            unmake(m);
        }
        return total;
    }

    private void growStacks(int n) {
        posHash = java.util.Arrays.copyOf(posHash, n); uCap = java.util.Arrays.copyOf(uCap, n);
        uCastle = java.util.Arrays.copyOf(uCastle, n); uEp = java.util.Arrays.copyOf(uEp, n);
        uHalf = java.util.Arrays.copyOf(uHalf, n); uPiece = java.util.Arrays.copyOf(uPiece, n);
        uKingW = java.util.Arrays.copyOf(uKingW, n); uKingB = java.util.Arrays.copyOf(uKingB, n);
    }

    // ====================================================== position setup

    private void load(ChessRules.State s, int halfClock) {
        for (int i = 0; i < 64; i++) {
            char c = s.b[i];
            int v = 0;
            switch (Character.toLowerCase(c)) {
                case 'p': v = P; break; case 'n': v = N; break; case 'b': v = B; break;
                case 'r': v = R; break; case 'q': v = Q; break; case 'k': v = K; break;
                default: v = 0;
            }
            if (c >= 'a' && c <= 'z') v = -v;
            bd[i] = v;
            if (v == K) kingSq[0] = i;
            if (v == -K) kingSq[1] = i;
        }
        side = s.whiteToMove ? 1 : -1;
        castle = (s.wK ? 1 : 0) | (s.wQ ? 2 : 0) | (s.bK ? 4 : 0) | (s.bQ ? 8 : 0);
        ep = s.ep;
        half = halfClock;
        hash = fullHash();
        sp = 0;
        posHash[0] = hash;
    }

    private long fullHash() {
        long h = 0;
        for (int i = 0; i < 64; i++) if (bd[i] != 0) h ^= ZP[bd[i] + 6][i];
        h ^= ZC[castle];
        if (ep >= 0) h ^= ZEP[ep % 8];
        if (side == -1) h ^= ZSIDE;
        return h;
    }

    /** Find the pseudo-legal move matching a UCI string and verify it is legal. */
    private int findMove(String uci) {
        if (uci == null || uci.length() < 4) return 0;
        int from = (8 - (uci.charAt(1) - '0')) * 8 + (uci.charAt(0) - 'a');
        int to = (8 - (uci.charAt(3) - '0')) * 8 + (uci.charAt(2) - 'a');
        int promo = 0;
        if (uci.length() > 4) promo = "pnbrqk".indexOf(uci.charAt(4)) + 1;
        int n = gen(MAXPLY + 3, false);
        for (int i = 0; i < n; i++) {
            int m = mv[MAXPLY + 3][i];
            if ((m & 63) == from && ((m >> 6) & 63) == to && ((m >> 12) & 7) == promo) {
                make(m);
                boolean ok = !attacked(kingSq[idx(-side)], side);
                unmake(m);
                return ok ? m : 0;
            }
        }
        return 0;
    }

    private static int idx(int color) { return color == 1 ? 0 : 1; }

    // ====================================================== make / unmake

    private void make(int m) {
        int from = m & 63, to = (m >> 6) & 63, promo = (m >> 12) & 7, flag = (m >> 15) & 7;
        int piece = bd[from], cap = bd[to];
        uPiece[sp] = piece; uCastle[sp] = castle; uEp[sp] = ep; uHalf[sp] = half;
        uKingW[sp] = kingSq[0]; uKingB[sp] = kingSq[1];
        long h = hash;
        h ^= ZC[castle];
        if (ep >= 0) h ^= ZEP[ep % 8];
        half++;
        if (piece == P || piece == -P) half = 0;
        if (flag == 1) {                                  // en passant
            int cs = side == 1 ? to + 8 : to - 8;
            cap = bd[cs];
            bd[cs] = 0;
            h ^= ZP[cap + 6][cs];
            half = 0;
        } else if (cap != 0) {
            h ^= ZP[cap + 6][to];
            half = 0;
        }
        uCap[sp] = cap;
        h ^= ZP[piece + 6][from];
        bd[from] = 0;
        int placed = promo != 0 ? side * promo : piece;
        bd[to] = placed;
        h ^= ZP[placed + 6][to];
        if (flag == 2) {                                  // castling: move the rook
            int rf, rt;
            if (to > from) { rf = from + 3; rt = from + 1; } else { rf = from - 4; rt = from - 1; }
            int rook = bd[rf];
            bd[rf] = 0; bd[rt] = rook;
            h ^= ZP[rook + 6][rf] ^ ZP[rook + 6][rt];
        }
        if (piece == K) kingSq[0] = to;
        if (piece == -K) kingSq[1] = to;
        castle &= CASTLE_MASK[from] & CASTLE_MASK[to];
        ep = -1;
        if (flag == 4) {
            int tf = to % 8;
            int enemyPawn = -side * P;
            if ((tf > 0 && bd[to - 1] == enemyPawn) || (tf < 7 && bd[to + 1] == enemyPawn)) ep = (from + to) / 2;
        }
        h ^= ZC[castle];
        if (ep >= 0) h ^= ZEP[ep % 8];
        side = -side;
        h ^= ZSIDE;
        hash = h;
        sp++;
        posHash[sp] = hash;
    }

    private void unmake(int m) {
        sp--;
        side = -side;
        int from = m & 63, to = (m >> 6) & 63, flag = (m >> 15) & 7;
        int piece = uPiece[sp], cap = uCap[sp];
        bd[from] = piece;
        bd[to] = 0;
        if (flag == 1) { bd[side == 1 ? to + 8 : to - 8] = cap; }
        else bd[to] = cap;
        if (flag == 2) {
            int rf, rt;
            if (to > from) { rf = from + 3; rt = from + 1; } else { rf = from - 4; rt = from - 1; }
            bd[rf] = bd[rt]; bd[rt] = 0;
        }
        castle = uCastle[sp]; ep = uEp[sp]; half = uHalf[sp];
        kingSq[0] = uKingW[sp]; kingSq[1] = uKingB[sp];
        hash = posHash[sp];
    }

    private void makeNull() {
        uEp[sp] = ep; uHalf[sp] = half;
        long h = hash;
        if (ep >= 0) h ^= ZEP[ep % 8];
        ep = -1;
        side = -side;
        h ^= ZSIDE;
        hash = h;
        half++;
        sp++;
        posHash[sp] = hash;
    }

    private void unmakeNull() {
        sp--;
        side = -side;
        ep = uEp[sp]; half = uHalf[sp];
        hash = posHash[sp];
    }

    // ====================================================== attacks & move generation

    /** Is square sq attacked by the side `by` (1 white, -1 black)? */
    private boolean attacked(int sq, int by) {
        int r = sq / 8, f = sq % 8;
        int pr = by == 1 ? r + 1 : r - 1;
        int pawn = by * P;
        if (pr >= 0 && pr < 8) {
            if (f > 0 && bd[pr * 8 + f - 1] == pawn) return true;
            if (f < 7 && bd[pr * 8 + f + 1] == pawn) return true;
        }
        int kn = by * N;
        for (int t : KNIGHT_TO[sq]) if (bd[t] == kn) return true;
        int kg = by * K;
        for (int t : KING_TO[sq]) if (bd[t] == kg) return true;
        int rook = by * R, bishop = by * B, queen = by * Q;
        for (int d = 0; d < 4; d++) {
            for (int t : RAY[sq][d]) {
                int p = bd[t];
                if (p == 0) continue;
                if (p == rook || p == queen) return true;
                break;
            }
        }
        for (int d = 4; d < 8; d++) {
            for (int t : RAY[sq][d]) {
                int p = bd[t];
                if (p == 0) continue;
                if (p == bishop || p == queen) return true;
                break;
            }
        }
        return false;
    }

    private static int mk(int from, int to, int promo, int flag) {
        return from | (to << 6) | (promo << 12) | (flag << 15);
    }

    /** Pseudo-legal moves of the side to move into mv[ply]; returns the count. */
    private int gen(int ply, boolean capsOnly) {
        int[] out = mv[ply];
        int n = 0;
        final int me = side;
        for (int from = 0; from < 64; from++) {
            int p = bd[from];
            if (p == 0 || (p > 0) != (me == 1)) continue;
            int kind = p * me;
            switch (kind) {
                case P: {
                    int r = from / 8, f = from % 8;
                    int dir = me == 1 ? -1 : 1;
                    int startRow = me == 1 ? 6 : 1, promoRow = me == 1 ? 0 : 7;
                    int rr = r + dir;
                    int to = rr * 8 + f;
                    if (bd[to] == 0) {
                        if (rr == promoRow) {
                            out[n++] = mk(from, to, Q, 0);
                            if (!capsOnly) { out[n++] = mk(from, to, N, 0); out[n++] = mk(from, to, R, 0); out[n++] = mk(from, to, B, 0); }
                        } else if (!capsOnly) {
                            out[n++] = mk(from, to, 0, 0);
                            if (r == startRow && bd[to + dir * 8] == 0) out[n++] = mk(from, to + dir * 8, 0, 4);
                        }
                    }
                    for (int df = -1; df <= 1; df += 2) {
                        int ff = f + df;
                        if (ff < 0 || ff > 7) continue;
                        int t = rr * 8 + ff;
                        int tp = bd[t];
                        if (tp != 0 && (tp > 0) != (me == 1)) {
                            if (rr == promoRow) {
                                out[n++] = mk(from, t, Q, 0);
                                if (!capsOnly) { out[n++] = mk(from, t, N, 0); out[n++] = mk(from, t, R, 0); out[n++] = mk(from, t, B, 0); }
                            } else out[n++] = mk(from, t, 0, 0);
                        } else if (t == ep && tp == 0) out[n++] = mk(from, t, 0, 1);
                    }
                    break;
                }
                case N:
                    for (int t : KNIGHT_TO[from]) {
                        int tp = bd[t];
                        if (tp == 0) { if (!capsOnly) out[n++] = mk(from, t, 0, 0); }
                        else if ((tp > 0) != (me == 1)) out[n++] = mk(from, t, 0, 0);
                    }
                    break;
                case K:
                    for (int t : KING_TO[from]) {
                        int tp = bd[t];
                        if (tp == 0) { if (!capsOnly) out[n++] = mk(from, t, 0, 0); }
                        else if ((tp > 0) != (me == 1)) out[n++] = mk(from, t, 0, 0);
                    }
                    if (!capsOnly) n = genCastle(out, n, from, me);
                    break;
                default: {
                    int d0 = kind == B ? 4 : 0, d1 = kind == R ? 4 : 8;
                    for (int d = d0; d < d1; d++) {
                        for (int t : RAY[from][d]) {
                            int tp = bd[t];
                            if (tp == 0) { if (!capsOnly) out[n++] = mk(from, t, 0, 0); continue; }
                            if ((tp > 0) != (me == 1)) out[n++] = mk(from, t, 0, 0);
                            break;
                        }
                    }
                }
            }
        }
        return n;
    }

    private int genCastle(int[] out, int n, int from, int me) {
        int home = me == 1 ? 60 : 4;
        if (from != home) return n;
        int ks = me == 1 ? 1 : 4, qs = me == 1 ? 2 : 8;
        if ((castle & (ks | qs)) == 0) return n;
        if (attacked(home, -me)) return n;
        int rook = me * R;
        if ((castle & ks) != 0 && bd[home + 3] == rook && bd[home + 1] == 0 && bd[home + 2] == 0
                && !attacked(home + 1, -me) && !attacked(home + 2, -me)) out[n++] = mk(home, home + 2, 0, 2);
        if ((castle & qs) != 0 && bd[home - 4] == rook && bd[home - 1] == 0 && bd[home - 2] == 0 && bd[home - 3] == 0
                && !attacked(home - 1, -me) && !attacked(home - 2, -me)) out[n++] = mk(home, home - 2, 0, 2);
        return n;
    }

    // ====================================================== evaluation

    private boolean insufficient() {
        int minors = 0;
        for (int i = 0; i < 64; i++) {
            int p = Math.abs(bd[i]);
            if (p == P || p == R || p == Q) return false;
            if (p == N || p == B) minors++;
        }
        return minors <= 1;
    }

    /** Static score from the side to move's point of view. */
    private int eval() {
        int[] wMaxRow = new int[8], bMinRow = new int[8];
        java.util.Arrays.fill(wMaxRow, -1);
        java.util.Arrays.fill(bMinRow, 8);
        int[] wPawns = new int[8], bPawns = new int[8];
        int phaseMat = 0;
        for (int i = 0; i < 64; i++) {
            int p = bd[i];
            if (p == P) { wPawns[i % 8]++; if (i / 8 > wMaxRow[i % 8]) wMaxRow[i % 8] = i / 8; }
            else if (p == -P) { bPawns[i % 8]++; if (i / 8 < bMinRow[i % 8]) bMinRow[i % 8] = i / 8; }
            else if (p != 0 && Math.abs(p) != K) phaseMat += VAL[Math.abs(p)];
        }
        int phase = Math.min(phaseMat, 4000);      // ~4000 = both sides full non-pawn material
        int score = 0;
        int wB = 0, bB = 0;
        for (int i = 0; i < 64; i++) {
            int p = bd[i];
            if (p == 0) continue;
            int r = i / 8, f = i % 8;
            if (p > 0) {
                int s = VAL[p];
                if (p == K) s = (PST_KM[i] * phase + PST_KE[i] * (4000 - phase)) / 4000;
                else s += PST[p][i];
                if (p == P) {
                    int minAhead = 8;
                    for (int ff = Math.max(0, f - 1); ff <= Math.min(7, f + 1); ff++) minAhead = Math.min(minAhead, bMinRow[ff]);
                    if (minAhead >= r) s += PASSED[6 - r];
                    if (wPawns[f] > 1) s -= 12;
                } else if (p == R) {
                    if (wPawns[f] == 0) s += bPawns[f] == 0 ? 18 : 9;
                } else if (p == B) wB++;
                score += s;
            } else {
                int a = -p;
                int mi = i ^ 56;
                int s = VAL[a];
                if (a == K) s = (PST_KM[mi] * phase + PST_KE[mi] * (4000 - phase)) / 4000;
                else s += PST[a][mi];
                if (a == P) {
                    int maxAhead = -1;
                    for (int ff = Math.max(0, f - 1); ff <= Math.min(7, f + 1); ff++) maxAhead = Math.max(maxAhead, wMaxRow[ff]);
                    if (maxAhead <= r) s += PASSED[r - 1];
                    if (bPawns[f] > 1) s -= 12;
                } else if (a == R) {
                    if (bPawns[f] == 0) s += wPawns[f] == 0 ? 18 : 9;
                } else if (a == B) bB++;
                score -= s;
            }
        }
        if (wB >= 2) score += 30;
        if (bB >= 2) score -= 30;
        score += 8 * side;                              // tempo
        return side == 1 ? score : -score;
    }

    // ====================================================== search

    private void checkTime() {
        if (abort || System.nanoTime() > deadline) stop = true;
    }

    private boolean repetition() {
        int lim = Math.max(0, sp - half);
        for (int i = sp - 2; i >= lim; i -= 2) if (posHash[i] == hash) return true;
        return false;
    }

    private void search(int budgetMs, List<Pv> out) {
        nodes = 0;
        stop = false;
        long t0 = System.nanoTime();
        deadline = t0 + budgetMs * 1_000_000L;
        for (int[] k : killer) { k[0] = 0; k[1] = 0; }
        for (int[] h : history) java.util.Arrays.fill(h, 0);
        rootDepthDone = 0;
        final int base = sp;

        // legal root moves
        int n = gen(0, false);
        int[] roots = new int[n];
        int rc = 0;
        for (int i = 0; i < n; i++) {
            int m = mv[0][i];
            make(m);
            boolean ok = !attacked(kingSq[idx(-side)], side);
            unmake(m);
            if (ok) roots[rc++] = m;
        }
        if (rc == 0) return;                                   // mate or stalemate
        int bestMove = roots[0], bestScore = 0;
        if (rc == 1) {
            // forced: still report an evaluation from a short search
            deadline = t0 + Math.min(budgetMs, 120) * 1_000_000L;
        }
        int[] rootScore = new int[rc];

        for (int depth = 1; depth <= 64; depth++) {
            int alpha = -INF, beta = INF;
            int iterBest = 0, iterScore = -INF;
            // best move of the previous iteration first
            for (int i = 0; i < rc; i++) if (roots[i] == bestMove) { int t = roots[0]; roots[0] = roots[i]; roots[i] = t; break; }
            for (int i = 0; i < rc; i++) {
                int m = roots[i];
                make(m);
                int score;
                if (i == 0) score = -negamax(depth - 1, -beta, -alpha, 1, true);
                else {
                    score = -negamax(depth - 1, -alpha - 1, -alpha, 1, true);
                    if (score > alpha && !stop) score = -negamax(depth - 1, -beta, -alpha, 1, true);
                }
                unmake(m);
                if (stop) break;
                if (score > iterScore) {
                    iterScore = score; iterBest = m;
                    if (score > alpha) alpha = score;
                    // commit at once: the previous best was searched first, so a later move that
                    // beats it has been searched completely
                    bestMove = m; bestScore = score;
                }
            }
            if (stop && iterBest == 0 && depth > 1) break;
            if (!stop) rootDepthDone = depth;
            if (stop) break;
            if (rc == 1 && depth >= 6) break;
            long el = System.nanoTime() - t0;
            if (el > (deadline - t0) * 0.55) break;               // next depth will not finish
            if (Math.abs(bestScore) > MATE - 200 && depth >= (MATE - Math.abs(bestScore)) + 1) break;
        }
        sp = base;                                               // safety
        out.add(toPv(bestMove, bestScore));
    }

    private Pv toPv(int m, int score) {
        String uci = ChessRules.squareName(m & 63) + ChessRules.squareName((m >> 6) & 63);
        int promo = (m >> 12) & 7;
        if (promo != 0) uci += "nbrq".charAt(promo - 2);
        if (Math.abs(score) > MATE - 200) {
            int plies = MATE - Math.abs(score);
            int moves = (plies + 1) / 2;
            return new Pv(uci, score > 0 ? 100000 - moves : -100000 + moves, true);
        }
        return new Pv(uci, score, false);
    }

    private int negamax(int depth, int alpha, int beta, int ply, boolean nullOk) {
        if ((++nodes & 1023) == 0) checkTime();
        if (stop) return 0;
        if (half >= 100 || repetition() || insufficient()) return 0;
        alpha = Math.max(alpha, -MATE + ply);
        beta = Math.min(beta, MATE - ply - 1);
        if (alpha >= beta) return alpha;
        if (ply >= MAXPLY - 2) return eval();

        boolean inCheck = attacked(kingSq[idx(side)], -side);
        if (inCheck) depth++;
        if (depth <= 0) return quiesce(alpha, beta, ply);

        final boolean pvNode = beta - alpha > 1;
        final int slot = (int) (hash & ((1 << TT_BITS) - 1));
        int ttm = 0;
        if (ttKey[slot] == hash) {
            ttm = ttMove[slot];
            if (!pvNode && ttDepth[slot] >= depth) {
                int s = ttScore[slot];
                if (s > MATE - 200) s -= ply; else if (s < -MATE + 200) s += ply;
                int fl = ttFlag[slot];
                if (fl == 1 || (fl == 2 && s >= beta) || (fl == 3 && s <= alpha)) return s;
            }
        }

        int staticEval = 0;
        if (!inCheck && !pvNode) {
            staticEval = eval();
            // reverse futility
            if (depth <= 3 && staticEval - 120 * depth >= beta && Math.abs(beta) < MATE - 200) return staticEval;
            // null move
            if (nullOk && depth >= 3 && staticEval >= beta && hasPieces(side)) {
                makeNull();
                int sc0 = -negamax(depth - 1 - 2 - (depth > 6 ? 1 : 0), -beta, -beta + 1, ply + 1, false);
                unmakeNull();
                if (stop) return 0;
                if (sc0 >= beta) return sc0 >= MATE - 200 ? beta : sc0;
            }
        }

        int n = gen(ply, false);
        int[] ml = mv[ply], sl = sc[ply];
        for (int i = 0; i < n; i++) sl[i] = orderScore(ml[i], ttm, ply);

        int best = -INF, bestMove = 0, legal = 0;
        int origAlpha = alpha;
        for (int i = 0; i < n; i++) {
            // selection sort step
            int bi = i;
            for (int j = i + 1; j < n; j++) if (sl[j] > sl[bi]) bi = j;
            if (bi != i) { int t = ml[i]; ml[i] = ml[bi]; ml[bi] = t; t = sl[i]; sl[i] = sl[bi]; sl[bi] = t; }
            int m = ml[i];
            int to = (m >> 6) & 63;
            boolean quiet = bd[to] == 0 && ((m >> 12) & 7) == 0 && ((m >> 15) & 7) != 1;
            make(m);
            if (attacked(kingSq[idx(-side)], side)) { unmake(m); continue; }
            legal++;
            boolean givesCheck = attacked(kingSq[idx(side)], -side);
            int score;
            if (legal == 1) score = -negamax(depth - 1, -beta, -alpha, ply + 1, true);
            else {
                int red = 0;
                if (depth >= 3 && legal > 4 && quiet && !inCheck && !givesCheck) red = legal > 10 ? 2 : 1;
                score = -negamax(depth - 1 - red, -alpha - 1, -alpha, ply + 1, true);
                if (score > alpha && red > 0 && !stop) score = -negamax(depth - 1, -alpha - 1, -alpha, ply + 1, true);
                if (score > alpha && score < beta && !stop) score = -negamax(depth - 1, -beta, -alpha, ply + 1, true);
            }
            unmake(m);
            if (stop) return 0;
            if (score > best) {
                best = score; bestMove = m;
                if (score > alpha) {
                    alpha = score;
                    if (alpha >= beta) {
                        if (quiet) {
                            if (killer[ply][0] != m) { killer[ply][1] = killer[ply][0]; killer[ply][0] = m; }
                            history[idx(-side)][m & 4095] += depth * depth;
                        }
                        break;
                    }
                }
            }
        }
        if (legal == 0) return inCheck ? -MATE + ply : 0;

        int flag = best >= beta ? 2 : (best > origAlpha ? 1 : 3);
        int store = best;
        if (store > MATE - 200) store += ply; else if (store < -MATE + 200) store -= ply;
        if (ttKey[slot] != hash || depth >= ttDepth[slot] || flag == 1) {
            ttKey[slot] = hash; ttMove[slot] = bestMove; ttScore[slot] = (short) store;
            ttDepth[slot] = (byte) Math.min(depth, 100); ttFlag[slot] = (byte) flag;
        }
        return best;
    }

    private boolean hasPieces(int color) {
        for (int i = 0; i < 64; i++) {
            int p = bd[i] * color;
            if (p == N || p == B || p == R || p == Q) return true;
        }
        return false;
    }

    private int orderScore(int m, int ttm, int ply) {
        if (m == ttm) return 1_000_000;
        int from = m & 63, to = (m >> 6) & 63, promo = (m >> 12) & 7, flag = (m >> 15) & 7;
        int victim = flag == 1 ? P : Math.abs(bd[to]);
        int s = 0;
        if (victim != 0) {
            s = 100_000 + VAL[victim] * 10 - VAL[Math.abs(bd[from])] / 10;
            // losing captures (big piece takes defended small piece) are tried later
            if (VAL[Math.abs(bd[from])] > VAL[victim] + 50 && attacked(to, -side)) s -= 90_000;
        } else if (promo != 0) s = 95_000 + VAL[promo];
        else if (killer[ply][0] == m) s = 80_000;
        else if (killer[ply][1] == m) s = 79_000;
        else s = history[idx(side)][m & 4095];
        return s;
    }

    private int quiesce(int alpha, int beta, int ply) {
        if ((++nodes & 1023) == 0) checkTime();
        if (stop) return 0;
        if (ply >= MAXPLY - 1) return eval();
        boolean inCheck = attacked(kingSq[idx(side)], -side);
        int best = -INF;
        if (!inCheck) {
            int stand = eval();
            if (stand >= beta) return stand;
            if (stand + 1000 < alpha) return alpha;           // even a queen cannot help
            best = stand;
            if (stand > alpha) alpha = stand;
        }
        int n = gen(ply, !inCheck);
        int[] ml = mv[ply], sl = sc[ply];
        for (int i = 0; i < n; i++) {
            int m = ml[i];
            int victim = ((m >> 15) & 7) == 1 ? P : Math.abs(bd[(m >> 6) & 63]);
            sl[i] = VAL[victim] * 10 - VAL[Math.abs(bd[m & 63])] / 10 + (((m >> 12) & 7) != 0 ? 800 : 0);
        }
        int legal = 0;
        for (int i = 0; i < n; i++) {
            int bi = i;
            for (int j = i + 1; j < n; j++) if (sl[j] > sl[bi]) bi = j;
            if (bi != i) { int t = ml[i]; ml[i] = ml[bi]; ml[bi] = t; t = sl[i]; sl[i] = sl[bi]; sl[bi] = t; }
            int m = ml[i];
            if (!inCheck) {
                int victim = ((m >> 15) & 7) == 1 ? P : Math.abs(bd[(m >> 6) & 63]);
                if (best + VAL[victim] + 200 < alpha && ((m >> 12) & 7) == 0) continue;   // delta pruning
            }
            make(m);
            if (attacked(kingSq[idx(-side)], side)) { unmake(m); continue; }
            legal++;
            int score = -quiesce(-beta, -alpha, ply + 1);
            unmake(m);
            if (stop) return 0;
            if (score > best) {
                best = score;
                if (score > alpha) { alpha = score; if (alpha >= beta) break; }
            }
        }
        if (inCheck && legal == 0) return -MATE + ply;
        return best;
    }
}
