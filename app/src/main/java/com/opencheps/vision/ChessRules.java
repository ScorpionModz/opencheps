package com.opencheps.vision;

import java.util.ArrayList;
import java.util.List;

/**
 * Minimal chess rules (no Android dependencies, so it can be tested on a desktop JVM).
 *
 * Boards are char[64], White's point of view, index = row * 8 + file, row 0 = rank 8,
 * '.' = empty, upper case = White, lower case = Black.
 *
 * What it is for: the screen reader only ever sees piece placement. To know WHOSE TURN it
 * is, and to follow an opponent that answers before we looked (two moves between two
 * frames), we replay legal moves until the placement matches what is on screen.
 */
public final class ChessRules {

    private ChessRules() {}

    public static final class State {
        public final char[] b;
        public final boolean whiteToMove;
        public final boolean wK, wQ, bK, bQ;      // castling rights
        public final int ep;                      // en-passant target square, -1 if none

        public State(char[] b, boolean whiteToMove, boolean wK, boolean wQ,
                     boolean bK, boolean bQ, int ep) {
            this.b = b; this.whiteToMove = whiteToMove;
            this.wK = wK; this.wQ = wQ; this.bK = bK; this.bQ = bQ; this.ep = ep;
        }
    }

    public static final class Move {
        public final int from, to;
        public final char promo;                  // 0 or one of q r b n (lower case)
        public Move(int from, int to, char promo) { this.from = from; this.to = to; this.promo = promo; }
    }

    /** A legal move sequence that turns one position into another (see explainMoves). */
    public static final class Explained {
        public final State end;                    // position after the last move
        public final List<State> before = new ArrayList<>();   // position before each move
        public final List<Move> moves = new ArrayList<>();
        Explained(State end) { this.end = end; }
    }

    // ---------------------------------------------------------------- basics

    private static boolean isWhite(char c) { return c >= 'A' && c <= 'Z'; }
    private static boolean isBlack(char c) { return c >= 'a' && c <= 'z'; }
    private static boolean mine(char c, boolean white) { return white ? isWhite(c) : isBlack(c); }
    private static boolean theirs(char c, boolean white) { return white ? isBlack(c) : isWhite(c); }

    public static boolean samePlacement(char[] a, char[] b) {
        for (int i = 0; i < 64; i++) if (a[i] != b[i]) return false;
        return true;
    }

    /** Convert the screen-oriented grid (row 0 = top of screen) to a White-POV board. */
    public static char[] fromGrid(char[][] grid, boolean whiteAtBottom) {
        char[] out = new char[64];
        for (int r = 0; r < 8; r++) {
            for (int f = 0; f < 8; f++) {
                char c = grid[r][f] == 0 ? '.' : grid[r][f];
                if (whiteAtBottom) out[r * 8 + f] = c;
                else out[(7 - r) * 8 + (7 - f)] = c;
            }
        }
        return out;
    }

    /** Inverse of {@link #fromGrid}: White-POV board to the screen-oriented grid. */
    public static char[][] toGrid(char[] b, boolean whiteAtBottom) {
        char[][] g = new char[8][8];
        for (int r = 0; r < 8; r++) {
            for (int f = 0; f < 8; f++) {
                g[r][f] = whiteAtBottom ? b[r * 8 + f] : b[(7 - r) * 8 + (7 - f)];
            }
        }
        return g;
    }

    /** Same position, other side to move (en passant is dropped: it no longer applies). */
    public static State withTurn(State s, boolean whiteToMove) {
        return new State(s.b, whiteToMove, s.wK, s.wQ, s.bK, s.bQ, -1);
    }

