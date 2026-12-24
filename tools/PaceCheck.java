import com.opencheps.engine.*;
import com.opencheps.util.Pace;
import com.opencheps.vision.ChessRules;
import java.util.*;

/** Game-speed profiles: the numbers, the latency budget, and the engine with the quick phase off. */
public class PaceCheck {
    static int fails = 0;
    static void check(String n, boolean ok, String x) { if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + n + (x.isEmpty() ? "" : "  [" + x + "]")); }

    static class Fake implements Engine {
        final String mode, uci; int calls;
        Fake(String mode, String uci) { this.mode = mode; this.uci = uci; }
        public List<Pv> topMoves(String b, List<String> m, int ms, int mp) throws Exception {
            calls++;
            if (mode.equals("throw")) throw new java.io.IOException("process ended");
            return new ArrayList<>(Arrays.asList(new Pv(uci, 20, false)));
        }
        public void abortSearch() {} public void stop() {} public String name() { return "Stockfish"; }
    }

    public static void main(String[] a) throws Exception {
        // ---- the table
        check("unknown / missing id falls back to Classic", Pace.of(null) == Pace.CLASSIC && Pace.of("x") == Pace.CLASSIC && Pace.of("bullet") == Pace.BULLET, "");
        check("polling gets faster: Bullet < Blitz < Classic", Pace.BULLET.samplePeriodMs < Pace.BLITZ.samplePeriodMs && Pace.BLITZ.samplePeriodMs < Pace.CLASSIC.samplePeriodMs, "");
        check("fixed think times: Bullet < Blitz (Stockfish and Carballo)", Pace.BULLET.thinkMs(false, 3000) < Pace.BLITZ.thinkMs(false, 3000) && Pace.BULLET.thinkMs(true, 3000) < Pace.BLITZ.thinkMs(true, 3000), "");
        check("Bullet / Blitz ignore the slider", Pace.BULLET.thinkMs(false, 3000) == 250 && Pace.BULLET.thinkMs(false, 300) == 250 && Pace.BLITZ.thinkMs(true, 3000) == 900, "");
        check("Classic uses the slider (+350 ms for Carballo, capped)", Pace.CLASSIC.thinkMs(false, 1500) == 1500 && Pace.CLASSIC.thinkMs(true, 1500) == 1850 && Pace.CLASSIC.thinkMs(true, 4400) == 4500, "");
        check("only Classic shows a quick first arrow and may keep thinking", Pace.CLASSIC.quickFirst && Pace.CLASSIC.mayDeepen && !Pace.BULLET.quickFirst && !Pace.BULLET.mayDeepen && !Pace.BLITZ.quickFirst && !Pace.BLITZ.mayDeepen, "");
        check("a change waiting for confirmation is polled every 60 ms in every profile", Pace.BULLET.nextDelayMs(true) == 60 && Pace.CLASSIC.nextDelayMs(true) == 60 && Pace.BULLET.nextDelayMs(false) == 110 && Pace.CLASSIC.nextDelayMs(false) == 420, "");

        // ---- latency budget: worst case = find the change + confirm it + think (+ ~120 ms for drawing / thread hops)
        final int OVERHEAD = 120;
        long oldFirst = 420 + 420 + 150 + OVERHEAD;                       // 0.42 s polling twice + quick Carballo
        long oldFinal = 420 + 420 + 1850 + OVERHEAD;                      // ... + 1.5 s slider + 0.35 s for Carballo
        long bulletSf = Pace.BULLET.samplePeriodMs + Pace.PENDING_PERIOD_MS + Pace.BULLET.thinkMs(false, 0) + OVERHEAD;
        long bulletCb = Pace.BULLET.samplePeriodMs + Pace.PENDING_PERIOD_MS + Pace.BULLET.thinkMs(true, 0) + OVERHEAD;
        long blitzSf = Pace.BLITZ.samplePeriodMs + Pace.PENDING_PERIOD_MS + Pace.BLITZ.thinkMs(false, 0) + OVERHEAD;
        System.out.println("INFO  worst-case delay from the opponent's move to the (final) arrow:  before " + oldFirst + " ms first arrow / " + oldFinal + " ms final;  Bullet " + bulletSf + " ms (Stockfish) / " + bulletCb + " ms (Carballo);  Blitz " + blitzSf + " ms (Stockfish)");
        check("Bullet answers in under 0.6 s (Stockfish) and under 0.8 s (Carballo), worst case", bulletSf < 600 && bulletCb < 800, bulletSf + " / " + bulletCb);
        check("Bullet is at least 4x faster than the old final arrow", bulletSf * 4 <= oldFinal, "");

        // ---- engine with the quick phase off
        CarballoEngine cb = new CarballoEngine(8);
        String fen = "6k1/5ppp/8/8/8/8/8/R3K3 w Q - 0 1";               // Ra8# is the move
        Fake sf = new Fake("fine", "e1e2");
        HybridEngine h = new HybridEngine(cb, sf);
        h.setQuickPhase(false);
        final int[] quicks = {0};
        long t0 = System.currentTimeMillis();
        List<Pv> r = h.topMoves(fen, null, 250, 1, q -> quicks[0]++);
        check("quick phase off: no quick arrow, one answer from the main engine", quicks[0] == 0 && r.size() == 1 && r.get(0).uci.equals("e1e2") && sf.calls == 1, "quick calls " + quicks[0]);

        Fake dead = new Fake("throw", "x");
        HybridEngine h2 = new HybridEngine(cb, dead); h2.setQuickPhase(false);
        r = h2.topMoves(fen, null, 400, 1);
        check("quick phase off + Stockfish dies: the safety net still gives a sound move (computed on demand)", r.size() == 1 && r.get(0).uci.equals("a1a8") && h2.takeStockfishError() != null, r.isEmpty() ? "empty" : r.get(0).uci);
        Fake illegal = new Fake("fine", "e1e5");
        HybridEngine h3 = new HybridEngine(cb, illegal); h3.setQuickPhase(false);
        r = h3.topMoves(fen, null, 400, 1);
        check("quick phase off + an illegal Stockfish move: replaced by Carballo's", r.size() == 1 && r.get(0).uci.equals("a1a8") && h3.name().contains("rejected"), h3.name());

        HybridEngine h4 = new HybridEngine(cb, null); h4.setQuickPhase(false);
        long s0 = System.currentTimeMillis();
        r = h4.topMoves(fen, null, Pace.BULLET.thinkMs(true, 0), 1);
        long took = System.currentTimeMillis() - s0;
        check("Carballo alone in Bullet: one search, finds the mate, back within 1 s", r.size() == 1 && r.get(0).uci.equals("a1a8") && took < 1000, took + " ms");
        int quickN = 0; HybridEngine h5 = new HybridEngine(cb, null); h5.setQuickPhase(true);
        final int[] q5 = {0}; h5.topMoves(fen, null, 600, 1, q -> q5[0]++);
        check("quick phase on (Classic): the quick arrow still comes first", q5[0] == 1, "");
        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
