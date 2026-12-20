import com.opencheps.engine.*;
import com.opencheps.engine.DeepenPolicy.Action;
import com.opencheps.vision.ChessRules;
import java.util.*;

/** "Keep thinking while I decide": the policy and the engine call. */
public class DeepenCheck {
    static int fails = 0;
    static void check(String n, boolean ok, String x) { if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + n + (x.isEmpty() ? "" : "  [" + x + "]")); }
    static Pv pv(String u, int cp) { return new Pv(u, cp, false); }
    static Pv mate(String u, int moves) { return new Pv(u, 100000 - moves, true); }

    static class Fake implements Engine {
        final String uci; final int cp; volatile boolean aborted; int calls, lastMs;
        Fake(String uci, int cp) { this.uci = uci; this.cp = cp; }
        public List<Pv> topMoves(String b, List<String> m, int ms, int mp) { calls++; lastMs = ms; return new ArrayList<>(Arrays.asList(pv(uci, cp))); }
        public void abortSearch() { aborted = true; } public void stop() {} public String name() { return "Fake"; }
    }

    public static void main(String[] a) throws Exception {
        // ---- policy
        check("same move, same score: nothing to do", DeepenPolicy.decide(pv("e2e4", 30), pv("e2e4", 30), 0) == Action.IGNORE, "");
        check("same move, new score: only the evaluation is refreshed", DeepenPolicy.decide(pv("e2e4", 30), pv("e2e4", 55), 0) == Action.UPDATE_EVAL, "");
        check("another move: the deeper one is shown", DeepenPolicy.decide(pv("e2e4", 30), pv("d2d4", 28), 0) == Action.REPLACE_MOVE, "");
        check("another move even if its score is lower (the first one was refuted)", DeepenPolicy.decide(pv("e2e4", 120), pv("d2d4", -40), 0) == Action.REPLACE_MOVE, "");
        check("a forced mate is never given up for a non-mate", DeepenPolicy.decide(mate("a1a8", 1), pv("a1a7", 900), 0) == Action.IGNORE, "");
        check("a longer mate is never accepted", DeepenPolicy.decide(mate("a1a8", 2), mate("b1b8", 4), 0) == Action.IGNORE, "");
        check("a shorter mate replaces a longer one", DeepenPolicy.decide(mate("a1a8", 4), mate("b1b8", 2), 0) == Action.REPLACE_MOVE, "");
        check("a non-mate is replaced by a forced mate", DeepenPolicy.decide(pv("e2e4", 300), mate("h5f7", 3), 2) == Action.REPLACE_MOVE, "");
        check("no flip-flopping: at most 2 changes per position", DeepenPolicy.decide(pv("e2e4", 30), pv("d2d4", 31), 2) == Action.IGNORE, "");
        check("nothing found / nothing shown: ignored", DeepenPolicy.decide(null, pv("e2e4", 0), 0) == Action.IGNORE && DeepenPolicy.decide(pv("e2e4", 0), null, 0) == Action.IGNORE, "");
        check("deep time: 4x the think time, at least +2.5 s, at most 9 s", DeepenPolicy.deepMillis(1500) == 6000 && DeepenPolicy.deepMillis(300) == 2800 && DeepenPolicy.deepMillis(3000) == 9000, DeepenPolicy.deepMillis(1500) + "," + DeepenPolicy.deepMillis(300) + "," + DeepenPolicy.deepMillis(3000));
        // whatever the numbers, a sequence of deeper results never changes the arrow more than twice
        Random rnd = new Random(2); int worst = 0; Pv cur = pv("a", 0); int changes = 0;
        for (int i = 0; i < 2000; i++) { Pv d = pv(String.valueOf((char) ('a' + rnd.nextInt(5))), rnd.nextInt(400) - 200); if (DeepenPolicy.decide(cur, d, changes) == Action.REPLACE_MOVE) { cur = d; changes++; } if (i % 20 == 19) { worst = Math.max(worst, changes); cur = pv("a", 0); changes = 0; } }
        check("random results: never more than 2 changes per position", worst <= 2, "max " + worst);

        // ---- engine call
        CarballoEngine cb = new CarballoEngine(8);
        String fen = "6k1/5ppp/8/8/8/8/8/R3K3 w Q - 0 1";
        Fake sf = new Fake("a1a8", 99999);
        HybridEngine h = new HybridEngine(cb, sf);
        List<Pv> d = h.deepen(fen, null, 3000);
        check("deepen uses the main engine (Stockfish) with the longer time", d.size() == 1 && sf.calls == 1 && sf.lastMs == 3000, d.isEmpty() ? "empty" : d.get(0).uci + " ms=" + sf.lastMs);
        Fake bad = new Fake("e1e5", 10);                              // illegal in this position
        check("an illegal answer is dropped (the first arrow stays)", new HybridEngine(cb, bad).deepen(fen, null, 500).isEmpty(), "");
        HybridEngine hc = new HybridEngine(cb, null);
        List<Pv> dc = hc.deepen(fen, null, 600);
        check("Carballo-only: deepen searches again and finds the mate", dc.size() == 1 && dc.get(0).uci.equals("a1a8") && dc.get(0).mate, dc.isEmpty() ? "empty" : dc.get(0).uci);
        // aborted while deepening -> returns promptly and empty
        final HybridEngine hb = new HybridEngine(cb, null);
        final long[] took = {0}; final List<Pv>[] res = new List[1];
        Thread t = new Thread(() -> { long t0 = System.currentTimeMillis(); res[0] = hb.deepen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", null, 20000); took[0] = System.currentTimeMillis() - t0; });
        t.start(); Thread.sleep(500); hb.abortSearch(); t.join(6000);
        check("abort stops a long deepening quickly and it returns nothing", !t.isAlive() && took[0] < 4000 && res[0] != null && res[0].isEmpty(), took[0] + " ms");
        check("after an abort the engine is usable again", new HybridEngine(cb, null).topMoves(fen, null, 500, 1).get(0).uci.equals("a1a8"), "");
        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