    /** Is the square attacked by the given colour? */
    public static boolean attacked(char[] b, int sq, boolean byWhite) {
        int r = sq / 8, f = sq % 8;
        // pawns: a white pawn on (r+1, f+-1) attacks (r, f); a black pawn on (r-1, f+-1) does
        int pr = byWhite ? r + 1 : r - 1;
        char pawn = byWhite ? 'P' : 'p';
        if (pr >= 0 && pr < 8) {
            if (f > 0 && b[pr * 8 + f - 1] == pawn) return true;
            if (f < 7 && b[pr * 8 + f + 1] == pawn) return true;
        }
        char knight = byWhite ? 'N' : 'n';
        int[][] kn = {{1,2},{2,1},{-1,2},{-2,1},{1,-2},{2,-1},{-1,-2},{-2,-1}};
        for (int[] d : kn) {
            int rr = r + d[0], ff = f + d[1];
            if (rr >= 0 && rr < 8 && ff >= 0 && ff < 8 && b[rr * 8 + ff] == knight) return true;
        }
        char king = byWhite ? 'K' : 'k', queen = byWhite ? 'Q' : 'q';
        char rook = byWhite ? 'R' : 'r', bishop = byWhite ? 'B' : 'b';
        for (int dr = -1; dr <= 1; dr++) {
            for (int df = -1; df <= 1; df++) {
                if (dr == 0 && df == 0) continue;
                boolean diagonal = dr != 0 && df != 0;
                int rr = r + dr, ff = f + df;
                boolean first = true;
                while (rr >= 0 && rr < 8 && ff >= 0 && ff < 8) {
                    char c = b[rr * 8 + ff];
                    if (c != '.') {
                        if (c == queen || c == (diagonal ? bishop : rook)) return true;
                        if (first && c == king) return true;
                        break;
                    }
                    first = false;
                    rr += dr; ff += df;
                }
            }
        }
        return false;
    }

    public static boolean inCheck(char[] b, boolean white) {
        char king = white ? 'K' : 'k';
        for (int i = 0; i < 64; i++) if (b[i] == king) return attacked(b, i, !white);
        return false;
    }

    /** Exactly one king each, no pawns on the back ranks, side NOT to move not in check. */
    public static boolean isLegalPosition(State s) {
        int wk = 0, bk = 0;
        for (int i = 0; i < 64; i++) {
            char c = s.b[i];
            if (c == 'K') wk++; else if (c == 'k') bk++;
            if ((c == 'P' || c == 'p') && (i < 8 || i >= 56)) return false;
        }
        if (wk != 1 || bk != 1) return false;
        if (inCheck(s.b, !s.whiteToMove)) return false;
        return true;
    }

    /**
     * Whose turn the placement alone proves, if anything does: the side in check must be
     * the side to move (the other side cannot have left its king attacked).
     * @return TRUE = White to move, FALSE = Black to move, null = cannot tell / impossible
     */
    public static Boolean turnFromChecks(char[] b) {
        boolean w = inCheck(b, true), k = inCheck(b, false);
        if (w == k) return null;
        return w;
    }

    /** Castling rights implied by king and rooks standing on their home squares. */
    public static boolean[] guessCastling(char[] b) {
        boolean wK = b[60] == 'K' && b[63] == 'R';
        boolean wQ = b[60] == 'K' && b[56] == 'R';
        boolean bK = b[4] == 'k' && b[7] == 'r';
        boolean bQ = b[4] == 'k' && b[0] == 'r';
        return new boolean[]{wK, wQ, bK, bQ};
    }

    // ------------------------------------------------------------ move gen

    public static List<Move> legalMoves(State s) {
        List<Move> out = new ArrayList<>(48);
        boolean white = s.whiteToMove;
        char[] b = s.b;
        for (int from = 0; from < 64; from++) {
            char c = b[from];
            if (!mine(c, white)) continue;
            int r = from / 8, f = from % 8;
            switch (Character.toLowerCase(c)) {
                case 'p': genPawn(s, from, r, f, white, out); break;
                case 'n': genStep(b, from, r, f, white, out,
                        new int[][]{{1,2},{2,1},{-1,2},{-2,1},{1,-2},{2,-1},{-1,-2},{-2,-1}}); break;
                case 'k': genStep(b, from, r, f, white, out,
                        new int[][]{{1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1}});
                          genCastle(s, from, white, out); break;
                case 'b': genSlide(b, from, r, f, white, out, new int[][]{{1,1},{1,-1},{-1,1},{-1,-1}}); break;
                case 'r': genSlide(b, from, r, f, white, out, new int[][]{{1,0},{-1,0},{0,1},{0,-1}}); break;
                case 'q': genSlide(b, from, r, f, white, out,
                        new int[][]{{1,1},{1,-1},{-1,1},{-1,-1},{1,0},{-1,0},{0,1},{0,-1}}); break;
                default: break;
            }
        }
        // drop moves that leave our own king attacked
        List<Move> legal = new ArrayList<>(out.size());
        for (Move m : out) {
            State n = apply(s, m);
            if (!inCheck(n.b, white)) legal.add(m);
        }
        return legal;
    }

