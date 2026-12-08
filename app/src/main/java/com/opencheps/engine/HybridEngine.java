package com.opencheps.engine;

import com.opencheps.vision.ChessRules;

import java.util.ArrayList;
import java.util.List;

/**
 * Stockfish + the built-in engine working together:
 *  1. QUICK: the built-in engine answers in ~150 ms, so an arrow appears at once;
 *  2. FINAL: Stockfish thinks for the full time and its (much stronger) answer replaces it;
 *  3. SAFETY NET: if Stockfish errors, dies, or names a move that is not legal in the tracked
 *     position, the built-in engine's move is used instead - so there is always a sound move.
 * The two are NOT averaged or voted: Stockfish is far stronger, a vote would only weaken it.
 */
public final class HybridEngine implements Engine {

    /** Called with the quick answer while the primary engine is still thinking. */
    public interface QuickListener { void onQuick(List<Pv> quick); }

    private volatile Engine primary;
    private final BuiltinEngine backup = new BuiltinEngine();
    private volatile String lastSource = "Built-in";
    private volatile Exception primaryError;
    private static final int QUICK_MS = 150;

    public HybridEngine(Engine primary) { this.primary = primary; }

    /** Replace the primary engine; the old one (a dead or hung process) is stopped. */
    public void setPrimary(Engine p) {
        Engine old = this.primary;
        this.primary = p;
        if (old != null && old != p) { try { old.stop(); } catch (Exception ignored) {} }
    }
    public boolean hasPrimary() { return primary != null; }

    /** The error that made the last search fall back, once (then cleared); null if none. */
    public Exception takePrimaryError() { Exception e = primaryError; primaryError = null; return e; }

    @Override public String name() { return lastSource; }

    @Override
    public List<Pv> topMoves(String baseFen, List<String> moves, int ms, int multiPv) throws Exception {
        return topMoves(baseFen, moves, ms, multiPv, null);
    }

    public List<Pv> topMoves(String baseFen, List<String> moves, int ms, int multiPv,
                             QuickListener quickListener) throws Exception {
        primaryError = null;
        Engine p = primary;
        if (p == null) {
            lastSource = "Built-in";
            return backup.topMoves(baseFen, moves, ms, 1);
        }
        // 1. quick answer
        List<Pv> quick = backup.topMoves(baseFen, moves, Math.min(QUICK_MS, Math.max(40, ms / 4)), 1);
        if (quickListener != null && !quick.isEmpty()) quickListener.onQuick(quick);
        // 2. the strong answer
        List<Pv> fin;
        try {
            fin = p.topMoves(baseFen, moves, ms, multiPv);
        } catch (Exception e) {
            primaryError = e;
            lastSource = "Built-in (Stockfish failed)";
            return quick;
        }
        // 3. validate: legal in THIS position?
        if (fin == null || fin.isEmpty()) {
            if (quick.isEmpty()) { lastSource = "Stockfish"; return new ArrayList<>(); }   // really no legal move
            // Stockfish says nothing but the backup found a move: trust it only if it is legal
            lastSource = "Built-in";
            return quick;
        }
        ChessRules.State st = replay(baseFen, moves);
        if (st == null || ChessRules.parseUci(st, fin.get(0).uci) == null) {
            lastSource = "Built-in (Stockfish move rejected)";
            return quick;     // empty when the built-in engine also finds no legal move (mate / stalemate)
        }
        lastSource = "Stockfish";
        return fin;
    }

    private static ChessRules.State replay(String baseFen, List<String> moves) {
        ChessRules.State s = ChessRules.parseFen(baseFen);
        if (s == null) return null;
        if (moves != null) {
            for (String u : moves) {
                ChessRules.Move m = ChessRules.parseUci(s, u);
                if (m == null) return null;
                s = ChessRules.apply(s, m);
            }
        }
        return s;
    }

    @Override public void abortSearch() {
        backup.abortSearch();
        Engine p = primary;
        if (p != null) p.abortSearch();
    }

    @Override public void stop() {
        backup.stop();
        Engine p = primary;
        if (p != null) p.stop();
    }
}
