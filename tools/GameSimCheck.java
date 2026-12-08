import com.opencheps.engine.BuiltinEngine;
import com.opencheps.engine.Pv;
import com.opencheps.vision.ChessRules;
import com.opencheps.vision.ChessRules.*;

import java.util.*;

/**
 * End-to-end check of the "follow the game + pick the move" logic WITHOUT a phone:
 * whole games are played (you = built-in engine, opponent = random / weak engine) and the
 * screen is simulated: frames are sometimes taken after ONE ply, sometimes after TWO or THREE
 * (the bot answered before we looked), with a one-square piece misread now and then, with
 * White or Black at the bottom. The tracker below is the same logic as ScreenCaptureService
 * (explainMoves + the "other side to move" retry + game record).
 *
 *   javac -d /tmp/ocg app/src/main/java/com/opencheps/engine/{Pv,Engine,BuiltinEngine}.java app/src/main/java/com/opencheps/vision/ChessRules.java tools/GameSimCheck.java
 *   java -cp /tmp/ocg GameSimCheck
 */
public class GameSimCheck {
    static int fails = 0; static boolean quietPass = true;
    static void check(String name, boolean ok, String extra) {
        if (!ok) { fails++; if (fails <= 25) System.out.println("FAIL " + name + (extra == null || extra.isEmpty() ? "" : "  [" + extra + "]")); }
        else if (quietPass == false) System.out.println("PASS " + name);
    }

    // ---- tracker = service logic
    static State tracked; static boolean userWhite; static boolean whiteAtBottom;
    static String baseFen; static List<String> record = new ArrayList<>(); static String lastOpp = "";

    static void startRecord(State s) { baseFen = ChessRules.toFen(s); record.clear(); lastOpp = ""; }

    static Explained explainChange(char[][] grid) {
        char[] target = ChessRules.fromGrid(grid, whiteAtBottom);
        return ChessRules.explainEither(tracked, target, 3);
    }

    static boolean observe(char[][] grid) {
        Explained x = explainChange(grid);
        if (x == null) return false;
        if (baseFen == null || x.before.get(0).whiteToMove != tracked.whiteToMove) startRecord(x.before.get(0));
        String opp = "";
        for (int i = 0; i < x.moves.size(); i++) {
            State b = x.before.get(i);
            if (b.whiteToMove != userWhite) opp = ChessRules.san(b, x.moves.get(i));
            record.add(ChessRules.uci(x.moves.get(i)));
        }
        lastOpp = opp;
        tracked = x.end;
        return true;
    }

    static char[][] screen(char[] placement, Random rnd, double misread) {
        char[][] g = ChessRules.toGrid(placement, whiteAtBottom);
        if (rnd.nextDouble() < misread) {
            List<int[]> occ = new ArrayList<>();
            for (int r = 0; r < 8; r++) for (int f = 0; f < 8; f++) if (g[r][f] != '.') occ.add(new int[]{r, f});
            int[] sq = occ.get(rnd.nextInt(occ.size()));
            char c = g[sq[0]][sq[1]];
            boolean white = Character.isUpperCase(c);
            char[] kinds = "PNBRQ".toCharArray();
            char n;
            do { n = kinds[rnd.nextInt(kinds.length)]; } while (n == Character.toUpperCase(c));
            if (c == 'K' || c == 'k') n = c;                                  // kings are never misread
            g[sq[0]][sq[1]] = white ? n : Character.toLowerCase(n);
        }
        return g;
    }

    static String placementOnly(State s) { return new String(s.b); }

    static class Stats { int games, plies, observations, multi, misreads, userTurns, oppMovesChecked, castles, eps, promos, captures, mates, draws; }