    private static void genStep(char[] b, int from, int r, int f, boolean white,
                                List<Move> out, int[][] deltas) {
        for (int[] d : deltas) {
            int rr = r + d[0], ff = f + d[1];
            if (rr < 0 || rr > 7 || ff < 0 || ff > 7) continue;
            char t = b[rr * 8 + ff];
            if (mine(t, white)) continue;
            out.add(new Move(from, rr * 8 + ff, (char) 0));
        }
    }

    private static void genSlide(char[] b, int from, int r, int f, boolean white,
                                 List<Move> out, int[][] dirs) {
        for (int[] d : dirs) {
            int rr = r + d[0], ff = f + d[1];
            while (rr >= 0 && rr < 8 && ff >= 0 && ff < 8) {
                char t = b[rr * 8 + ff];
                if (mine(t, white)) break;
                out.add(new Move(from, rr * 8 + ff, (char) 0));
                if (t != '.') break;
                rr += d[0]; ff += d[1];
            }
        }
    }

    private static void genPawn(State s, int from, int r, int f, boolean white, List<Move> out) {
        char[] b = s.b;
        int dir = white ? -1 : 1;
        int startRow = white ? 6 : 1;
        int promoRow = white ? 0 : 7;
        int rr = r + dir;
        if (rr < 0 || rr > 7) return;
        if (b[rr * 8 + f] == '.') {
            addPawnMove(from, rr * 8 + f, rr == promoRow, out);
            if (r == startRow && b[(r + 2 * dir) * 8 + f] == '.') {
                out.add(new Move(from, (r + 2 * dir) * 8 + f, (char) 0));
            }
        }
        for (int df = -1; df <= 1; df += 2) {
            int ff = f + df;
            if (ff < 0 || ff > 7) continue;
            int to = rr * 8 + ff;
            if (theirs(b[to], white)) addPawnMove(from, to, rr == promoRow, out);
            else if (to == s.ep && b[to] == '.') out.add(new Move(from, to, (char) 0));
        }
    }

    private static void addPawnMove(int from, int to, boolean promo, List<Move> out) {
        if (!promo) { out.add(new Move(from, to, (char) 0)); return; }
        for (char p : new char[]{'q', 'r', 'b', 'n'}) out.add(new Move(from, to, p));
    }

    private static void genCastle(State s, int from, boolean white, List<Move> out) {
        char[] b = s.b;
        int home = white ? 60 : 4;
        if (from != home) return;
        if (attacked(b, home, !white)) return;
        char rook = white ? 'R' : 'r';
        boolean ks = white ? s.wK : s.bK;
        boolean qs = white ? s.wQ : s.bQ;
        if (ks && b[home + 3] == rook && b[home + 1] == '.' && b[home + 2] == '.'
                && !attacked(b, home + 1, !white) && !attacked(b, home + 2, !white)) {
            out.add(new Move(home, home + 2, (char) 0));
        }
        if (qs && b[home - 4] == rook && b[home - 1] == '.' && b[home - 2] == '.' && b[home - 3] == '.'
                && !attacked(b, home - 1, !white) && !attacked(b, home - 2, !white)) {
            out.add(new Move(home, home - 2, (char) 0));
        }
    }

    public static State apply(State s, Move m) {
        char[] b = s.b.clone();
        char piece = b[m.from];
        boolean white = isWhite(piece);
        boolean pawn = piece == 'P' || piece == 'p';
        boolean capture = b[m.to] != '.';

        b[m.from] = '.';
        b[m.to] = m.promo != 0 ? (white ? Character.toUpperCase(m.promo) : m.promo) : piece;

        // en passant capture removes the pawn behind the target square
        if (pawn && m.to == s.ep && !capture && (m.from % 8) != (m.to % 8)) {
            b[white ? m.to + 8 : m.to - 8] = '.';
        }
        // castling moves the rook
        if ((piece == 'K' || piece == 'k') && Math.abs(m.to - m.from) == 2) {
            if (m.to > m.from) { b[m.from + 1] = b[m.from + 3]; b[m.from + 3] = '.'; }
            else               { b[m.from - 1] = b[m.from - 4]; b[m.from - 4] = '.'; }
        }

        boolean wK = s.wK, wQ = s.wQ, bK = s.bK, bQ = s.bQ;
        if (piece == 'K') { wK = false; wQ = false; }
        if (piece == 'k') { bK = false; bQ = false; }
        if (m.from == 63 || m.to == 63) wK = false;
        if (m.from == 56 || m.to == 56) wQ = false;
        if (m.from == 7  || m.to == 7)  bK = false;
        if (m.from == 0  || m.to == 0)  bQ = false;

        int ep = -1;
        if (pawn && Math.abs(m.to - m.from) == 16) {
            int mid = (m.from + m.to) / 2;
            int tr = m.to / 8, tf = m.to % 8;
            char enemyPawn = white ? 'p' : 'P';
            boolean capturable = (tf > 0 && b[tr * 8 + tf - 1] == enemyPawn)
                    || (tf < 7 && b[tr * 8 + tf + 1] == enemyPawn);
            if (capturable) ep = mid;
        }
        return new State(b, !s.whiteToMove, wK, wQ, bK, bQ, ep);
    }

