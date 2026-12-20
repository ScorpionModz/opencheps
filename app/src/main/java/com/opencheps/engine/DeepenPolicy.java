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

    public static final int MAX_CHANGES = 2;

    private DeepenPolicy() {}


    public static Action decide(Pv shown, Pv deeper, int changesSoFar) {
        if (shown == null || deeper == null) return Action.IGNORE;
        if (deeper.uci.equals(shown.uci)) {
            return (deeper.cp == shown.cp && deeper.mate == shown.mate) ? Action.IGNORE : Action.UPDATE_EVAL;
        }
        boolean shownWin = shown.mate && shown.cp > 0;
        boolean deeperWin = deeper.mate && deeper.cp > 0;
        if (shownWin && !deeperWin) return Action.IGNORE;                       
        if (shownWin && deeperWin && deeper.cp < shown.cp) return Action.IGNORE; 
        if (changesSoFar >= MAX_CHANGES && !deeperWin) return Action.IGNORE;     
        return Action.REPLACE_MOVE;
    }


    public static int deepMillis(int thinkMs) {
        int ms = thinkMs * 4;
        if (ms < thinkMs + 2500) ms = thinkMs + 2500;
        return Math.min(9000, ms);
    }
}
