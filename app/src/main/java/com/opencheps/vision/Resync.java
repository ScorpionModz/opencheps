package com.opencheps.vision;

/**
 * Work out the position (and, if possible, whose turn it is) from what the screen shows when the
 * move tracker has lost the thread - after a popup, a fast exchange, several misreads, or when the app
 * is started in the middle of a game. Pure logic (no Android) so it is unit-tested on a desktop.
 *
 * What makes it forgiving:
 *  - the position the tracker already knows ("prior") repairs piece-TYPE misreads: a square the screen
 *    shows as a bishop where the prior has a knight of the same colour is kept as the prior's knight;
 *  - a board shown the other way up (the user picked the wrong colour) is recognised: if the position
 *    is impossible as read but valid turned 180 degrees, it was just the other way up;
 *  - the side to move comes from checks, then from the last-move highlight, otherwise it stays unknown
 *    (the caller waits for the next move or guesses after a pause).
 */
public final class Resync {

    public static final class Result {
        /** The position (White POV placement); side to move is a placeholder when whiteToMove is null. */
        public final ChessRules.State state;
        /** true / false when known, null when only the next move will tell. */
        public final Boolean whiteToMove;
        /** The screen had to be turned 180 degrees: the board is the other way up than assumed. */
        public final boolean flipped;
        /** Piece types taken from the prior because the screen disagreed only in type. */
        public final int repairedSquares;
        Result(ChessRules.State st, Boolean w, boolean flipped, int repaired) {
            this.state = st; this.whiteToMove = w; this.flipped = flipped; this.repairedSquares = repaired;
        }
    }

    /** More pieces than this vanishing between two looks at the board means "covered", not "captured". */
    public static final int MAX_PLAUSIBLE_CAPTURES = 1;

    private Resync() {}

    static int countPieces(char[] p) { int n = 0; for (char c : p) if (c != '.') n++; return n; }

    /**
     * @param screenWhitePov placement read from the screen as White-POV (index = row*8+file, row 0 = rank 8)
     * @param prior          the position the tracker believed (may be null)
     * @param moverHint      who just moved according to the last-move highlight: true = White, false = Black,
     *                       null = unknown
     * @return null when no legal position can be made from the screen
     */
    public static Result resolve(char[] screenWhitePov, ChessRules.State prior, Boolean moverHint) {
        // Pieces only ever disappear through captures, and the move explainer already follows up to 3 plies. When it
        // failed AND the screen shows 2 or more pieces fewer than the position we track, something (a popup, an ad,
        // a dialog) is almost certainly covering the board. Wait for it to go away instead of adopting a board with
        // holes in it. (Pressing Recalibrate has no prior and always accepts what is there.)
        if (prior != null && countPieces(prior.b) - countPieces(screenWhitePov) > MAX_PLAUSIBLE_CAPTURES) return null;
        char[] turned = new char[64];
        for (int i = 0; i < 64; i++) turned[i] = screenWhitePov[63 - i];
        // Without a prior (the app was started in the middle of a game) the pawns tell which way up the
        // board is: White's pawns sit lower on the screen than Black's. Measured on 3,491 real game
        // positions: 0 wrong "upside-down" calls, ~77 % of upside-down boards recognised.
        boolean turnFirst = prior == null && looksUpsideDown(screenWhitePov);
        if (!turnFirst) {
            Result r = resolveOne(screenWhitePov, prior, moverHint, false);
            if (r != null) return r;
        }
        // Impossible as read (or clearly upside-down): maybe the board is the other way up.
        Result t = resolveOne(turned, null, moverHint, true);   // a prior in the other orientation is useless here
        if (t != null) return t;
        return turnFirst ? resolveOne(screenWhitePov, prior, moverHint, false) : null;
    }

    /**
     * Pawn-direction test, deliberately strict because a wrong "upside-down" call would flip the colour in the
     * middle of a game: at least 8 pawns and 20 pieces on the board (early game / middlegame, where the pawn
     * structure is unmistakable) and White's pawns clearly nearer the TOP of the screen than Black's.
     * Measured on 8,941 positions from games (many with random moves, to get odd pawn structures):
     * 0 wrong calls in 4,721 eligible correctly-oriented boards, ~70 % of upside-down ones recognised.
     * (The first version - 4 pawns, score < -12 - made 27 wrong calls in 7,897: late endgames with far advanced
     * pawns on both sides look "upside-down".) In endgames the board is only turned when it is impossible as read.
     */
    public static boolean looksUpsideDown(char[] wp) {
        int score = 0, pawns = 0, pieces = 0;
        for (int i = 0; i < 64; i++) {
            if (wp[i] != '.') pieces++;
            int row = i / 8;
            if (wp[i] == 'P') { score += row; pawns++; }
            else if (wp[i] == 'p') { score -= row; pawns++; }
        }
        return pawns >= 8 && pieces >= 20 && score < -20;
    }

    private static Result resolveOne(char[] wp, ChessRules.State prior, Boolean moverHint, boolean flipped) {
        // 1) prior-assisted repair of type misreads
        if (prior != null) {
            char[] fixed = wp.clone();
            int repaired = 0;
            boolean hard = false;
            for (int i = 0; i < 64; i++) {
                if (wp[i] == prior.b[i]) continue;
                if (wp[i] != '.' && prior.b[i] != '.' && Character.isUpperCase(wp[i]) == Character.isUpperCase(prior.b[i])) {
                    fixed[i] = prior.b[i]; repaired++;
                } else hard = true;
            }
            if (repaired > 0) {
                Result viaPrior = build(fixed, moverHint, flipped, repaired);
                if (viaPrior != null) return viaPrior;
            }
        }
        return build(wp, moverHint, flipped, 0);
    }

    private static Result build(char[] wp, Boolean moverHint, boolean flipped, int repaired) {
        if (!FenBuilder.validate(ChessRules.toGrid(wp, true)).ok) return null;
        boolean[] cr = ChessRules.guessCastling(wp);
        ChessRules.State asWhite = new ChessRules.State(wp, true,  cr[0], cr[1], cr[2], cr[3], -1);
        ChessRules.State asBlack = new ChessRules.State(wp, false, cr[0], cr[1], cr[2], cr[3], -1);
        boolean whiteOk = ChessRules.isLegalPosition(asWhite);
        boolean blackOk = ChessRules.isLegalPosition(asBlack);
        if (!whiteOk && !blackOk) return null;                      // both kings attacked: a misread
        Boolean whiteMoves = null;
        if (whiteOk != blackOk) whiteMoves = whiteOk;               // the side in check must be to move
        else if (moverHint != null) whiteMoves = !moverHint;        // the side that just moved is NOT to move
        return new Result(whiteMoves != null && !whiteMoves ? asBlack : asWhite, whiteMoves, flipped, repaired);
    }
}
