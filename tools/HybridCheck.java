import com.opencheps.engine.*;
import com.opencheps.vision.ChessRules;
import java.util.*;

/**
 * HybridEngine = Carballo (quick answer + safety net) + optional Stockfish (final answer):
 *   javac -d /tmp/och -sourcepath app/src/main/java tools/HybridCheck.java ; java -cp /tmp/och HybridCheck
 */
public class HybridCheck {
    static int fails = 0;
    static void check(String n, boolean ok, String x) { if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + n + (x.isEmpty() ? "" : "  [" + x + "]")); }

    static class Fake implements Engine {
        final String mode; final String uci; volatile boolean aborted, stopped;
        Fake(String mode, String uci) { this.mode = mode; this.uci = uci; }
        public List<Pv> topMoves(String b, List<String> m, int ms, int mp) throws Exception {
            if (mode.equals("throw")) throw new java.io.IOException("engine process ended");
            if (mode.equals("empty")) return new ArrayList<>();
            if (mode.equals("slow")) Thread.sleep(300);
            return new ArrayList<>(Arrays.asList(new Pv(uci, 25, false)));
        }
        public void abortSearch() { aborted = true; }
        public void stop() { stopped = true; }
        public String name() { return "Stockfish"; }
    }

    public static void main(String[] a) throws Exception {
        CarballoEngine cb = new CarballoEngine(8);
        String fen = "6k1/5ppp/8/8/8/8/8/R3K3 w Q - 0 1";      // Ra8# is the move
        final List<String> order = new ArrayList<>();

        HybridEngine h = new HybridEngine(cb, new Fake("slow", "a1a8"));
        List<Pv> r = h.topMoves(fen, null, 1000, 1, q -> order.add("quick:" + q.get(0).uci));
        order.add("final:" + r.get(0).uci);
        check("quick answer arrives BEFORE the final one", order.size() == 2 && order.get(0).startsWith("quick:") && order.get(1).equals("final:a1a8"), order.toString());
        check("quick answer (Carballo) already finds the mate", order.get(0).equals("quick:a1a8"), order.get(0));
        check("final comes from Stockfish", h.name().equals("Stockfish"), h.name());

        h = new HybridEngine(cb, new Fake("fine", "e1e2"));
        r = h.topMoves(fen, null, 500, 1);
        check("Stockfish's legal move wins over Carballo's", r.get(0).uci.equals("e1e2") && h.name().equals("Stockfish"), r.get(0).uci);

        h = new HybridEngine(cb, new Fake("fine", "e1e5"));      // illegal
        r = h.topMoves(fen, null, 500, 1);
        check("illegal Stockfish move rejected -> Carballo's move", r.get(0).uci.equals("a1a8") && h.name().contains("rejected") && h.lastSearchFellBack(), r.get(0).uci + " " + h.name());

        h = new HybridEngine(cb, new Fake("throw", "x"));
        r = h.topMoves(fen, null, 500, 1);
        check("Stockfish crash -> Carballo's move, error reported once", r.get(0).uci.equals("a1a8") && h.takeStockfishError() != null && h.takeStockfishError() == null, "");

        h = new HybridEngine(cb, null);
        r = h.topMoves(fen, null, 400, 1);
        check("Carballo-only mode", r.get(0).uci.equals("a1a8") && h.name().equals("Carballo") && !h.hasStockfish(), h.name());
        final List<String> order2 = new ArrayList<>();
        h.topMoves(fen, null, 600, 1, q -> order2.add("quick"));
        check("Carballo-only mode still gives the quick arrow first", order2.size() == 1, "");

        h = new HybridEngine(cb, new Fake("fine", "a1a8"));
        r = h.topMoves("R5k1/5ppp/8/8/8/8/8/4K3 b - - 0 1", null, 300, 1);
        check("mated position -> no move", r.isEmpty(), "");

        h = new HybridEngine(cb, null);
        r = h.topMoves("8/8/8/7k/5K2/8/8/8 b - - 0 1", null, 200, 1);
        check("dead-drawn position (K v K) still names a legal move", r.size() == 1 && ChessRules.parseUci(ChessRules.parseFen("8/8/8/7k/5K2/8/8/8 b - - 0 1"), r.get(0).uci) != null, r.isEmpty() ? "empty" : r.get(0).uci);

        h = new HybridEngine(cb, new Fake("fine", "g1f3"));
        r = h.topMoves("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", Arrays.asList("e2e4", "e7e5"), 300, 1);
        check("validates against base position + move list", r.get(0).uci.equals("g1f3") && h.name().equals("Stockfish"), h.name());

        Fake f = new Fake("fine", "a1a8");
        h = new HybridEngine(cb, f); h.abortSearch();
        check("abort reaches Stockfish", f.aborted, "");

        // abort during the quick phase: no long final search is started
        final Fake slowSf = new Fake("slow", "a1a8");
        final HybridEngine h2 = new HybridEngine(cb, slowSf);
        final long[] took = {0};
        Thread t = new Thread(() -> { try { long t0 = System.currentTimeMillis(); h2.topMoves(fen, null, 8000, 1, q -> h2.abortSearch()); took[0] = System.currentTimeMillis() - t0; } catch (Exception e) { took[0] = -1; } });
        t.start(); t.join(6000);
        check("abort in the quick phase skips the long search", !t.isAlive() && took[0] >= 0 && took[0] < 1500, took[0] + " ms");

        // a real long Carballo search is interrupted by abort
        final HybridEngine h3 = new HybridEngine(cb, null);
        final long[] took3 = {0};
        Thread t3 = new Thread(() -> { try { long t0 = System.currentTimeMillis(); h3.topMoves("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", null, 15000, 1); took3[0] = System.currentTimeMillis() - t0; } catch (Exception e) { took3[0] = -1; } });
        t3.start(); Thread.sleep(700); h3.abortSearch(); t3.join(6000);
        check("abort interrupts a 15 s Carballo search", !t3.isAlive() && took3[0] > 0 && took3[0] < 4000, took3[0] + " ms");

        // switching Stockfish off stops the old process
        Fake old = new Fake("fine", "a1a8");
        HybridEngine h4 = new HybridEngine(cb, old); h4.setStockfish(null);
        check("setStockfish(null) stops the old Stockfish and goes Carballo-only", old.stopped && !h4.hasStockfish(), "");
        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
