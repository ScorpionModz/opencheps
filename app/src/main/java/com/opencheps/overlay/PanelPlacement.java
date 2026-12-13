package com.opencheps.overlay;

/**
 * Where should the floating panel go, and should it be a card or a small bubble?
 * Pure arithmetic (no Android classes) so it can be tested on a desktop.
 *
 * The result depends ONLY on the geometry passed in (not on what was shown before, except for
 * a small slack that stops a card that barely fits from flipping to a bubble and back):
 * calling it again with its own result must give the same result, otherwise the panel
 * "blinks" between two states.
 */
public final class PanelPlacement {

    public static final class Result {
        public final int x, y;
        public final boolean bubble;
        Result(int x, int y, boolean bubble) { this.x = x; this.y = y; this.bubble = bubble; }
        @Override public String toString() { return (bubble ? "bubble" : "card") + "@" + x + "," + y; }
    }

    /** Board rectangle in screen pixels, or null when it is not known. */
    public static final class Board {
        public final int left, top, right, bottom;
        public Board(int l, int t, int r, int b) { left = l; top = t; right = r; bottom = b; }
    }

    private PanelPlacement() {}

    /**
     * @param curX,curY        current top-left of the panel window
     * @param cardW,cardH      size the card needs (measured, as displayed)
     * @param bubbleSize       edge of the square bubble
     * @param showingBubble    the bubble is what is on screen now (gives the card a little slack to come back)
     * @param userWantsBubble  the user pressed minimise
     */
    public static Result place(int screenW, int screenH, int safeTop, int margin,
                               int curX, int curY, int cardW, int cardH, int bubbleSize,
                               Board board, boolean showingBubble, boolean userWantsBubble) {
        final int slack = showingBubble ? margin * 2 : 0;
        boolean bubble = userWantsBubble;
        int boardTop = 0, boardBottom = 0;
        boolean fitsAbove = false, fitsBelow = false;
        if (board != null) {
            boardTop = board.top - margin;          // keep a gap to the board
            boardBottom = board.bottom + margin;
            int above = boardTop - safeTop;
            int below = (screenH - margin) - boardBottom;
            fitsAbove = above >= cardH + slack;
            fitsBelow = below >= cardH + slack;
            if (!fitsAbove && !fitsBelow) bubble = true;
        }
        int w = bubble ? bubbleSize : cardW;
        int h = bubble ? bubbleSize : cardH;
        int x = clamp(curX, margin, screenW - w - margin);
        int y = clamp(curY, safeTop, screenH - h - margin);

        if (board != null) {
            boolean overlaps = x < board.right + margin && x + w > board.left - margin
                    && y < boardBottom && y + h > boardTop;
            if (overlaps) {
                int aboveRoom = boardTop - safeTop, belowRoom = (screenH - margin) - boardBottom;
                boolean canAbove = aboveRoom >= h, canBelow = belowRoom >= h;
                if (canAbove && (aboveRoom >= belowRoom || !canBelow)) y = boardTop - h;
                else if (canBelow) y = boardBottom;
                else y = aboveRoom >= belowRoom ? Math.max(safeTop, boardTop - h) : Math.min(screenH - margin - h, boardBottom);
            }
        }
        return new Result(x, y, bubble);
    }

    /** Is any part of the panel on top of the (known) board? Unknown board = no. */
    public static boolean overlaps(int px, int py, int pw, int ph, Board board) {
        if (board == null) return false;
        return px < board.right && px + pw > board.left && py < board.bottom && py + ph > board.top;
    }

    private static int clamp(int v, int lo, int hi) {
        if (hi < lo) return lo;
        return Math.max(lo, Math.min(v, hi));
    }
}
