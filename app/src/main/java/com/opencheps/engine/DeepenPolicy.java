package com.opencheps.engine;

/**
 * "Keep thinking while I decide": after the first arrow is shown the engine goes on analysing the same
 * position for a few seconds. What should happen with what it finds? Pure logic, unit-tested.
 *
 *  - same move, other score  -> only refresh the evaluation (no arrow change, no flicker)
 *  - another move            -> a longer search is the better informed one: show it ...
 *      ... but never trade a forced win for something that is not, never accept a LONGER mate,
 *      and change the arrow at most twice for one position (no flip-flopping between two near-equal moves).
 */
public final class DeepenPolicy {
    public enum Action { IGNORE, UPDATE_EVAL, REPLACE_MOVE }

    public static final int MAX_CHANGES = 2;

    private DeepenPolicy() {}

    /**
     * @param shown        what is on the screen now
     * @param deeper       what the longer search found (may be null)
     * @param changesSoFar how many times the arrow of THIS position was already replaced
     */
    public static Action decide(Pv shown, Pv deeper, int changesSoFar) {
        if (shown == null || deeper == null) return Action.IGNORE;
        if (deeper.uci.equals(shown.uci)) {
            return (deeper.cp == shown.cp && deeper.mate == shown.mate) ? Action.IGNORE : Action.UPDATE_EVAL;
        }
        boolean shownWin = shown.mate && shown.cp > 0;
        boolean deeperWin = deeper.mate && deeper.cp > 0;
        if (shownWin && !deeperWin) return Action.IGNORE;                       // a forced mate is not given up
        if (shownWin && deeperWin && deeper.cp < shown.cp) return Action.IGNORE; // never a longer mate (cp = 100000 - moves)
        if (changesSoFar >= MAX_CHANGES && !deeperWin) return Action.IGNORE;     // no flip-flopping
        return Action.REPLACE_MOVE;
    }

    /** How long the extra search may run: a few times the normal think time, within sensible bounds. */
    public static int deepMillis(int thinkMs) {
        int ms = thinkMs * 4;
        if (ms < thinkMs + 2500) ms = thinkMs + 2500;
        return Math.min(9000, ms);
    }
}