    // ------------------------------------------------------------- explain

    /**
     * Find the shortest sequence (1..maxPlies legal moves, starting with the side to move in
     * {@code from}) that turns {@code from} into the placement {@code target}.
     * Used to follow "I moved, the bot already answered" between two frames.
     * @return the resulting state (so castling rights / en passant / turn are exact), or null
     */
    public static State explain(State from, char[] target, int maxPlies) {
        return explain(from, target, maxPlies, false);
    }

    /**
     * Same as above; with {@code tolerant} a sequence is also accepted when exactly one square
     * holds the right colour but a different piece type on screen (the classic knight/pawn
     * mix-up of the screen reader). The returned state holds the TRUE pieces, so it repairs
     * the misread instead of copying it. An exact match anywhere always wins over a tolerant one.
     */
    public static State explain(State from, char[] target, int maxPlies, boolean tolerant) {
        Explained e = explainMoves(from, target, maxPlies, tolerant);
        return e == null ? null : e.end;
    }

    /**
     * Like {@link #explain} but also returns WHICH moves were played (so the app can say what
     * the opponent just played and keep a move list for the engine: repetition, 50-move rule).
     */
    public static Explained explainMoves(State from, char[] target, int maxPlies, boolean tolerant) {
        for (int plies = 1; plies <= maxPlies; plies++) {
            Explained hit = search(from, target, plies, 0, new ArrayList<State>(), new ArrayList<Move>());
            if (hit != null) return hit;
        }
        if (!tolerant) return null;
        for (int plies = 1; plies <= maxPlies; plies++) {
            Explained hit = search(from, target, plies, 1, new ArrayList<State>(), new ArrayList<Move>());
            if (hit != null) return hit;
        }
        return null;
    }

    /**
     * What the screen shows, explained from the tracked position, for BOTH possible sides to
     * move (our idea of whose turn it is can be a guess after a re-sync).
     * The SHORTEST explanation wins, whichever side it starts with: a single Black move must
     * not lose against "White plays Nf3, Black plays ...e5, White plays Ng1" just because
     * we believed it was White's turn. On equal length the tracked side comes first and an
     * exact placement beats one that needs a one-square piece-type repair.
     */
    public static Explained explainEither(State tracked, char[] target, int maxPlies) {
        return explainEither(tracked, target, maxPlies, 1);
    }

    /**
     * Same, tolerating up to maxSoft misread piece TYPES (same colour) on top of the moves. Fewer moves
     * come first, then fewer misreads, so a clean explanation always beats a noisy one.
     */
    public static Explained explainEither(State tracked, char[] target, int maxPlies, int maxSoft) {
        return explainEitherRaw(tracked, target, maxPlies, maxSoft);
    }

    private static Explained explainEitherRaw(State tracked, char[] target, int maxPlies, int maxSoft) {
        State flipped = withTurn(tracked, !tracked.whiteToMove);
        for (int plies = 1; plies <= maxPlies; plies++) {
            for (int soft = 0; soft <= maxSoft; soft++) {
                if (soft == 0) {                                   // exact placement: any hit is THE answer
                    Explained hit = search(tracked, target, plies, 0, new ArrayList<State>(), new ArrayList<Move>());
                    if (hit != null) return hit;
                    hit = search(flipped, target, plies, 0, new ArrayList<State>(), new ArrayList<Move>());
                    if (hit != null) return hit;
                    continue;
                }
                // With misreads allowed two different positions can fit the screen equally well. Guessing
                // would silently follow the wrong game; refuse instead (the caller re-syncs a moment later).
                List<Explained> found = new ArrayList<>();
                collect(tracked, target, plies, soft, new ArrayList<State>(), new ArrayList<Move>(), found);
                collect(flipped, target, plies, soft, new ArrayList<State>(), new ArrayList<Move>(), found);
                if (found.isEmpty()) continue;
                Explained first = found.get(0);
                for (Explained other : found) if (!samePlacement(other.end.b, first.end.b)) return null;
                return first;
            }
        }
        return null;
    }

