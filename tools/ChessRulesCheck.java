import com.opencheps.vision.ChessRules;
import com.opencheps.vision.ChessRules.State;
import com.opencheps.vision.ChessRules.Move;

/**
 * Desktop check for ChessRules (no Android needed):
 *   javac -d /tmp/oc app/src/main/java/com/opencheps/vision/ChessRules.java tools/ChessRulesCheck.java
 *   java -cp /tmp/oc ChessRulesCheck
 */
public class ChessRulesCheck {
    static long perft(State s, int d) {
        if (d == 0) return 1;
        long n = 0;
        for (Move m : ChessRules.legalMoves(s)) n += perft(ChessRules.apply(s, m), d - 1);
        return n;
    }
    static int fails = 0;
    static void check(String name, long got, long want) {
        boolean ok = got == want;
        if (!ok) fails++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + " got=" + got + " want=" + want);
    }
    public static void main(String[] a) {
        State start = ChessRules.parseFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1");
        check("startpos d1", perft(start, 1), 20);
        check("startpos d2", perft(start, 2), 400);
        check("startpos d3", perft(start, 3), 8902);
        check("startpos d4", perft(start, 4), 197281);
        State kiwi = ChessRules.parseFen("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1");
        check("kiwipete d1", perft(kiwi, 1), 48);
        check("kiwipete d2", perft(kiwi, 2), 2039);
        check("kiwipete d3", perft(kiwi, 3), 97862);
        State p3 = ChessRules.parseFen("8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1");
        check("pos3 d4", perft(p3, 4), 43238);
        State p4 = ChessRules.parseFen("r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1");
        check("pos4 d3", perft(p4, 3), 9467);
        State p5 = ChessRules.parseFen("rnbq1k1r/pp1Pbppp/2p5/8/2B5/8/PPP1NnPP/RNBQK2R w KQ - 1 8");
        check("pos5 d3", perft(p5, 3), 62379);

        // explain(): one move, and "I moved + bot answered" (two plies) between two frames
        State afterE4E5 = ChessRules.explain(start, ChessRules.parseFen(
                "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w").b, 3);
        check("explain 2 plies found", afterE4E5 == null ? 0 : 1, 1);
        check("explain 2 plies -> White to move again", afterE4E5 != null && afterE4E5.whiteToMove ? 1 : 0, 1);
        State afterE4 = ChessRules.explain(start, ChessRules.parseFen(
                "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b").b, 3);
        check("explain 1 ply -> Black to move", afterE4 != null && !afterE4.whiteToMove ? 1 : 0, 1);
        // en passant square is set when it is capturable
        State ep = ChessRules.explain(ChessRules.parseFen("4k3/8/8/8/3p4/8/4P3/4K3 w - - 0 1"),
                ChessRules.parseFen("4k3/8/8/8/3pP3/8/8/4K3 b").b, 1);
        check("ep target set after e2e4 next to d4 pawn", ep != null && ep.ep == 5 * 8 + 4 ? 1 : 0, 1);
        // a wrong placement is not explained
        check("impossible placement", ChessRules.explain(start, ChessRules.parseFen(
                "rnbqkbnr/pppppppp/8/8/8/4P3/PPPPPPPP/RNBQKBNR w").b, 3) == null ? 1 : 0, 1);
        // turn from checks
        State chk = ChessRules.parseFen("4k3/8/8/8/8/8/4q3/4K3 w - - 0 1");
        check("turnFromChecks: white in check -> white", ChessRules.turnFromChecks(chk.b) == Boolean.TRUE ? 1 : 0, 1);
        check("bad FEN rejected", ChessRules.parseFen("8/8/8/8/8/8/8/8 w") == null ? 1 : 0, 1);
        check("toFen roundtrip", ChessRules.toFen(start).equals(
                "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1") ? 1 : 0, 1);
        // tolerant explain: a black knight that just landed on f6 is read as a pawn -> repaired
        char[] misread = ChessRules.parseFen("rnbqkb1r/pppppppp/5n2/8/4P3/8/PPPP1PPP/RNBQKBNR w").b;
        misread[2 * 8 + 5] = 'p';
        State s1 = ChessRules.parseFen("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1");
        State rep = ChessRules.explain(s1, misread, 3, true);
        check("tolerant explain repairs misread knight", rep != null && rep.b[2 * 8 + 5] == 'n' ? 1 : 0, 1);
        check("strict explain refuses misread", ChessRules.explain(s1, misread, 3, false) == null ? 1 : 0, 1);
        // grid round trip
        char[][] g = ChessRules.toGrid(start.b, false);
        check("toGrid/fromGrid round trip", java.util.Arrays.equals(ChessRules.fromGrid(g, false), start.b) ? 1 : 0, 1);
        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
