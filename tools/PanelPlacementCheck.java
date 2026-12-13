import com.opencheps.overlay.PanelPlacement;
import com.opencheps.overlay.PanelPlacement.Board;
import com.opencheps.overlay.PanelPlacement.Result;

/** Panel placement: never on the board, never flips back and forth ("blinking"). */
public class PanelPlacementCheck {
    static int fails = 0;
    static void check(String n, boolean ok, String x) { if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + n + (x.isEmpty() ? "" : "  [" + x + "]")); }

    static boolean touches(Result r, int w, int h, Board b) { return PanelPlacement.overlaps(r.x, r.y, w, h, b); }

    public static void main(String[] a) {
        // The screenshot's phone: 720x1612, density 2.25, board (0,583)-(720,1303)
        final float d = 2.25f;
        int sw = 720, sh = 1612, safeTop = Math.round(28 * d), m = Math.round(8 * d);
        int cardW = Math.round(276 * d), cardH = Math.round(165 * d), bub = Math.round(56 * d);
        Board board = new Board(0, 583, 720, 1303);

        // start position of the panel (top-left, under the status bar), board unknown
        Result r = PanelPlacement.place(sw, sh, safeTop, m, Math.round(12 * d), Math.round(56 * d), cardW, cardH, bub, null, false, false);
        check("board unknown: card stays where it is", !r.bubble && r.x == Math.round(12 * d) && r.y == Math.round(56 * d), r.toString());
        check("board unknown: nothing counts as covering the board (no hide-for-capture blink)", !PanelPlacement.overlaps(r.x, r.y, cardW, cardH, null), "");

        // board known and the card is over it: moves above (there are 583 px above the board)
        Result over = PanelPlacement.place(sw, sh, safeTop, m, 50, 800, cardW, cardH, bub, board, false, false);
        check("card dropped on the board moves off it", !over.bubble && !touches(over, cardW, cardH, board), over.toString());
        check("...above the board (more room there)", over.y + cardH <= board.top, over.toString());

        // idempotent: feeding the result back gives the same result (no flip-flop)
        Result again = PanelPlacement.place(sw, sh, safeTop, m, over.x, over.y, cardW, cardH, bub, board, false, false);
        check("placing again changes nothing", again.x == over.x && again.y == over.y && again.bubble == over.bubble, again.toString());

        // panel taller than the room (old 310 dp card on this phone): becomes a bubble and STAYS a bubble
        int tallH = Math.round(310 * d);
        Result t1 = PanelPlacement.place(sw, sh, safeTop, m, 20, 100, cardW, tallH, bub, board, false, false);
        Result t2 = PanelPlacement.place(sw, sh, safeTop, m, t1.x, t1.y, cardW, tallH, bub, board, t1.bubble, false);
        Result t3 = PanelPlacement.place(sw, sh, safeTop, m, t2.x, t2.y, cardW, tallH, bub, board, t2.bubble, false);
        check("a card that cannot fit becomes a bubble, off the board", t1.bubble && !touches(t1, bub, bub, board), t1.toString());
        check("...and stays a bubble (no card/bubble blinking)", t2.bubble && t3.bubble && t2.x == t3.x && t2.y == t3.y, t2 + " " + t3);

        // a card that fits with a hair to spare must not flip: sweep the height around the limit
        int room = (board.top - m) - safeTop;
        boolean flips = false;
        for (int h = room - 30; h <= room + 30; h++) {
            Result p = PanelPlacement.place(sw, sh, safeTop, m, 20, 100, cardW, h, bub, board, false, false);
            Result q = PanelPlacement.place(sw, sh, safeTop, m, p.x, p.y, cardW, h, bub, board, p.bubble, false);
            Result s = PanelPlacement.place(sw, sh, safeTop, m, q.x, q.y, cardW, h, bub, board, q.bubble, false);
            if (p.bubble != q.bubble || q.bubble != s.bubble) flips = true;
        }
        check("no flip-flop for any card height around the limit", !flips, "");

        // user pressed minimise: stays a bubble even when there is lots of room
        Result ub = PanelPlacement.place(sw, sh, safeTop, m, 20, 100, cardW, cardH, bub, board, false, true);
        check("minimise is respected", ub.bubble, ub.toString());

        // from bubble back to card when room appears (e.g. board scrolled down): needs a little slack
        Board low = new Board(0, 1000, 720, 1600 - 200);
        Result back = PanelPlacement.place(sw, sh, safeTop, m, 20, 100, cardW, cardH, bub, low, true, false);
        check("bubble expands again when there is room", !back.bubble && !touches(back, cardW, cardH, low), back.toString());

        // never off the screen sideways / vertically
        Result edge = PanelPlacement.place(sw, sh, safeTop, m, 2000, -300, cardW, cardH, bub, board, false, false);
        check("clamped inside the screen", edge.x >= 0 && edge.x + cardW <= sw && edge.y >= 0, edge.toString());

        // many screens x boards: never on the board when a side has room, result always stable
        int bad = 0, unstable = 0, n = 0;
        int[][] screens = {{720,1612},{1080,2400},{1080,1920},{540,960},{1440,3120}};
        for (int[] sc : screens) for (int top = 150; top < sc[1] - 600; top += 97) for (int cx = 0; cx < sc[0]; cx += 211) for (int cy = 0; cy < sc[1]; cy += 233) {
            int bs = Math.min(sc[0], sc[1] - top - 60); Board bd = new Board(0, top, bs, top + bs);
            float dd = sc[0] / 320f; int cw = Math.round(276 * dd), ch = Math.round(165 * dd), bb = Math.round(56 * dd), mm = Math.round(8 * dd), st = Math.round(28 * dd);
            Result p = PanelPlacement.place(sc[0], sc[1], st, mm, cx, cy, cw, ch, bb, bd, false, false);
            Result q = PanelPlacement.place(sc[0], sc[1], st, mm, p.x, p.y, cw, ch, bb, bd, p.bubble, false);
            n++;
            int pw = p.bubble ? bb : cw, ph = p.bubble ? bb : ch;
            boolean roomAbove = (bd.top - mm - st) >= (p.bubble ? bb : ch), roomBelow = ((sc[1] - mm) - (bd.bottom + mm)) >= (p.bubble ? bb : ch);
            if ((roomAbove || roomBelow) && PanelPlacement.overlaps(p.x, p.y, pw, ph, bd)) bad++;
            if (p.bubble != q.bubble || p.x != q.x || p.y != q.y) unstable++;
        }
        check("never over the board when a side has room (" + n + " cases)", bad == 0, bad + " bad");
        check("stable: second pass equals first (" + n + " cases)", unstable == 0, unstable + " unstable");

        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
