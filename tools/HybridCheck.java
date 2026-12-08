import com.opencheps.engine.*;
import com.opencheps.vision.ChessRules;
import java.util.*;

/**
 * HybridEngine: quick answer first, Stockfish replaces it, safety net on failure / illegal move.
 *   javac -d /tmp/och app/src/main/java/com/opencheps/engine/{Pv,Engine,BuiltinEngine,HybridEngine}.java app/src/main/java/com/opencheps/vision/ChessRules.java tools/HybridCheck.java
 *   java -cp /tmp/och HybridCheck
 */
public class HybridCheck {
    static int fails = 0;
    static void check(String n, boolean ok, String x) { if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + n + (x.isEmpty() ? "" : "  [" + x + "]")); }

    static class Fake implements Engine {
        final String mode; final String uci; boolean aborted;
        Fake(String mode, String uci) { this.mode = mode; this.uci = uci; }
        public List<Pv> topMoves(String b, List<String> m, int ms, int mp) throws Exception {
            if (mode.equals("throw")) throw new java.io.IOException("engine process ended");
            if (mode.equals("empty")) return new ArrayList<>();
            if (mode.equals("slow")) Thread.sleep(300);
            return new ArrayList<>(Arrays.asList(new Pv(uci, 25, false)));
        }
        public void abortSearch() { aborted = true; }
        public void stop() {}
        public String name() { return "Fake"; }
    }

    public static void main(String[] a) throws Exception {
        String fen = "6k1/5ppp/8/8/8/8/8/R3K3 w Q - 0 1";      // Ra8# is the move
        final List<String> order = new ArrayList<>();

        HybridEngine h = new HybridEngine(new Fake("slow", "a1a8"));
        List<Pv> r = h.topMoves(fen, null, 1000, 1, q -> order.add("quick:" + q.get(0).uci));
        order.add("final:" + r.get(0).uci);
        check("quick answer arrives BEFORE the final one", order.size() == 2 && order.get(0).startsWith("quick:") && order.get(1).equals("final:a1a8"), order.toString());
        check("quick answer is already the mate", order.get(0).equals("quick:a1a8"), order.get(0));
        check("final comes from Stockfish", h.name().equals("Stockfish"), h.name());

        h = new HybridEngine(new Fake("fine", "e1e2"));
        r = h.topMoves(fen, null, 500, 1);
        check("Stockfish's legal move wins over the built-in one", r.get(0).uci.equals("e1e2"), r.get(0).uci);

        h = new HybridEngine(new Fake("fine", "a1a5"));       // illegal: rook cannot jump... a1a5 is legal! use clearly illegal
        h = new HybridEngine(new Fake("fine", "e1e5"));
        r = h.topMoves(fen, null, 500, 1);
        check("illegal Stockfish move rejected -> built-in move", r.get(0).uci.equals("a1a8") && h.name().contains("rejected"), r.get(0).uci + " " + h.name());

        h = new HybridEngine(new Fake("throw", "x"));
        r = h.topMoves(fen, null, 500, 1);
        check("Stockfish crash -> built-in move, error reported once", r.get(0).uci.equals("a1a8") && h.takePrimaryError() != null && h.takePrimaryError() == null, "");

        h = new HybridEngine(null);
        r = h.topMoves(fen, null, 300, 1);
        check("no Stockfish at all -> built-in only", r.get(0).uci.equals("a1a8") && h.name().startsWith("Built-in"), h.name());

        h = new HybridEngine(new Fake("fine", "a1a8"));
        r = h.topMoves("R5k1/5ppp/8/8/8/8/8/4K3 b - - 0 1", null, 300, 1);
        check("mated position -> no move", r.isEmpty(), "");

        // history is replayed for validation: move list that leads to the position
        h = new HybridEngine(new Fake("fine", "g1f3"));
        r = h.topMoves("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", Arrays.asList("e2e4", "e7e5"), 300, 1);
        check("validates against base + moves", r.get(0).uci.equals("g1f3") && h.name().equals("Stockfish"), h.name());

        Fake f = new Fake("fine", "a1a8");
        h = new HybridEngine(f); h.abortSearch();
        check("abort reaches both engines", f.aborted, "");
        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
