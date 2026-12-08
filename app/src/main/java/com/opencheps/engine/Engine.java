package com.opencheps.engine;

import java.util.List;

/** Something that can pick a move: Stockfish (native) or the built-in Java engine. */
public interface Engine {
    /**
     * @param baseFen    position the move list starts from
     * @param moves      UCI moves played since baseFen (may be empty / null). They give the
     *                   engine repetition and 50-move-rule knowledge.
     * @param movetimeMs think time
     * @param multiPv    only 1 is used by the app
     * @return best lines, empty when there is no legal move
     */
    List<Pv> topMoves(String baseFen, List<String> moves, int movetimeMs, int multiPv) throws Exception;

    /** Stop the running search as soon as possible (its answer will be ignored). Thread-safe. */
    void abortSearch();

    void stop();

    /** Short name for the status line. */
    String name();
}
