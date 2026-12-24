package com.opencheps.engine;

import com.alonsoruibal.chess.Board;
import com.alonsoruibal.chess.Config;
import com.alonsoruibal.chess.Move;
import com.alonsoruibal.chess.log.Logger;
import com.alonsoruibal.chess.search.SearchEngine;
import com.alonsoruibal.chess.search.SearchParameters;

import java.util.ArrayList;
import java.util.List;

/**
 * Carballo pure-Java chess engine (~2400 Elo) for OpenCheps. Used both as a user-selectable
 * engine and as the helper inside {@link HybridEngine} (instant first arrow + legal-move
 * safety net when Stockfish is missing, crashes or names a bad move).
 *
 * Implements the same contract as {@link StockfishEngine}:
 *   - Input:  base FEN + optional UCI move list (repetitions / 50-move) + think time
 *   - Output: list of {@link Pv} with UCI move + centipawn/mate score
 *   - abortSearch() stops the current think as soon as possible
 *
 * No native library. Search runs on the caller thread (OpenCheps already uses
 * a dedicated engine HandlerThread).
 */
public final class CarballoEngine implements Engine {

    private final Object lock = new Object();
    private SearchEngine se;
    private volatile boolean aborted;

    /** Default: 48 MB transposition table (Carballo as the main engine). */
    public CarballoEngine() { this(48); }

    /** @param hashMb transposition-table size in MB (use ~16 when Carballo is only the helper engine) */
    public CarballoEngine(int hashMb) {
        Logger.noLog = true;
        Config cfg = new Config();
        cfg.setUseBook(false);       // no opening book asset bundled
        cfg.setPonder(false);
        // Stronger defaults for phone: more hash helps iterative deepening between moves
        cfg.transpositionTableSize = hashMb; // MB
        cfg.evaluator = "complete";
        se = new SearchEngine(cfg);
        se.init();
    }

    @Override
    public String name() {
        return "Carballo";
    }

    /**
     * Same signature Stockfish uses. OpenCheps passes:
     *   baseFen  = game start / last resync FEN
     *   moves    = UCI moves played since baseFen (may be null/empty)
     *   movetimeMs = think time from the slider
     *   multiPv  = always 1 in this app
     */
    @Override
    public List<Pv> topMoves(String baseFen, List<String> moves, int movetimeMs, int multiPv)
            throws Exception {
        synchronized (lock) {
            if (se == null) throw new IllegalStateException("Carballo stopped");
            aborted = false;

            Board board = se.getBoard();
            // Rebuild the exact position OpenCheps is tracking
            board.setFen(baseFen);
            if (moves != null) {
                for (String u : moves) {
                    if (u == null || u.isEmpty() || "0000".equals(u) || "none".equalsIgnoreCase(u)) {
                        continue;
                    }
                    int m = Move.getFromString(board, u, true);
                    if (m == Move.NONE || !board.doMove(m)) {
                        // History does not match a legal path — return empty so Hybrid falls back
                        return new ArrayList<>();
                    }
                }
            }

            // Exactly the time asked for (the caller decides any extra time for Carballo; the
            // quick-answer phase of HybridEngine relies on a short search really being short).
            int think = Math.max(30, movetimeMs);
            SearchParameters sp = SearchParameters.get(think);
            // Blocks until search ends or abortSearch() zeroes the time limit
            se.go(sp);

            if (aborted) return new ArrayList<>();

            int best = se.getBestMove();
            if (best == Move.NONE) return new ArrayList<>();

            String uci = Move.toString(best);
            if (uci == null || uci.isEmpty() || "none".equals(uci)) return new ArrayList<>();

            int score = se.getBestMoveScore();
            // Carballo mate scores sit near ±30000; map to OpenCheps' mate convention
            boolean mate = Math.abs(score) > 29000;
            int cp;
            if (mate) {
                int dist = Math.max(1, (30000 - Math.abs(score) + 1) / 2);
                cp = score > 0 ? (100000 - dist) : (-100000 + dist);
            } else {
                cp = score; // already centipawns from White's perspective in Carballo? 
                            // Search scores are from side-to-move. OpenCheps treats cp as
                            // "good for the side that just got this PV" the same way Stockfish does.
            }

            List<Pv> out = new ArrayList<>(1);
            out.add(new Pv(uci, cp, mate));
            return out;
        }
    }

    @Override
    public void abortSearch() {
        aborted = true;
        SearchEngine s = se;
        if (s != null) {
            try {
                s.stop(); // sets stop flag + thinkToTime=0 so the search exits
            } catch (Throwable ignored) {}
        }
    }

    @Override
    public void stop() {
        abortSearch();
        synchronized (lock) {
            if (se != null) {
                try { se.destroy(); } catch (Throwable ignored) {}
                se = null;
            }
        }
    }
}
