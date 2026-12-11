import android.graphics.Bitmap;
import com.opencheps.engine.CarballoEngine;
import com.opencheps.engine.Pv;
import com.opencheps.util.Side;
import com.opencheps.vision.BoardDetector;
import com.opencheps.vision.ChessRules;
import com.opencheps.vision.PieceClassifier;

import java.util.*;

/**
 * Pixels -> position over whole games (desktop, synthetic boards with last-move highlight):
 *   javac -d /tmp/ocvg -sourcepath tools/stubs:app/src/main/java tools/VisionCheck.java tools/VisionGameCheck.java
 *   java -Djava.awt.headless=true -cp /tmp/ocvg VisionGameCheck [games]
 * Measures what the REAL PieceClassifier gets right frame by frame, and whether the move
 * tracker (ChessRules.explainEither) keeps up from those noisy reads.
 */
public class VisionGameCheck {
    public static void main(String[] a) throws Exception {
        int games = a.length > 0 ? Integer.parseInt(a[0]) : 6;
        CarballoEngine eng = new CarballoEngine(8);
        Random rnd = new Random(11);
        BoardDetector.Board fixedBoard = new BoardDetector.Board(0, 260, 640, 1.0);
        boolean useDetector = Boolean.getBoolean("detect");      // -Ddetect=true: locate the board like the service does
        BoardDetector.Board board = fixedBoard;
        int frames = 0, perfect = 0, squares = 0, squaresOk = 0, explained = 0, trackedOk = 0, missedMoves = 0, detOk = 0, detTotal = 0;
        Map<String, Integer> confusion = new TreeMap<>();
        for (int g = 0; g < games; g++) {
            boolean whiteBottom = g % 2 == 0;
            ChessRules.State truth = ChessRules.parseFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1");
            Bitmap first = VisionCheck.render(truth.b, whiteBottom, null);
            PieceClassifier pc = new PieceClassifier();
            if (useDetector) { board = BoardDetector.locate(first); if (board == null) { System.out.println("FAIL detector found no board in game " + g); continue; } }
            if (!pc.tryBootstrap(first, board)) { System.out.println("FAIL bootstrap game " + g); continue; }
            ChessRules.State tracked = pc.bootstrapState();
            for (int ply = 0; ply < 90; ply++) {
                List<ChessRules.Move> legal = ChessRules.legalMoves(truth);
                if (legal.isEmpty()) break;
                ChessRules.Move m;
                if (rnd.nextInt(4) == 0) m = legal.get(rnd.nextInt(legal.size()));
                else { List<Pv> r = eng.topMoves(ChessRules.toFen(truth), null, 15, 1); m = ChessRules.parseUci(truth, r.get(0).uci); }
                truth = ChessRules.apply(truth, m);
                Set<Integer> hl = new HashSet<>();
                // highlight squares are in SCREEN coordinates (row*8+file on screen)
                for (int sq : new int[]{m.from, m.to}) {
                    int r = sq / 8, f = sq % 8;
                    int sr = whiteBottom ? r : 7 - r, sf = whiteBottom ? f : 7 - f;
                    hl.add(sr * 8 + sf);
                }
                Bitmap shot = VisionCheck.render(truth.b, whiteBottom, hl);
                BoardDetector.Board det = BoardDetector.locate(shot, useDetector ? board : null);
                if (useDetector && det != null) board = det;
                detTotal++;
                if (det != null && Math.abs(det.left - 0) <= 2 && Math.abs(det.top - 260) <= 2 && Math.abs(det.side - 640) <= 3) detOk++;
                if (useDetector && det == null) { frames++; missedMoves++; continue; }
                char[][] grid = pc.classifyBoard(shot, board);
                char[] read = ChessRules.fromGrid(grid, whiteBottom);
                frames++;
                int bad = 0;
                for (int i = 0; i < 64; i++) {
                    squares++;
                    if (read[i] == truth.b[i]) squaresOk++;
                    else { bad++; confusion.merge(truth.b[i] + "->" + read[i], 1, Integer::sum); }
                }
                if (bad == 0) perfect++;
                ChessRules.Explained x = ChessRules.explainEither(tracked, read, 3);
                if (x != null) {
                    explained++;
                    tracked = x.end;
                    if (ChessRules.samePlacement(tracked.b, truth.b) && tracked.whiteToMove == truth.whiteToMove) trackedOk++;
                    pc.commitConfirmed(ChessRules.toGrid(tracked.b, whiteBottom), shot, board);
                } else {
                    missedMoves++;
                    // the app re-syncs from the screen here; follow the truth so one miss doesn't cascade
                    tracked = truth;
                    pc.commitConfirmed(ChessRules.toGrid(truth.b, whiteBottom), shot, board);
                }
            }
        }
        System.out.printf("frames=%d  perfectly read=%d (%.1f%%)  squares right=%.2f%%%n", frames, perfect, 100.0 * perfect / frames, 100.0 * squaresOk / squares);
        System.out.printf("tracker: explained=%d (%.1f%%), tracked==truth=%d (%.1f%%), unexplained(resync)=%d%n", explained, 100.0 * explained / frames, trackedOk, 100.0 * trackedOk / frames, missedMoves);
        System.out.printf("board detector exact on %d/%d frames%n", detOk, detTotal);
        List<Map.Entry<String, Integer>> es = new ArrayList<>(confusion.entrySet());
        es.sort((x, y) -> y.getValue() - x.getValue());
        System.out.println("top misreads: " + es.subList(0, Math.min(10, es.size())));
    }
}
