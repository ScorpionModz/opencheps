import android.graphics.Bitmap;
import com.opencheps.util.Side;
import com.opencheps.vision.BoardDetector;
import com.opencheps.vision.ChessRules;
import com.opencheps.vision.PieceClassifier;

import java.awt.*;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.Set;

/**
 * Desktop check of the vision changes on synthetic boards (no Android needed):
 *   javac -d /tmp/ocv -sourcepath tools/stubs:app/src/main/java tools/VisionCheck.java
 *   java -Djava.awt.headless=true -cp /tmp/ocv VisionCheck
 */
public class VisionCheck {
    static int fails = 0;
    static void check(String name, boolean ok) {
        if (!ok) fails++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }

    static final Color LIGHT = new Color(238, 238, 210), DARK = new Color(118, 150, 86);
    static final Color HL_LIGHT = new Color(246, 246, 105), HL_DARK = new Color(186, 202, 43);

    /** Draw a 640x1000 "phone" frame with the board at (0,260), 640 px wide. White POV board b. */
    static Bitmap render(char[] b, boolean whiteAtBottom, Set<Integer> highlighted) {
        int W = 640, H = 1000, side = 640, top = 260, sq = side / 8;
        BufferedImage im = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = im.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(40, 40, 44)); g.fillRect(0, 0, W, H);
        for (int r = 0; r < 8; r++) for (int f = 0; f < 8; f++) {
            int sr = whiteAtBottom ? r : 7 - r, sf = whiteAtBottom ? f : 7 - f;   // screen square holding b[r*8+f]
            boolean light = ((sr + sf) & 1) == 0;
            boolean hl = highlighted != null && highlighted.contains(sr * 8 + sf);
            g.setColor(hl ? (light ? HL_LIGHT : HL_DARK) : (light ? LIGHT : DARK));
            g.fillRect(sf * sq, top + sr * sq, sq, sq);
        }
        for (int r = 0; r < 8; r++) for (int f = 0; f < 8; f++) {
            char c = b[r * 8 + f];
            if (c == '.') continue;
            int sr = whiteAtBottom ? r : 7 - r, sf = whiteAtBottom ? f : 7 - f;
            piece(g, c, sf * sq, top + sr * sq, sq);
        }
        g.dispose();
        return new Bitmap(im);
    }

    static void piece(Graphics2D g, char c, int x, int y, int s) {
        boolean white = Character.isUpperCase(c);
        Color fill = white ? new Color(250, 250, 250) : new Color(30, 30, 30);
        Color line = white ? new Color(20, 20, 20) : new Color(235, 235, 235);
        Path2D p = new Path2D.Float();
        float u = s / 10f;
        switch (Character.toLowerCase(c)) {
            case 'p': p.append(new java.awt.geom.Ellipse2D.Float(x + 3.5f * u, y + 3.5f * u, 3 * u, 3 * u), false);
                      p.append(new Rectangle.Float(x + 3 * u, y + 6.5f * u, 4 * u, 1.5f * u), false); break;
            case 'n': p.moveTo(x + 2.5f * u, y + 8 * u); p.lineTo(x + 3 * u, y + 4 * u); p.lineTo(x + 5 * u, y + 2 * u);
                      p.lineTo(x + 7.5f * u, y + 4.5f * u); p.lineTo(x + 6 * u, y + 5 * u); p.lineTo(x + 7.5f * u, y + 8 * u); p.closePath(); break;
            case 'b': p.moveTo(x + 5 * u, y + 1.5f * u); p.lineTo(x + 7.5f * u, y + 8 * u); p.lineTo(x + 2.5f * u, y + 8 * u); p.closePath(); break;
            case 'r': p.append(new Rectangle.Float(x + 2.5f * u, y + 2.5f * u, 5 * u, 5.5f * u), false);
                      p.append(new Rectangle.Float(x + 2 * u, y + 1.5f * u, 1.5f * u, 2 * u), false);
                      p.append(new Rectangle.Float(x + 6.5f * u, y + 1.5f * u, 1.5f * u, 2 * u), false); break;
            case 'q': p.moveTo(x + 5 * u, y + 1 * u); p.lineTo(x + 8.5f * u, y + 5 * u); p.lineTo(x + 7 * u, y + 8.5f * u);
                      p.lineTo(x + 3 * u, y + 8.5f * u); p.lineTo(x + 1.5f * u, y + 5 * u); p.closePath(); break;
            default:  p.append(new Rectangle.Float(x + 4.2f * u, y + 1 * u, 1.6f * u, 8 * u), false);
                      p.append(new Rectangle.Float(x + 2 * u, y + 3.5f * u, 6 * u, 1.6f * u), false); break;
        }
        g.setColor(fill); g.fill(p);
        g.setColor(line); g.setStroke(new BasicStroke(2f)); g.draw(p);
    }

    static char[] fen(String f) { return ChessRules.parseFen(f).b; }

    public static void main(String[] a) {
        // ---- 1. start from a typed mid-game position (Italian game), White at the bottom
        String italian = "r1bqk1nr/pppp1ppp/2n5/2b1p3/2B1P3/5N2/PPPP1PPP/RNBQK2R w KQkq - 4 4";
        ChessRules.State pos = ChessRules.parseFen(italian);
        Bitmap shot = render(pos.b, true, null);
        BoardDetector.Board detected = BoardDetector.locate(shot);
        // The synthetic frame has a flat background; use the true board rectangle for the
        // classifier checks so they test the classifier, not the detector.
        BoardDetector.Board board = new BoardDetector.Board(0, 260, 640, 1.0);
        System.out.println("  (detector on this synthetic frame: left=" + detected.left + " top=" + detected.top + " side=" + detected.side + ")");
        PieceClassifier pc = new PieceClassifier();
        check("bootstrap from typed position", pc.tryBootstrapFromPosition(shot, board, pos, Side.WHITE));
        check("  side = White at bottom", pc.bootstrapSide() == Side.WHITE);
        check("  state keeps White to move", pc.bootstrapState() != null && pc.bootstrapState().whiteToMove);
        check("  grid equals position", java.util.Arrays.equals(ChessRules.fromGrid(pc.bootstrapGrid(), true), pos.b));

        // a wrong position must be refused
        PieceClassifier pc2 = new PieceClassifier();
        ChessRules.State other = ChessRules.parseFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1");
        check("bootstrap refuses a position that is not on screen",
                !pc2.tryBootstrapFromPosition(shot, board, other, Side.WHITE));

        // ---- 2. next frame: White plays Nc3?? -> use d2d3 and a king / queen crossing square colours
        ChessRules.State afterD3 = ChessRules.explain(pos, fen("r1bqk1nr/pppp1ppp/2n5/2b1p3/2B1P3/3P1N2/PPP2PPP/RNBQK2R b"), 1);
        Bitmap shot2 = render(afterD3.b, true, null);
        char[][] g2 = pc.classifyBoard(shot2, board);
        check("classify after a move", java.util.Arrays.equals(ChessRules.fromGrid(g2, true), afterD3.b));
        // king crosses to the other square colour: Ke1-f1 (e1 dark, f1 light), from the calibrated position
        ChessRules.State afterKf1 = ChessRules.explain(pos, fen("r1bqk1nr/pppp1ppp/2n5/2b1p3/2B1P3/5N2/PPPP1PPP/RNBQ1K1R b"), 1);
        check("king move explained (1 ply)", afterKf1 != null);
        Bitmap shot3 = render(afterKf1.b, true, null);
        PieceClassifier pck = new PieceClassifier();
        pck.tryBootstrapFromPosition(shot, board, pos, Side.WHITE);
        char[][] g3 = pck.classifyBoard(shot3, board);
        check("king on the other square colour is still a king", g3[7][5] == 'K');
        check("whole board right after the king move", java.util.Arrays.equals(ChessRules.fromGrid(g3, true), afterKf1.b));

        // ---- 3. last-move highlight
        Bitmap hl = render(pos.b, true, Set.of(5 * 8 + 5, 7 * 8 + 6));      // Ng1-f3 just played (g1 empty now, f3 knight)
        PieceClassifier pc3 = new PieceClassifier();
        pc3.tryBootstrapFromPosition(shot, board, pos, Side.WHITE);          // calibrate on the plain screenshot
        char[][] grid = pc3.bootstrapGrid();
        check("highlight: White just moved (Nf3) -> mover White", pc3.lastMoveMover(hl, board, grid) == Side.WHITE);
        check("no highlight -> unknown", pc3.lastMoveMover(shot, board, grid) == null);
        Bitmap sel = render(pos.b, true, Set.of(5 * 8 + 5, 4 * 8 + 4, 3 * 8 + 3));   // three squares
        check("three highlighted squares -> unknown", pc3.lastMoveMover(sel, board, grid) == null);
        Bitmap blk = render(pos.b, true, Set.of(3 * 8 + 4, 1 * 8 + 4));      // black pawn e7->e5 (e7 empty, e5 occupied)
        check("highlight: black pawn on target -> mover Black", pc3.lastMoveMover(blk, board, grid) == Side.BLACK);

        // ---- 4. regression: Black at the bottom, start position after 1.e4 (old path)
        ChessRules.State e4 = ChessRules.parseFen("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1");
        Bitmap bshot = render(e4.b, false, null);
        BoardDetector.Board bb = board;
        PieceClassifier pc4 = new PieceClassifier();
        check("start+1.e4, Black at bottom: bootstrap", pc4.tryBootstrap(bshot, bb));
        check("  side Black, Black to move", pc4.bootstrapSide() == Side.BLACK && pc4.bootstrapState().whiteToMove == false);

        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
