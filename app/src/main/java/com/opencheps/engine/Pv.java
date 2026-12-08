package com.opencheps.engine;

/** One engine answer: best move (UCI) and its score. */
public final class Pv {
    public final String uci;
    public final int cp;          // centipawns, or 100000 - m / -100000 + m for mate in m moves
    public final boolean mate;
    public Pv(String uci, int cp, boolean mate) {
        this.uci = uci; this.cp = cp; this.mate = mate;
    }
}
