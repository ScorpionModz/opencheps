package com.opencheps.engine;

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
public final class DeepenPolicy {
    public enum Action { IGNORE, UPDATE_EVAL, REPLACE_MOVE }

    /** At most this many move replacements per position (no flip-flopping). */
    public static final int MAX_CHANGES = 3;

    private DeepenPolicy() {}


    public static Action decide(Pv shown, Pv deeper, int changesSoFar) {
        if (shown == null || deeper == null) return Action.IGNORE;
        if (deeper.uci.equals(shown.uci)) {
            return (deeper.cp == shown.cp && deeper.mate == shown.mate) ? Action.IGNORE : Action.UPDATE_EVAL;
        }
        boolean shownWin = shown.mate && shown.cp > 0;
        boolean deeperWin = deeper.mate && deeper.cp > 0;
        // Never replace a forced mate with a non-mate.
        if (shownWin && !deeperWin) return Action.IGNORE;
        // Prefer a faster mate (smaller mate-in-N).
        if (shownWin && deeperWin && deeper.cp < shown.cp) return Action.IGNORE;
        // Always accept a newly found mate (winning line) — mates are decisive, not flip-flops.
        if (deeperWin) return Action.REPLACE_MOVE;
        // Cap ordinary move changes so the arrow does not thrash.
        if (changesSoFar >= MAX_CHANGES) return Action.IGNORE;
        return Action.REPLACE_MOVE;
    }


    /**
     * Extra thinking after the first arrow is shown.
     * 4× the initial think time, at least +2.5 s, at most 9 s.
     */
    public static int deepMillis(int thinkMs) {
        int ms = Math.max(thinkMs * 4, thinkMs + 2500);
        return Math.min(45000, ms);
    }
}
