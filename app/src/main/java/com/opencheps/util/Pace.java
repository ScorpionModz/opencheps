package com.opencheps.util;

/**
 * Game speed profiles. In a 1-minute game the whole budget is about a second per move, so the delay between
 * "the opponent moved" and "the arrow is on screen" is what counts:
 *
 *   delay = polling (finding the change) + confirmation (a second identical frame, so a piece that is still
 *           sliding is never taken for a move) + engine think time.
 *
 * BULLET  polls every 110 ms, thinks 250 ms (Stockfish) / 450 ms (Carballo), no quick-then-better first
 *         answer and no "keep thinking" (the arrow must not change under your hand): ~0.4-0.6 s in total.
 * BLITZ   polls every 180 ms, thinks 600 / 900 ms, same stable single answer.
 * CLASSIC the default behaviour: your think-time slider, a quick first arrow replaced by the final one, and
 *         "keep thinking while I decide".
 * While a change is waiting for its confirmation every profile polls every 60 ms.
 */
public enum Pace {
    BULLET("bullet", 110, false, false, 250, 450),
    BLITZ("blitz", 180, false, false, 600, 900),
    CLASSIC("classic", 420, true, true, -1, -1);

    /** How often to look at the screen while nothing is pending. */
    public final long samplePeriodMs;
    /** Show a very quick first arrow (short Carballo search) and replace it by the main engine's answer. */
    public final boolean quickFirst;
    /** May the engine go on thinking after the first answer (user setting) and change the arrow? */
    public final boolean mayDeepen;
    public final String id;
    private final int stockfishMs, carballoMs;

    /** Poll interval while a change is waiting to be confirmed by a second identical frame. */
    public static final long PENDING_PERIOD_MS = 60;

    Pace(String id, long period, boolean quickFirst, boolean mayDeepen, int sf, int cb) {
        this.id = id; this.samplePeriodMs = period; this.quickFirst = quickFirst; this.mayDeepen = mayDeepen;
        this.stockfishMs = sf; this.carballoMs = cb;
    }

    /** Think time for one move. Classic uses the user's slider (Carballo gets a little extra wall time). */
    public int thinkMs(boolean carballo, int sliderMs) {
        if (this == CLASSIC) return carballo ? Math.min(4500, sliderMs + 350) : sliderMs;
        return carballo ? carballoMs : stockfishMs;
    }

    /** Next poll delay: quick while a change is waiting to be confirmed, else the profile's period. */
    public long nextDelayMs(boolean changePending) {
        return changePending ? Math.min(samplePeriodMs, PENDING_PERIOD_MS) : samplePeriodMs;
    }

    public static Pace of(String id) {
        for (Pace p : values()) if (p.id.equals(id)) return p;
        return CLASSIC;
    }
}
