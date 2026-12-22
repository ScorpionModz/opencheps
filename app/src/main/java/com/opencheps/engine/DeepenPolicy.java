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
        // Always accept a newly found mate (winning line).
        if (deeperWin) return Action.REPLACE_MOVE;
        // Large eval jump toward a win (≥ +150 cp) is worth showing.
        if (!shown.mate && deeper.cp - shown.cp >= 150) return Action.REPLACE_MOVE;
        if (changesSoFar >= MAX_CHANGES) return Action.IGNORE;
        return Action.REPLACE_MOVE;
    }


    /**
     * Extra thinking after the first arrow is shown.
     * Capped under 1 minute so a decisive (mate / winning) move still arrives
     * while the user is looking at the board.
     */
    public static int deepMillis(int thinkMs) {
        int ms = Math.max(thinkMs * 5, thinkMs + 4000);
        return Math.min(45000, ms);   // max 45 s — still well under 1 minute
    }
}
