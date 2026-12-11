package com.opencheps.engine;

import com.opencheps.vision.ChessRules;

import java.util.ArrayList;
import java.util.List;

/**
 * Carballo (pure Java) always on board, Stockfish (native) optional:
 *
 *  - Stockfish mode:  1. QUICK - Carballo answers in ~150 ms so an arrow appears at once;
 *                     2. FINAL - Stockfish thinks for the full time and its answer replaces it;
 *                     3. SAFETY NET - if Stockfish errors, dies, or names a move that is not legal
 *                        in the tracked position, Carballo's move is used (always a sound move).
 *  - Carballo mode:   the same quick/final flow with Carballo as both (quick short search, then
 *                     the full-length one); no Stockfish needed.
 *
 * The engines are NOT averaged or voted: the primary is stronger, a vote would only weaken it.
 * There is no third engine: the old built-in Java engine was removed in favour of Carballo.
 */
public final class HybridEngine implements Engine {

    /** Called with the quick answer while the main engine is still thinking. */
    public interface QuickListener { void onQuick(List<Pv> quick); }

    private static final int QUICK_MS = 150;

    private final CarballoEngine carballo;
    private volatile Engine stockfish;                 // null = Carballo mode
    private volatile String lastSource = "Carballo";
    private volatile Exception stockfishError;
    private volatile boolean aborted;
    private volatile boolean stockfishFailed;          // last search had to fall back

    public HybridEngine(CarballoEngine carballo, Engine stockfishOrNull) {
        if (carballo == null) throw new IllegalArgumentException("Carballo is required");
        this.carballo = carballo;
        this.stockfish = stockfishOrNull;
    }

    /** Use Stockfish (or null for Carballo only). The previous Stockfish process is stopped. */
    public void setStockfish(Engine sf) {
        Engine old = this.stockfish;
        this.stockfish = sf;
        stockfishFailed = false;
        if (old != null && old != sf) { try { old.stop(); } catch (Exception ignored) {} }
    }

    public boolean hasStockfish() { return stockfish != null; }
    public boolean lastSearchFellBack() { return stockfishFailed; }

    /** The error that made the last search fall back, once (then cleared); null if none. */
    public Exception takeStockfishError() { Exception e = stockfishError; stockfishError = null; return e; }

    /** Name of whoever produced the last answer. */
    @Override public String name() { return lastSource; }

    @Override
    public List<Pv> topMoves(String baseFen, List<String> moves, int ms, int multiPv) throws Exception {
        return topMoves(baseFen, moves, ms, multiPv, null);
    }

    public List<Pv> topMoves(String baseFen, List<String> moves, int ms, int multiPv,
                             QuickListener quickListener) throws Exception {
        aborted = false;
        stockfishError = null;
        stockfishFailed = false;
        Engine main = stockfish != null ? stockfish : carballo;

        // 1. quick answer (short Carballo search)
        List<Pv> quick = carballo.topMoves(baseFen, moves, Math.min(QUICK_MS, Math.max(40, ms / 4)), 1);
        if (quickListener != null && !quick.isEmpty() && !aborted) quickListener.onQuick(quick);
        if (aborted) { lastSource = "Carballo"; return quick; }     // position changed: do not think on

        // 2. the main answer
        List<Pv> fin;
        try {
            fin = main.topMoves(baseFen, moves, ms, multiPv);
        } catch (Exception e) {
            if (main == carballo) throw e;                          // nothing left to fall back to
            stockfishError = e;
            stockfishFailed = true;
            lastSource = "Carballo (Stockfish failed)";
            return quick;
        }

        // 3. validate: legal in THIS position?
        if (fin == null || fin.isEmpty()) {
            if (aborted || quick.isEmpty()) { lastSource = main.name(); return quick; }   // aborted, or really no legal move
            lastSource = "Carballo";
            return quick;
        }
        ChessRules.State st = replay(baseFen, moves);
        if (st == null || ChessRules.parseUci(st, fin.get(0).uci) == null) {
            stockfishFailed = main != carballo;
            lastSource = main == carballo ? "Carballo" : "Carballo (Stockfish move rejected)";
            return quick;       // empty when Carballo also finds no legal move (mate / stalemate)
        }
        lastSource = main.name();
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
        aborted = true;
        carballo.abortSearch();
        Engine sf = stockfish;
        if (sf != null) sf.abortSearch();
    }

    @Override public void stop() {
        aborted = true;
        carballo.stop();
        Engine sf = stockfish;
        if (sf != null) sf.stop();
    }
}