    /** Like search() but gathers matches, stopping as soon as two DIFFERENT end positions have been seen. */
    private static void collect(State s, char[] target, int depth, int maxSoft,
                                List<State> beforePath, List<Move> path, List<Explained> out) {
        for (Move m : legalMoves(s)) {
            if (distinct(out) >= 2) return;
            State n = apply(s, m);
            beforePath.add(s); path.add(m);
            if (depth == 1) {
                if (softMatch(n.b, target, maxSoft)) {
                    Explained e = new Explained(n);
                    e.before.addAll(beforePath);
                    e.moves.addAll(path);
                    out.add(e);
                }
            } else {
                collect(n, target, depth - 1, maxSoft, beforePath, path, out);
            }
            beforePath.remove(beforePath.size() - 1);
            path.remove(path.size() - 1);
        }
    }

    private static int distinct(List<Explained> l) {
        int d = 0;
        for (int i = 0; i < l.size(); i++) {
            boolean seen = false;
            for (int j = 0; j < i; j++) if (samePlacement(l.get(i).end.b, l.get(j).end.b)) { seen = true; break; }
            if (!seen) d++;
        }
        return d;
    }

    private static Explained search(State s, char[] target, int depth, int maxSoft,
                                    List<State> beforePath, List<Move> path) {
        for (Move m : legalMoves(s)) {
            State n = apply(s, m);
            beforePath.add(s); path.add(m);
            if (depth == 1) {
                if (maxSoft > 0 ? softMatch(n.b, target, maxSoft) : samePlacement(n.b, target)) {
                    Explained e = new Explained(n);
                    e.before.addAll(beforePath);
                    e.moves.addAll(path);
                    return e;
                }
            } else {
                Explained hit = search(n, target, depth - 1, maxSoft, beforePath, path);
                if (hit != null) return hit;
            }
            beforePath.remove(beforePath.size() - 1);
            path.remove(path.size() - 1);
        }
        return null;
    }

    /** At most ONE square differs, and only in piece type (same colour, both occupied). */
    /** Equal, or different only by "soft" differences: same colour, other piece type, at most maxSoft squares. */
    private static boolean softMatch(char[] a, char[] t, int maxSoft) {
        int soft = 0;
        for (int i = 0; i < 64; i++) {
            if (a[i] == t[i]) continue;
            if (a[i] == '.' || t[i] == '.') return false;
            if (isWhite(a[i]) != isWhite(t[i])) return false;
            if (++soft > maxSoft) return false;
        }
        return true;
    }

    /**
     * How do two placements differ? -1 when some difference is NOT a piece-type misread (a piece
     * appeared / vanished / changed colour); otherwise the number of squares whose piece differs only
     * in type (0 = identical). A position that differs from the tracked one ONLY by type misreads
     * cannot be a move (a move always empties a square), so it is pure reading noise.
     */
    public static int softDifferences(char[] tracked, char[] screen) {
        int soft = 0;
        for (int i = 0; i < 64; i++) {
            if (tracked[i] == screen[i]) continue;
            if (tracked[i] == '.' || screen[i] == '.') return -1;
            if (isWhite(tracked[i]) != isWhite(screen[i])) return -1;
            soft++;
        }
        return soft;
    }

    // ------------------------------------------------------------- notation

    public static String squareName(int sq) {
        return "" + (char) ('a' + sq % 8) + (8 - sq / 8);
    }

    public static String uci(Move m) {
        return squareName(m.from) + squareName(m.to) + (m.promo != 0 ? String.valueOf(m.promo) : "");
    }

    /** The legal move with this UCI text in this position, or null. */
    public static Move parseUci(State s, String uci) {
        if (uci == null || uci.length() < 4) return null;
        for (Move m : legalMoves(s)) if (uci(m).equals(uci.trim())) return m;
        return null;
    }

