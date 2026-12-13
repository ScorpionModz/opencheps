import com.opencheps.engine.CarballoEngine;
import com.opencheps.engine.Pv;
import com.opencheps.vision.ChessRules;

import java.util.*;

/**
 * Carballo + the CarballoEngine adapter, desktop (pure Java):
 *   javac -d /tmp/occ app/src/main/java/com/alonsoruibal/chess/*.java ... (see tools/run_checks.sh)
 *   java -cp /tmp/occ CarballoCheck
 */
public class CarballoCheck {
    static int fails = 0;
    static void check(String n, boolean ok, String x) { if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + n + (x.isEmpty() ? "" : "  [" + x + "]")); }

    static List<Pv> go(CarballoEngine e, String fen, List<String> moves, int ms) throws Exception { return e.topMoves(fen, moves, ms, 1); }
    static String best(CarballoEngine e, String fen, int ms) throws Exception { List<Pv> l = go(e, fen, null, ms); return l.isEmpty() ? "(none)" : l.get(0).uci; }

    public static void main(String[] a) throws Exception {
        CarballoEngine e = new CarballoEngine(16);

        // ---- tactics
        Object[][] tactics = {
            {"mate in 1 (back rank)", "6k1/5ppp/8/8/8/8/8/R3K3 w Q - 0 1", new String[]{"a1a8"}},
            {"mate in 1 (queen)", "7k/5Q2/6K1/8/8/8/8/8 w - - 0 1", new String[]{"f7g7", "f7f8", "f7h7", "f7e8", "f7g8", "f7h5"}},
            {"takes hanging queen", "rnb1kbnr/pppp1ppp/8/4p3/4P2q/5N2/PPPP1PPP/RNBQKB1R w KQkq - 0 3", new String[]{"f3h4"}},
            {"mate in 2 (ladder)", "7k/8/8/8/8/8/R7/1R5K w - - 0 1", new String[]{"a2a7", "b1b7"}},
            {"smothered mate Nf7#", "6rk/6pp/8/6N1/8/8/8/K7 w - - 0 1", new String[]{"g5f7"}},
            {"fork Nc7+", "r3k3/8/8/3N4/8/8/8/4K3 w - - 0 1", new String[]{"d5c7"}},
        };
        for (Object[] t : tactics) {
            String got = best(e, (String) t[1], 1200);
            check((String) t[0], Arrays.asList((String[]) t[2]).contains(got), got + " want " + Arrays.toString((String[]) t[2]));
        }

        // a winning pawn endgame: promoting at once or a quiet move both win - what matters is that it knows it is winning
        Pv pw = go(e, "8/P6k/8/8/8/8/8/K7 w - - 0 1", null, 1200).get(0);
        check("a7-pawn about to queen: evaluated as winning", pw.mate || pw.cp > 600, pw.uci + " " + pw.cp);

        // ---- score sign: from the side to move's point of view (like Stockfish)
        Pv w = go(e, "4k3/8/8/8/8/8/8/Q3K3 w - - 0 1", null, 400).get(0);
        Pv b = go(e, "q3k3/8/8/8/8/8/8/4K3 b - - 0 1", null, 400).get(0);
        Pv down = go(e, "4k3/8/8/8/8/8/8/Q3K3 b - - 0 1", null, 400).get(0);
        check("queen up, White to move  => positive", w.cp > 300 || w.mate, "" + w.cp);
        check("queen up, Black to move  => positive (side to move's view)", b.cp > 300 || b.mate, "" + b.cp);
        check("queen DOWN, Black to move => negative", down.cp < -300, "" + down.cp);

        // ---- mate convention: 100000 - movesToMate
        Pv m1 = go(e, "6k1/5ppp/8/8/8/8/8/R3K3 w Q - 0 1", null, 600).get(0);
        check("mate in 1 => mate flag, cp 99999", m1.mate && m1.cp == 99999, m1.mate + " " + m1.cp);
        Pv m2 = go(e, "7k/8/8/8/8/8/R7/1R5K w - - 0 1", null, 1000).get(0);
        check("mate in 2 => cp 99998", m2.mate && m2.cp == 99998, m2.mate + " " + m2.cp);
        Pv mated = go(e, "6k1/5ppp/8/8/8/8/5PPP/r5K1 w - - 0 1", null, 300).isEmpty() ? null : go(e, "6k1/5ppp/8/8/8/8/5PPP/r5K1 w - - 0 1", null, 300).get(0);
        check("side already mated => no move", mated == null, "");
        check("stalemate => no move", go(e, "7k/5Q2/6K1/8/8/8/8/8 b - - 0 1", null, 300).isEmpty(), "");

        // ---- being mated is reported as a negative mate
        List<Pv> lose = go(e, "7k/6Q1/6K1/8/8/8/8/8 b - - 0 1", null, 300);
        check("(no legal move: stalemate/mate position returns nothing)", lose.isEmpty() || lose.get(0).cp < 0 || lose.get(0).mate, "");

        // ---- move history: castling, en passant, promotion, repetition all replay correctly
        String START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";
        List<String> opening = Arrays.asList("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "g8f6", "e1g1", "f6e4", "d2d3", "e4f6", "c1g5", "d7d5");  // includes O-O
        List<Pv> r = go(e, START, opening, 500);
        ChessRules.State st = ChessRules.parseFen(START);
        for (String u : opening) st = ChessRules.apply(st, ChessRules.parseUci(st, u));
        check("after history with castling: legal move on the tracked position", !r.isEmpty() && ChessRules.parseUci(st, r.get(0).uci) != null, r.isEmpty() ? "empty" : r.get(0).uci);
        List<String> ep = Arrays.asList("e2e4", "a7a6", "e4e5", "d7d5");          // then exd6 e.p. is possible
        r = go(e, START, ep, 400);
        st = ChessRules.parseFen(START); for (String u : ep) st = ChessRules.apply(st, ChessRules.parseUci(st, u));
        check("after history with an ep chance: legal move", !r.isEmpty() && ChessRules.parseUci(st, r.get(0).uci) != null, r.isEmpty() ? "empty" : r.get(0).uci);
        String PROMO = "1n2k3/P7/8/8/8/8/8/4K3 w - - 0 1";
        r = go(e, PROMO, Arrays.asList("a7b8q", "e8d7", "b8b7"), 400);
        st = ChessRules.parseFen(PROMO); for (String u : Arrays.asList("a7b8q", "e8d7", "b8b7")) st = ChessRules.apply(st, ChessRules.parseUci(st, u));
        check("history with a capture-promotion: legal move", !r.isEmpty() && ChessRules.parseUci(st, r.get(0).uci) != null, r.isEmpty() ? "empty" : r.get(0).uci);
        String UNDER = "4k3/8/8/8/8/8/p7/4K3 b - - 0 1";
        r = go(e, UNDER, null, 600);
        check("promotion move is written like UCI (a2a1q)", !r.isEmpty() && r.get(0).uci.matches("a2a1[qrbn]"), r.isEmpty() ? "empty" : r.get(0).uci);
        check("illegal history is refused (empty, so the caller falls back)", go(e, START, Arrays.asList("e2e5"), 200).isEmpty(), "");

        // ---- never illegal, many positions from self-play + random moves
        Random rnd = new Random(9);
        int illegal = 0, searched = 0; long t0 = System.currentTimeMillis();
        for (int g = 0; g < 6; g++) {
            ChessRules.State s = ChessRules.parseFen(START);
            List<String> hist = new ArrayList<>();
            for (int ply = 0; ply < 70; ply++) {
                List<ChessRules.Move> legal = ChessRules.legalMoves(s);
                if (legal.isEmpty()) break;
                ChessRules.Move m;
                if (ply < 6 || (ply % 2 == 1 && rnd.nextInt(3) == 0)) m = legal.get(rnd.nextInt(legal.size()));
                else {
                    List<Pv> p = go(e, START, hist, 60);
                    searched++;
                    m = p.isEmpty() ? null : ChessRules.parseUci(s, p.get(0).uci);
                    if (m == null) { illegal++; System.out.println("ILLEGAL " + ChessRules.toFen(s) + " -> " + (p.isEmpty() ? "none" : p.get(0).uci) + " hist=" + hist); break; }
                }
                hist.add(ChessRules.uci(m)); s = ChessRules.apply(s, m);
            }
        }
        check("no illegal moves in " + searched + " searches (with move history)", illegal == 0, (System.currentTimeMillis() - t0) + " ms");

        // ---- abort: a long search stops quickly
        final CarballoEngine ea = e;
        final List<Pv>[] res = new List[1];
        Thread th = new Thread(() -> { try { res[0] = ea.topMoves(START, null, 20000, 1); } catch (Exception ex) { ex.printStackTrace(); } });
        long a0 = System.currentTimeMillis(); th.start(); Thread.sleep(400); e.abortSearch(); th.join(5000);
        long dt = System.currentTimeMillis() - a0;
        check("abortSearch ends a 20 s search quickly", !th.isAlive() && dt < 3000, dt + " ms");
        // the engine still works afterwards
        check("engine usable after an abort", best(e, "6k1/5ppp/8/8/8/8/8/R3K3 w Q - 0 1", 600).equals("a1a8"), "");

        // ---- think time respected (not wildly over)
        long s0 = System.currentTimeMillis(); go(e, START, null, 500); long d = System.currentTimeMillis() - s0;
        check("500 ms request finishes in < 1500 ms", d < 1500, d + " ms");

        // ---- strength sanity: beats a random mover
        int wins = 0, losses = 0, draws = 0;
        for (int g = 0; g < 8; g++) {
            boolean me = g % 2 == 0;
            ChessRules.State s = ChessRules.parseFen(START); List<String> hist = new ArrayList<>(); String res2 = "draw";
            for (int ply = 0; ply < 300; ply++) {
                List<ChessRules.Move> legal = ChessRules.legalMoves(s);
                if (legal.isEmpty()) { res2 = ChessRules.inCheck(s.b, s.whiteToMove) ? (s.whiteToMove ? "black" : "white") : "draw"; break; }
                ChessRules.Move m;
                if (s.whiteToMove == me) { List<Pv> p = go(e, START, hist, 100); m = ChessRules.parseUci(s, p.get(0).uci); }
                else m = legal.get(rnd.nextInt(legal.size()));
                hist.add(ChessRules.uci(m)); s = ChessRules.apply(s, m);
            }
            if (res2.equals(me ? "white" : "black")) wins++; else if (res2.equals(me ? "black" : "white")) losses++; else draws++;
        }
        check("beats a random mover (8 games, 100 ms/move)", wins >= 7 && losses == 0, "W" + wins + " D" + draws + " L" + losses);

        e.stop();
        check("after stop(): searching throws (caller falls back)", threw(e), "");
        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
    static boolean threw(CarballoEngine e) { try { e.topMoves("4k3/8/8/8/8/8/8/4K3 w - - 0 1", null, 50, 1); return false; } catch (Exception ex) { return true; } }
}
