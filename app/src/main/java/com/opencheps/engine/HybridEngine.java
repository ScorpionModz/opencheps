package com.opencheps.engine;

import com.opencheps.vision.ChessRules;

import java.util.ArrayList;
import java.util.List;

/*
 *  ◆ 𝕯𝕖𝕧.𝕊𝕔𝕆𝕽𝕡𝕀𝕆𝕹
 *
 *       ╱|、
 *      (˚ˎ 。7
 *       |、˜〵
 *       じしˍ,)ノ
 *
 *  Crafted, not copied.
 *  Precision is the standard.
 *
 *  © SCORPION MODZ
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
        List<Pv> r = search(baseFen, moves, ms, multiPv, quickListener);
        if (r.isEmpty() && !aborted) {
            // Carballo (like most engines) names no move in a position that is already drawn by rule
            // (king v king, ...) even though legal moves exist. Do not claim "no legal move" then.
            ChessRules.State st = replay(baseFen, moves);
            if (st != null) {
                List<ChessRules.Move> legal = ChessRules.legalMoves(st);
                if (!legal.isEmpty()) {
                    lastSource = "Carballo (drawn position)";
                    List<Pv> fb = new ArrayList<>();
                    fb.add(new Pv(ChessRules.uci(legal.get(0)), 0, false));
                    return fb;
                }
            }
        }
        return r;
    }

    private List<Pv> search(String baseFen, List<String> moves, int ms, int multiPv,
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

    /**
     * Go on thinking about the SAME position with the main engine for longer (no quick phase, no fallback):
     * the search starts with everything the first search left in the hash table. Returns empty when aborted,
     * when the engine fails or when it names a move that is not legal here.
     */
    public List<Pv> deepen(String baseFen, List<String> moves, int ms) {
        if (aborted) return new ArrayList<>();
        Engine main = stockfish != null ? stockfish : carballo;
        try {
            List<Pv> r = main.topMoves(baseFen, moves, ms, 1);
            if (aborted || r == null || r.isEmpty()) return new ArrayList<>();
            ChessRules.State st = replay(baseFen, moves);
            if (st == null || ChessRules.parseUci(st, r.get(0).uci) == null) return new ArrayList<>();
            return r;
        } catch (Exception e) {
            return new ArrayList<>();                 // the first answer is already on screen: nothing to fall back to
        }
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
