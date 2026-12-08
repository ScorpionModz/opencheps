import com.opencheps.engine.BuiltinEngine;
import com.opencheps.engine.Pv;
import com.opencheps.vision.ChessRules;

import java.util.*;

/**
 * Desktop check of the built-in engine:
 *   javac -d /tmp/oce app/src/main/java/com/opencheps/engine/{Pv,Engine,BuiltinEngine}.java app/src/main/java/com/opencheps/vision/ChessRules.java tools/EngineCheck.java
 *   java -cp /tmp/oce EngineCheck
 */
public class EngineCheck {
    static int fails = 0;
    static void check(String name, boolean ok, String extra) {
        if (!ok) fails++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + (extra.isEmpty() ? "" : "  [" + extra + "]"));
    }

    static String bestUci(BuiltinEngine e, String fen, int ms) {
        List<Pv> l = e.best(fen, ms);
        return l.isEmpty() ? "(none)" : l.get(0).uci;
    }

    public static void main(String[] a) {
        BuiltinEngine e = new BuiltinEngine();

        // ---- move generator == ChessRules (perft)
        String[][] perfts = {
            {"rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", "4", "197281"},
            {"r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1", "3", "97862"},
            {"8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1", "5", "674624"},
            {"r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1", "4", "422333"},
            {"rnbq1k1r/pp1Pbppp/2p5/8/2B5/8/PPP1NnPP/RNBQK2R w KQ - 1 8", "3", "62379"},
            {"r4rk1/1pp1qppp/p1np1n2/2b1p1B1/2B1P1b1/P1NP1N2/1PP1QPPP/R4RK1 w - - 0 10", "3", "89890"},
        };
        for (String[] p : perfts) {
            long got = e.perft(p[0], Integer.parseInt(p[1]));
            check("perft d" + p[1] + " " + p[0].substring(0, Math.min(24, p[0].length())), got == Long.parseLong(p[2]), got + " want " + p[2]);
        }

        // ---- tactics (must find the best move)
        Object[][] tactics = {
            {"mate in 1 (back rank)", "6k1/5ppp/8/8/8/8/8/R3K3 w Q - 0 1", new String[]{"a1a8"}},
            {"mate in 1 (queen)", "7k/5Q2/6K1/8/8/8/8/8 w - - 0 1", new String[]{"f7g7", "f7f8", "f7h7"}},
            {"takes hanging queen", "rnb1kbnr/pppp1ppp/8/4p3/4P2q/5N2/PPPP1PPP/RNBQKB1R w KQkq - 0 3", new String[]{"f3h4"}},
            {"mate in 2 (Ra6 ladder)", "7k/8/8/8/8/8/R7/1R5K w - - 0 1", new String[]{"a2a7", "b1b7"}},
            {"escapes with queen out of attack", "4k3/8/8/8/3q4/8/4N3/4K3 b - - 0 1", new String[]{"d4e4", "d4e3", "d4d1", "d4d2", "d4b2", "d4g1", "d4a1", "d4h4", "d4d8"}},
            {"promotes", "8/P6k/8/8/8/8/8/K7 w - - 0 1", new String[]{"a7a8q"}},
            {"smothered mate Nf7#", "6rk/6pp/8/6N1/8/8/8/K7 w - - 0 1", new String[]{"g5f7"}},
            {"free rook (fork) Nc7+", "r3k3/8/8/3N4/8/8/8/4K3 w - - 0 1", new String[]{"d5c7"}},
        };
        for (Object[] t : tactics) {
            String got = bestUci(e, (String) t[1], 1500);
            boolean ok = Arrays.asList((String[]) t[2]).contains(got);
            check((String) t[0], ok, got + " want " + Arrays.toString((String[]) t[2]));
        }
        // the escape test above only needs "not blundering into Nxd4": verify it is not a move that loses the queen
        {
            ChessRules.State st = ChessRules.parseFen("4k3/8/8/8/3q4/8/4N3/4K3 b - - 0 1");
            String got = bestUci(e, "4k3/8/8/8/3q4/8/4N3/4K3 b - - 0 1", 1000);
            ChessRules.Move m = ChessRules.parseUci(st, got);
            boolean safe = m != null;
            if (safe) {
                ChessRules.State n = ChessRules.apply(st, m);
                // the queen's new square must not be attacked by the knight
                boolean attackedByN = false;
                for (ChessRules.Move r : ChessRules.legalMoves(n)) if (r.to == m.to) attackedByN = true;
                safe = !attackedByN || n.b[m.to] != 'q';
            }
            check("queen move is safe", safe, got);
        }

        // ---- mate / stalemate => no moves
        check("mated position returns nothing", e.best("R5k1/5ppp/8/8/8/8/8/4K3 b - - 0 1", 200).isEmpty(), "");
        check("stalemate returns nothing", e.best("7k/5Q2/6K1/8/8/8/8/8 b - - 0 1", 200).isEmpty(), "");

        // ---- score sign / mate reporting
        List<Pv> mv = e.best("6k1/5ppp/8/8/8/8/8/R3K3 w Q - 0 1", 500);
        check("mate in 1 reported as mate, cp=100000-1", mv.get(0).mate && mv.get(0).cp == 99999, mv.get(0).mate + " " + mv.get(0).cp);
        List<Pv> up = e.best("4k3/8/8/8/8/8/8/Q3K3 w - - 0 1", 500);
        check("queen up is clearly winning", up.get(0).cp > 500 || up.get(0).mate, "" + up.get(0).cp);

        // ---- history: avoid a repetition draw when winning (K+Q vs K, avoid shuffling), repetition seen via moves list
        // After Qa1-a2, Ka8..., engine must still return a legal move with a history list
        List<String> moves = Arrays.asList("e1d1", "e8d8", "d1e1", "d8e8");
        List<Pv> withHist = e.topMoves("4k3/8/8/8/8/8/8/Q3K3 w - - 0 1", moves, 300, 1);
        check("accepts move history, returns legal move", !withHist.isEmpty()
                && ChessRules.parseUci(ChessRules.parseFen("4k3/8/8/8/8/8/8/Q3K3 w - - 0 1"), withHist.get(0).uci) != null, "");

        // ---- never an illegal move + speed, over many random positions from self play
        Random rnd = new Random(7);
        int illegal = 0, positions = 0; long nodes = 0; long t0 = System.currentTimeMillis();
        for (int g = 0; g < 6; g++) {
            ChessRules.State s = ChessRules.parseFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1");
            for (int ply = 0; ply < 60; ply++) {
                List<ChessRules.Move> legal = ChessRules.legalMoves(s);
                if (legal.isEmpty()) break;
                ChessRules.Move chosen;
                if (ply < 8 || ply % 2 == 1 && rnd.nextInt(3) == 0) chosen = legal.get(rnd.nextInt(legal.size()));
                else {
                    List<Pv> r = e.best(ChessRules.toFen(s), 60);
                    positions++;
                    nodes += e.lastNodes();
                    ChessRules.Move m = r.isEmpty() ? null : ChessRules.parseUci(s, r.get(0).uci);
                    if (m == null) { illegal++; System.out.println("ILLEGAL " + ChessRules.toFen(s) + " -> " + (r.isEmpty() ? "none" : r.get(0).uci)); break; }
                    chosen = m;
                }
                s = ChessRules.apply(s, chosen);
            }
        }
        check("no illegal moves in " + positions + " searched positions", illegal == 0, "");
        long dt = Math.max(1, System.currentTimeMillis() - t0);
        System.out.println("INFO  speed ~" + (nodes * 1000 / dt) + " nodes/s (60 ms searches)");

        // ---- strength sanity: built-in at 150 ms must beat a random mover (10 games)
        int wins = 0, draws = 0, losses = 0;
        for (int g = 0; g < 10; g++) {
            boolean engineWhite = g % 2 == 0;
            ChessRules.State s = ChessRules.parseFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1");
            String result = "draw";
            List<String> hist = new ArrayList<>();
            for (int ply = 0; ply < 300; ply++) {
                List<ChessRules.Move> legal = ChessRules.legalMoves(s);
                if (legal.isEmpty()) {
                    result = ChessRules.inCheck(s.b, s.whiteToMove) ? (s.whiteToMove ? "black" : "white") : "draw";
                    break;
                }
                boolean engineMoves = s.whiteToMove == engineWhite;
                ChessRules.Move m;
                if (engineMoves) {
                    List<Pv> r = e.topMoves("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", hist, 150, 1);
                    m = ChessRules.parseUci(s, r.get(0).uci);
                } else m = legal.get(rnd.nextInt(legal.size()));
                hist.add(ChessRules.uci(m));
                s = ChessRules.apply(s, m);
            }
            boolean engineWon = result.equals(engineWhite ? "white" : "black");
            boolean engineLost = result.equals(engineWhite ? "black" : "white");
            if (engineWon) wins++; else if (engineLost) losses++; else draws++;
        }
        check("beats a random mover (10 games)", wins >= 9 && losses == 0, "W" + wins + " D" + draws + " L" + losses);

        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