    static void playGame(Random rnd, boolean white, Stats st, BuiltinEngine me, BuiltinEngine bot, String startFen, int maxPlies, double misreadP) {
        userWhite = white; whiteAtBottom = white;
        State truth = ChessRules.parseFen(startFen);
        tracked = truth;                                  // bootstrap: calibration reads the start position
        startRecord(truth);
        List<String> trueMoves = new ArrayList<>();
        int pending = 0; int pendingOppIdx = -1; String pendingOppSan = "";
        st.games++;
        String ctx = (white ? "White" : "Black") + " game";
        for (int ply = 0; ply < maxPlies; ply++) {
            List<Move> legal = ChessRules.legalMoves(truth);
            if (legal.isEmpty()) { if (ChessRules.inCheck(truth.b, truth.whiteToMove)) st.mates++; else st.draws++; break; }
            boolean userMoves = truth.whiteToMove == userWhite;
            Move m;
            if (userMoves) {
                // the tracker must be exactly in sync on the user's turn, and the engine must answer legally
                check(ctx + ": tracked placement == screen on my turn (ply " + ply + ")", ChessRules.samePlacement(tracked.b, truth.b), "");
                check(ctx + ": tracked says MY turn (ply " + ply + ")", tracked.whiteToMove == truth.whiteToMove, "");
                // the game record must replay to exactly the tracked position
                State replay = ChessRules.parseFen(baseFen);
                boolean ok = replay != null;
                for (String u : record) { Move rm = ok ? ChessRules.parseUci(replay, u) : null; if (rm == null) { ok = false; break; } replay = ChessRules.apply(replay, rm); }
                check(ctx + ": record replays to tracked position (ply " + ply + ")",
                      ok && ChessRules.samePlacement(replay.b, tracked.b) && replay.whiteToMove == tracked.whiteToMove, baseFen + " +" + record.size());
                // opponent's last move reported correctly (only when the opponent moved right before)
                if (pendingOppIdx >= 0) { st.oppMovesChecked++; check(ctx + ": opponent move reported", lastOpp.equals(pendingOppSan), "got '" + lastOpp + "' want '" + pendingOppSan + "'"); }
                List<Pv> r = me.topMoves(baseFen, new ArrayList<>(record), 40, 1);
                st.userTurns++;
                Move em = r.isEmpty() ? null : ChessRules.parseUci(tracked, r.get(0).uci);
                check(ctx + ": engine move legal on tracked position (ply " + ply + ")", em != null, r.isEmpty() ? "none" : r.get(0).uci);
                m = em != null ? em : legal.get(0);
                if (pending == 0) { pendingOppIdx = -1; pendingOppSan = ""; }
            } else {
                if (rnd.nextInt(10) < 3) m = legal.get(rnd.nextInt(legal.size()));
                else { List<Pv> r = bot.best(ChessRules.toFen(truth), 10); m = r.isEmpty() ? legal.get(0) : ChessRules.parseUci(truth, r.get(0).uci); if (m == null) m = legal.get(0); }
            }
            String san = ChessRules.san(truth, m);
            char piece = truth.b[m.from];
            if ((piece == 'K' || piece == 'k') && Math.abs(m.to - m.from) == 2) st.castles++;
            if (m.promo != 0) st.promos++;
            if (truth.b[m.to] != '.') st.captures++;
            if ((piece == 'P' || piece == 'p') && m.to == truth.ep && (m.from % 8) != (m.to % 8)) st.eps++;
            truth = ChessRules.apply(truth, m);
            trueMoves.add(ChessRules.uci(m));
            pending++;
            if (!userMoves) { pendingOppIdx = ply; pendingOppSan = san; }

            // when does the "screen reader" take a frame?
            boolean look = pending >= 3 || truth.whiteToMove == userWhite || rnd.nextInt(10) < 6;   // the app only advises after seeing the board on my turn
            if (!look) continue;
            // opponent's move is last in this window?  (the app reports the LAST opponent move)
            char[][] g = screen(truth.b, rnd, misreadP);
            st.observations++; if (pending > 1) st.multi++;
            boolean hadMisread = !Arrays.deepEquals(g, ChessRules.toGrid(truth.b, whiteAtBottom));
            if (hadMisread) st.misreads++;
            boolean ok = observe(g);
            check(ctx + ": frame explained after " + pending + " plies (ply " + ply + ")", ok, ok ? "" : "FEN " + ChessRules.toFen(truth));
            if (!ok) { // service would re-sync after 3 identical frames: simulate that
                tracked = new State(ChessRules.fromGrid(g, whiteAtBottom), truth.whiteToMove, truth.wK, truth.wQ, truth.bK, truth.bQ, -1);
                startRecord(tracked);
            } else {
                check(ctx + ": tracked placement equals truth (ply " + ply + ")", ChessRules.samePlacement(tracked.b, truth.b), "");
                check(ctx + ": whose turn is right (ply " + ply + ")", tracked.whiteToMove == truth.whiteToMove, "");
            }
            pending = 0;
            if (pendingOppIdx < 0 || ply - pendingOppIdx > 2) { /* opponent move not in this window */ }
            if (userMoves) { /* user's move observed; opponent not yet */ pendingOppIdx = -1; pendingOppSan = ""; }
        }
        st.plies += trueMoves.size();
    }

