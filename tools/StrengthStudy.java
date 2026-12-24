import com.opencheps.engine.CarballoEngine;
import com.opencheps.engine.Pv;
import com.opencheps.vision.ChessRules;
import java.util.*;

/**
 * How much does a shorter think time cost?  Carballo at several budgets against a 3 s reference on positions
 * from real games: how often does it pick the same move, and how often does it pick a move the reference
 * considers clearly worse (the reference's own score for that move is not available, so the second number is
 * "different move AND the reference evaluates the position after our move at least 80 cp lower").
 * Not part of run_checks.sh (it takes ~3 minutes).
 */
public class StrengthStudy {
    public static void main(String[] a) throws Exception {
        int N = a.length > 0 ? Integer.parseInt(a[0]) : 24;
        CarballoEngine gen = new CarballoEngine(8), ref = new CarballoEngine(32), test = new CarballoEngine(16);
        Random rnd = new Random(12);
        String START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";
        List<String[]> pos = new ArrayList<>();                 // [fen, history joined]
        while (pos.size() < N) {
            ChessRules.State s = ChessRules.parseFen(START); List<String> hist = new ArrayList<>();
            int stop = 14 + rnd.nextInt(60);
            for (int ply = 0; ply < stop; ply++) {
                List<ChessRules.Move> legal = ChessRules.legalMoves(s); if (legal.isEmpty()) break;
                ChessRules.Move m;
                if (rnd.nextInt(6) == 0 || ply < 6) m = legal.get(rnd.nextInt(legal.size()));
                else { List<Pv> p = gen.topMoves(START, hist, 40, 1); m = p.isEmpty() ? legal.get(0) : ChessRules.parseUci(s, p.get(0).uci); }
                hist.add(ChessRules.uci(m)); s = ChessRules.apply(s, m);
            }
            if (ChessRules.legalMoves(s).size() >= 3) pos.add(new String[]{ChessRules.toFen(s), String.join(" ", hist)});
        }
        int[] budgets = {120, 250, 450, 900, 1850};
        int[] same = new int[budgets.length], worse = new int[budgets.length];
        for (String[] p : pos) {
            List<String> hist = p[1].isEmpty() ? new ArrayList<>() : Arrays.asList(p[1].split(" "));
            List<Pv> rp = ref.topMoves(START, hist, 3000, 1);
            if (rp.isEmpty()) continue;
            String best = rp.get(0).uci; int bestCp = rp.get(0).cp;
            for (int i = 0; i < budgets.length; i++) {
                List<Pv> tp = test.topMoves(START, hist, budgets[i], 1);
                if (tp.isEmpty()) continue;
                if (tp.get(0).uci.equals(best)) { same[i]++; continue; }
                // evaluate the position after OUR move with the reference (from the mover's point of view)
                List<String> h2 = new ArrayList<>(hist); h2.add(tp.get(0).uci);
                List<Pv> ev = ref.topMoves(START, h2, 800, 1);
                int ourCp = ev.isEmpty() ? 0 : -ev.get(0).cp;
                if (bestCp - ourCp >= 80) worse[i]++;
            }
        }
        System.out.println("positions: " + pos.size() + "  (reference: Carballo 3 s, 32 MB)");
        for (int i = 0; i < budgets.length; i++)
            System.out.printf("think %4d ms : same move as the 3 s search %5.1f %%   clearly worse move (>= 0.8 pawn) %4.1f %%%n", budgets[i], 100.0 * same[i] / pos.size(), 100.0 * worse[i] / pos.size());
    }
}