    /** Standard algebraic notation (Nf3, exd5, O-O, e8=Q+, Qh5#). */
    public static String san(State s, Move m) {
        char piece = s.b[m.from];
        char kind = Character.toUpperCase(piece);
        boolean capture = s.b[m.to] != '.' || (kind == 'P' && m.to == s.ep && m.from % 8 != m.to % 8);
        StringBuilder sb = new StringBuilder();
        if (kind == 'K' && Math.abs(m.to - m.from) == 2) {
            sb.append(m.to > m.from ? "O-O" : "O-O-O");
        } else {
            if (kind == 'P') {
                if (capture) sb.append((char) ('a' + m.from % 8)).append('x');
            } else {
                sb.append(kind);
                boolean sameFile = false, sameRank = false, other = false;
                for (Move o : legalMoves(s)) {
                    if (o.to != m.to || o.from == m.from || s.b[o.from] != piece) continue;
                    other = true;
                    if (o.from % 8 == m.from % 8) sameFile = true;
                    if (o.from / 8 == m.from / 8) sameRank = true;
                }
                if (other) {
                    if (!sameFile) sb.append((char) ('a' + m.from % 8));
                    else if (!sameRank) sb.append(8 - m.from / 8);
                    else sb.append(squareName(m.from));
                }
                if (capture) sb.append('x');
            }
            sb.append(squareName(m.to));
            if (m.promo != 0) sb.append('=').append(Character.toUpperCase(m.promo));
        }
        State n = apply(s, m);
        if (inCheck(n.b, n.whiteToMove)) sb.append(legalMoves(n).isEmpty() ? '#' : '+');
        return sb.toString();
    }

    // ----------------------------------------------------------------- FEN

    public static String toFen(State s) {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < 8; r++) {
            int run = 0;
            for (int f = 0; f < 8; f++) {
                char c = s.b[r * 8 + f];
                if (c == '.') { run++; continue; }
                if (run > 0) { sb.append(run); run = 0; }
                sb.append(c);
            }
            if (run > 0) sb.append(run);
            if (r < 7) sb.append('/');
        }
        sb.append(s.whiteToMove ? " w " : " b ");
        String c = (s.wK ? "K" : "") + (s.wQ ? "Q" : "") + (s.bK ? "k" : "") + (s.bQ ? "q" : "");
        sb.append(c.isEmpty() ? "-" : c).append(' ');
        if (s.ep >= 0) sb.append((char) ('a' + s.ep % 8)).append(8 - s.ep / 8);
        else sb.append('-');
        return sb.append(" 0 1").toString();
    }

    /**
     * Parse a FEN (the placement and side to move are required; castling / en passant / clocks
     * are optional). Returns null if it is not a legal, playable position.
     */
    public static State parseFen(String fen) {
        if (fen == null) return null;
        String[] p = fen.trim().split("\\s+");
        if (p.length < 1) return null;
        String[] rows = p[0].split("/");
        if (rows.length != 8) return null;
        char[] b = new char[64];
        for (int r = 0; r < 8; r++) {
            int f = 0;
            for (char c : rows[r].toCharArray()) {
                if (c >= '1' && c <= '8') {
                    for (int k = 0; k < c - '0'; k++) { if (f >= 8) return null; b[r * 8 + f++] = '.'; }
                } else if ("KQRBNPkqrbnp".indexOf(c) >= 0) {
                    if (f >= 8) return null;
                    b[r * 8 + f++] = c;
                } else return null;
            }
            if (f != 8) return null;
        }
        boolean white = true;
        if (p.length >= 2) {
            if (p[1].equals("w")) white = true;
            else if (p[1].equals("b")) white = false;
            else return null;
        }
        boolean wK, wQ, bK, bQ;
        if (p.length >= 3) {
            String c = p[2];
            wK = c.contains("K"); wQ = c.contains("Q"); bK = c.contains("k"); bQ = c.contains("q");
            // a right is only meaningful if king and rook are really there
            boolean[] g = guessCastling(b);
            wK &= g[0]; wQ &= g[1]; bK &= g[2]; bQ &= g[3];
        } else {
            boolean[] g = guessCastling(b);
            wK = g[0]; wQ = g[1]; bK = g[2]; bQ = g[3];
        }
        int ep = -1;
        if (p.length >= 4 && p[3].length() == 2 && p[3].charAt(0) >= 'a' && p[3].charAt(0) <= 'h') {
            int file = p[3].charAt(0) - 'a';
            int rank = p[3].charAt(1) - '0';
            if (rank == 3 || rank == 6) ep = (8 - rank) * 8 + file;
        }
        State s = new State(b, white, wK, wQ, bK, bQ, ep);
        return isLegalPosition(s) ? s : null;
    }
}
