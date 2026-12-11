import android.graphics.Bitmap;
import com.opencheps.engine.CarballoEngine;
import com.opencheps.engine.Pv;
import com.opencheps.util.Side;
import com.opencheps.vision.*;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.*;

/**
 * The detector + classifier on boards drawn from YOUR real screenshot (see RealTheme), at the size the
 * app really captures (screen scaled to 640 px).  Usage:
 *   javac -d /tmp/ort -sourcepath tools/stubs:app/src/main/java tools/RealTheme.java tools/RealThemeCheck.java
 *   java -Djava.awt.headless=true -cp /tmp/ort RealThemeCheck /path/to/screenshot.png [games]
 */
public class RealThemeCheck {
    static int fails = 0;
    static void check(String n, boolean ok, String x) { if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + n + (x.isEmpty() ? "" : "  [" + x + "]")); }

    public static void main(String[] a) throws Exception {
        RealTheme th = new RealTheme(a.length > 0 ? a[0] : "tools/sample/checkmate_start.png");
        int games = a.length > 1 ? Integer.parseInt(a[1]) : 4;
        String START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";
        char[] start = ChessRules.parseFen(START).b;
        float sc = 640f / 1612f;

        // 1. detector on the clean start position: full-res and capture-scale
        BufferedImage clean = th.render(start, true, null, 0, null);
        BoardDetector.Board d1 = BoardDetector.locate(new Bitmap(clean));
        check("detector, full resolution", d1 != null && Math.abs(d1.left) <= 3 && Math.abs(d1.top - 583) <= 3 && Math.abs(d1.side - 720) <= 4,
                d1 == null ? "null" : d1.left + "," + d1.top + "," + d1.side);
        BufferedImage cap = RealTheme.capture(clean);
        BoardDetector.Board d2 = BoardDetector.locate(new Bitmap(cap));
        int tolC = 3;
        check("detector, capture size (" + cap.getWidth() + "x" + cap.getHeight() + ")", d2 != null && Math.abs(d2.left) <= tolC && Math.abs(d2.top - Math.round(583 * sc)) <= tolC && Math.abs(d2.side - Math.round(720 * sc)) <= tolC,
                d2 == null ? "null" : d2.left + "," + d2.top + "," + d2.side + " (want 0," + Math.round(583 * sc) + "," + Math.round(720 * sc) + ")");

        // 2. the overlay panel sitting on the board, like in the screenshot: calibration must NOT work (and say why)
        BufferedImage covered = RealTheme.capture(th.render(start, true, null, 0, new Rectangle(70, 730, 650, 245)));
        BoardDetector.Board dc = BoardDetector.locate(new Bitmap(covered));
        PieceClassifier pcc = new PieceClassifier();
        boolean boot = dc != null && pcc.tryBootstrap(new Bitmap(covered), dc);
        System.out.println("INFO  with the panel on the board: detector " + (dc == null ? "finds NO board" : "finds the board") + ", calibration " + (boot ? "works" : "fails (" + pcc.bootstrapFailure() + ")"));

        // 3. calibrate on the clean start and follow whole games, frames scaled to capture size, with and without highlight
        CarballoEngine eng = new CarballoEngine(8);
        Random rnd = new Random(4);
        int frames = 0, explained = 0, perfect = 0, bootFail = 0, squares = 0, squaresOk = 0;
        Map<String, Integer> conf = new TreeMap<>();
        for (int g = 0; g < games; g++) {
            boolean whiteBottom = g % 2 == 0;
            int hlColor = g % 3 == 0 ? 0xF5F56A : (g % 3 == 1 ? 0xBACA2B : 0xFFD54F);
            ChessRules.State truth = ChessRules.parseFen(START);
            Bitmap first = new Bitmap(RealTheme.capture(th.render(truth.b, whiteBottom, null, 0, null)));
            BoardDetector.Board board = BoardDetector.locate(first);
            PieceClassifier pc = new PieceClassifier();
            if (board == null || !pc.tryBootstrap(first, board)) { bootFail++; System.out.println("FAIL calibration game " + g + (board == null ? " (no board)" : " " + pc.bootstrapFailure())); continue; }
            ChessRules.State tracked = pc.bootstrapState();
            for (int ply = 0; ply < 70; ply++) {
                List<ChessRules.Move> legal = ChessRules.legalMoves(truth);
                if (legal.isEmpty()) break;
                ChessRules.Move m;
                if (rnd.nextInt(4) == 0) m = legal.get(rnd.nextInt(legal.size()));
                else { List<Pv> r = eng.topMoves(ChessRules.toFen(truth), null, 12, 1); m = ChessRules.parseUci(truth, r.get(0).uci); }
                truth = ChessRules.apply(truth, m);
                Set<Integer> hl = new HashSet<>();
                for (int sq : new int[]{m.from, m.to}) { int r = sq / 8, f = sq % 8; hl.add((whiteBottom ? r : 7 - r) * 8 + (whiteBottom ? f : 7 - f)); }
                Bitmap shot = new Bitmap(RealTheme.capture(th.render(truth.b, whiteBottom, g >= 2 ? hl : null, hlColor, null)));
                board = BoardDetector.locate(shot, board) != null ? BoardDetector.locate(shot, board) : board;
                char[][] grid = pc.classifyBoard(shot, board);
                char[] read = ChessRules.fromGrid(grid, whiteBottom);
                frames++;
                int bad = 0;
                for (int i = 0; i < 64; i++) { squares++; if (read[i] == truth.b[i]) squaresOk++; else { bad++; conf.merge(truth.b[i] + "->" + read[i], 1, Integer::sum); } }
                if (bad == 0) perfect++;
                ChessRules.Explained x = ChessRules.explainEither(tracked, read, 3);
                if (x != null) { explained++; tracked = x.end; pc.commitConfirmed(ChessRules.toGrid(tracked.b, whiteBottom), shot, board); }
                else { tracked = truth; pc.commitConfirmed(ChessRules.toGrid(truth.b, whiteBottom), shot, board); }
            }
        }
        System.out.printf("INFO  frames=%d perfectly read=%d (%.1f%%) squares right=%.2f%% followed by the move tracker=%d (%.1f%%)%n",
                frames, perfect, 100.0 * perfect / Math.max(1, frames), 100.0 * squaresOk / Math.max(1, squares), explained, 100.0 * explained / Math.max(1, frames));
        List<Map.Entry<String, Integer>> es = new ArrayList<>(conf.entrySet());
        es.sort((x, y) -> y.getValue() - x.getValue());
        System.out.println("INFO  top misreads: " + es.subList(0, Math.min(10, es.size())));
        check("calibration works on the clean start position (all games)", bootFail == 0, "");
        check("tracker follows >= 97% of frames on the real theme", frames > 0 && explained >= 0.97 * frames, explained + "/" + frames);
        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
    }
}
