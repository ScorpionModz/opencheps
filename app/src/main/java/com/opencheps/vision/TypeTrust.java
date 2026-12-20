package com.opencheps.vision;

import java.util.ArrayList;
import java.util.List;

/**
 * Which piece TYPES of the tracked position can be trusted, and how much?
 *
 *  VERIFIED (0)  from the starting position or from following moves (a knight that moved stays a knight,
 *                whatever the classifier says about it later). Never changed by what the screen shows.
 *  ADOPTED  (1)  read from the screen and confirmed by 2 identical frames. Can still be corrected, but only
 *                by a longer run (4) of identical frames that agree on another type.
 *  READ     (2)  only read from the screen once: after a re-sync, when joining a game in progress, or a
 *                promotion (a queen read as a bishop looks exactly like an under-promotion). Corrected by
 *                2 identical frames.
 *
 * Why: a screen that differs from the tracked position only by piece types is treated as reading noise
 * and ignored (a move always empties a square). That is right for verified types and wrong for types that
 * were themselves only read - a wrongly read type would otherwise be frozen in for the rest of the game.
 * Pure logic, unit-tested on a desktop.
 */
public final class TypeTrust {
    public static final int VERIFIED = 0, ADOPTED = 1, READ = 2;
    private final byte[] level;

    private TypeTrust(byte[] l) { this.level = l; }

    public static TypeTrust allVerified() { return new TypeTrust(new byte[64]); }

    /** Everything was read from the screen (joining a game in progress). */
    public static TypeTrust allUnverified(ChessRules.State s) {
        byte[] l = new byte[64];
        for (int i = 0; i < 64; i++) if (s.b[i] != '.') l[i] = READ;
        return new TypeTrust(l);
    }

    public int levelAt(int sq) { return level[sq]; }
    public boolean isUnverified(int sq) { return level[sq] != VERIFIED; }

    public int unverifiedCount() { int n = 0; for (byte b : level) if (b != VERIFIED) n++; return n; }

    /** Unverified squares in SCREEN order (row*8+file as the screen shows it): these are re-read every frame, never cached. */
    public boolean[] screenMask(boolean whiteAtBottom) {
        boolean[] m = new boolean[64];
        for (int i = 0; i < 64; i++) m[whiteAtBottom ? i : 63 - i] = level[i] != VERIFIED;
        return m;
    }

    /** The trust after following these moves: it travels with the piece; a promotion is a guess. */
    public TypeTrust afterMoves(ChessRules.Explained x) {
        byte[] u = level.clone();
        for (int i = 0; i < x.moves.size(); i++) {
            ChessRules.State before = x.before.get(i);
            ChessRules.Move m = x.moves.get(i);
            char piece = before.b[m.from];
            byte flag = u[m.from];
            u[m.from] = VERIFIED;
            u[m.to] = flag;
            char kind = Character.toLowerCase(piece);
            if (kind == 'p' && m.from % 8 != m.to % 8 && before.b[m.to] == '.') {          // en passant: the captured pawn leaves
                u[(m.from / 8) * 8 + m.to % 8] = VERIFIED;
            }
            if (kind == 'k' && Math.abs(m.to - m.from) == 2) {                              // castling: the rook comes along
                int row = m.from / 8;
                int rookFrom = row * 8 + (m.to > m.from ? 7 : 0), rookTo = row * 8 + (m.to > m.from ? 5 : 3);
                u[rookTo] = u[rookFrom]; u[rookFrom] = VERIFIED;
            }
            if (m.promo != 0) u[m.to] = READ;                                               // queen vs misread: unverified
        }
        return new TypeTrust(u);
    }

    /**
     * After a re-sync: types that did not change keep their trust; everything the screen had to supply is
     * READ. Without a prior (joining mid-game) everything is.
     */
    public static TypeTrust afterResync(ChessRules.State prior, TypeTrust priorTrust, ChessRules.State now) {
        if (prior == null) return allUnverified(now);
        byte[] u = new byte[64];
        for (int i = 0; i < 64; i++) {
            if (now.b[i] == '.') continue;
            if (now.b[i] == prior.b[i]) u[i] = priorTrust == null ? VERIFIED : priorTrust.level[i];
            else u[i] = READ;
        }
        return new TypeTrust(u);
    }

    /** Squares where the screen disagrees with the tracked piece TYPE (same colour) and that type is not verified. */
    public int[] correctable(char[] tracked, char[] screen) {
        List<Integer> l = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            if (tracked[i] == screen[i] || tracked[i] == '.' || screen[i] == '.') continue;
            if (Character.isUpperCase(tracked[i]) != Character.isUpperCase(screen[i])) continue;
            if (level[i] != VERIFIED) l.add(i);
        }
        int[] r = new int[l.size()];
        for (int i = 0; i < r.length; i++) r[i] = l.get(i);
        return r;
    }

    /** How many identical frames must agree before these squares may change type (the most demanding one counts). */
    public int framesNeeded(int[] squares) {
        int need = 2;
        for (int sq : squares) if (level[sq] == ADOPTED) need = Math.max(need, 4);
        return need;
    }

    /** These squares now carry a type that the screen agreed on: ADOPTED (weaker than VERIFIED). */
    public TypeTrust adopted(int[] squares) {
        byte[] u = level.clone();
        for (int sq : squares) u[sq] = ADOPTED;
        return new TypeTrust(u);
    }
}