    public static void main(String[] args) {
        BuiltinEngine me = new BuiltinEngine(), bot = new BuiltinEngine();
        Stats st = new Stats();
        long seed = args.length > 0 ? Long.parseLong(args[0]) : 2026;
        int games = args.length > 1 ? Integer.parseInt(args[1]) : 16;
        double misread = args.length > 2 ? Double.parseDouble(args[2]) : 0.12;
        Random rnd = new Random(seed);
        String START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";
        for (int g = 0; g < games; g++) playGame(rnd, g % 2 == 0, st, me, bot, START, 140, misread);
        System.out.println("INFO  games=" + st.games + " plies=" + st.plies + " frames=" + st.observations + " (multi-ply " + st.multi
                + ", misreads " + st.misreads + ") my-turn checks=" + st.userTurns + " opp moves verified=" + st.oppMovesChecked
                + " castles=" + st.castles + " ep=" + st.eps + " promos=" + st.promos + " captures=" + st.captures + " mates=" + st.mates);

        // ---- special positions: en passant, castling both sides, promotion with capture, mid-game start
        String[][] special = {
            {"4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1", "e5d6", "ep capture"},
            {"r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1", "e1g1", "castle king side"},
            {"r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1", "e1c1", "castle queen side"},
            {"r3k2r/8/8/8/8/8/8/R3K2R b KQkq - 0 1", "e8c8", "black castles queen side"},
            {"1n2k3/P7/8/8/8/8/8/4K3 w - - 0 1", "a7b8q", "promotion with capture"},
            {"4k3/8/8/8/8/8/p7/4K3 b - - 0 1", "a2a1n", "underpromotion"},
        };
        for (String[] sp : special) {
            for (int bottomWhite = 0; bottomWhite < 2; bottomWhite++) {
                whiteAtBottom = bottomWhite == 1; userWhite = true;
                State s = ChessRules.parseFen(sp[0]);
                tracked = s; startRecord(s);
                Move m = ChessRules.parseUci(s, sp[1]);
                check(sp[2] + ": move legal", m != null, "");
                State n = ChessRules.apply(s, m);
                boolean ok = observe(ChessRules.toGrid(n.b, whiteAtBottom));
                check(sp[2] + " (" + (whiteAtBottom ? "White" : "Black") + " at bottom): followed", ok && ChessRules.samePlacement(tracked.b, n.b)
                        && tracked.whiteToMove == n.whiteToMove, "");
                check(sp[2] + ": castling rights / ep exact", ok && ChessRules.toFen(tracked).equals(ChessRules.toFen(n)), ok ? ChessRules.toFen(tracked) + " vs " + ChessRules.toFen(n) : "");
            }
        }
        // SAN checks
        State s0 = ChessRules.parseFen(START);
        check("SAN e4", ChessRules.san(s0, ChessRules.parseUci(s0, "e2e4")).equals("e4"), "");
        check("SAN Nf3", ChessRules.san(s0, ChessRules.parseUci(s0, "g1f3")).equals("Nf3"), "");
        State sA = ChessRules.parseFen("4k3/8/8/8/8/8/8/R3K2R w KQ - 0 1");
        check("SAN O-O", ChessRules.san(sA, ChessRules.parseUci(sA, "e1g1")).equals("O-O"), "");
        check("SAN O-O-O", ChessRules.san(sA, ChessRules.parseUci(sA, "e1c1")).equals("O-O-O"), "");
        State sD = ChessRules.parseFen("6k1/5ppp/8/8/8/8/8/R3K3 w - - 0 1");
        check("SAN back-rank mate Ra8#", ChessRules.san(sD, ChessRules.parseUci(sD, "a1a8")).equals("Ra8#"), ChessRules.san(sD, ChessRules.parseUci(sD, "a1a8")));
        State sE = ChessRules.parseFen("4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1");
        check("SAN en passant exd6", ChessRules.san(sE, ChessRules.parseUci(sE, "e5d6")).equals("exd6"), ChessRules.san(sE, ChessRules.parseUci(sE, "e5d6")));
        State sF = ChessRules.parseFen("4k3/8/8/8/8/8/4K3/R6R w - - 0 1");
        check("SAN rook disambiguation Rae1", ChessRules.san(sF, ChessRules.parseUci(sF, "a1d1")).equals("Rad1"), ChessRules.san(sF, ChessRules.parseUci(sF, "a1d1")));

        // ---- lost sync: 5 plies at once cannot be explained -> must be reported (service re-syncs from screen)
        {
            whiteAtBottom = true; userWhite = true;
            State s = ChessRules.parseFen(START); tracked = s; startRecord(s);
            State t = s;
            String[] mvs = {"e2e4", "e7e5", "g1f3", "b8c6", "f1c4"};
            for (String u : mvs) t = ChessRules.apply(t, ChessRules.parseUci(t, u));
            check("5 plies at once is NOT silently misread", !observe(ChessRules.toGrid(t.b, true)) && ChessRules.samePlacement(tracked.b, s.b), "");
            // after a re-sync (turn from the board: nothing proves it, so tracker is told the truth here) it follows again
            tracked = t; startRecord(t);
            State t2 = ChessRules.apply(t, ChessRules.parseUci(t, "g8f6"));
            check("follows again after re-sync", observe(ChessRules.toGrid(t2.b, true)) && lastOpp.equals("Nf6"), lastOpp);
        }
        // ---- wrong turn guess is repaired: tracker thinks it's White's turn but Black moved
        {
            whiteAtBottom = false; userWhite = false;
            State s = ChessRules.parseFen("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1");
            tracked = ChessRules.withTurn(s, true); startRecord(tracked);          // wrong guess
            State n = ChessRules.apply(s, ChessRules.parseUci(s, "e7e5"));
            boolean ok = observe(ChessRules.toGrid(n.b, false));
            check("wrong turn guess repaired by next move", ok && tracked.whiteToMove && ChessRules.samePlacement(tracked.b, n.b), "");
        }
        // ---- misread knight/pawn on the moved piece is repaired to the true piece
        {
            whiteAtBottom = true; userWhite = true;
            State s = ChessRules.parseFen(START); tracked = s; startRecord(s);
            State n = ChessRules.apply(s, ChessRules.parseUci(s, "g1f3"));
            char[][] g = ChessRules.toGrid(n.b, true);
            g[5][5] = 'P';                                                     // knight on f3 read as a pawn
            check("misread moved knight repaired", observe(g) && tracked.b[5 * 8 + 5] == 'N', "");
        }

        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
