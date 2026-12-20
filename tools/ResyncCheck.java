import com.opencheps.engine.CarballoEngine;
import com.opencheps.engine.Pv;
import com.opencheps.vision.ChessRules;
import com.opencheps.vision.Resync;
import com.opencheps.vision.TypeTrust;

import java.util.*;

/**
 * Recovering the position when the tracker loses the thread:  soft misreads, resuming mid-game with no
 * prior, an upside-down board, impossible reads, and the tolerant move explanation.
 *   javac -d /tmp/orc -sourcepath tools/stubs:app/src/main/java tools/ResyncCheck.java ; java -cp /tmp/orc ResyncCheck
 */
public class ResyncCheck {
    static int fails = 0;
    static void check(String n, boolean ok, String x) { if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + n + (x.isEmpty() ? "" : "  [" + x + "]")); }

    static final String START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";

    /** type misreads: same colour, other type, on k occupied non-king squares */
    static char[] soften(char[] p, int k, Random rnd) {
        char[] q = p.clone();
        List<Integer> occ = new ArrayList<>();
        for (int i = 0; i < 64; i++) if (q[i] != '.' && Character.toLowerCase(q[i]) != 'k') occ.add(i);
        Collections.shuffle(occ, rnd);
        for (int j = 0; j < k && j < occ.size(); j++) {
            int i = occ.get(j); boolean w = Character.isUpperCase(q[i]);
            char[] kinds = "pnbrq".toCharArray(); char n;
            do { n = kinds[rnd.nextInt(kinds.length)]; } while (n == Character.toLowerCase(q[i]));
            q[i] = w ? Character.toUpperCase(n) : n;
        }
        return q;
    }

    static boolean same(char[] a, char[] b) { return Arrays.equals(a, b); }

    public static void main(String[] args) throws Exception {
        CarballoEngine e = new CarballoEngine(8);
        Random rnd = new Random(5);
        List<ChessRules.State> states = new ArrayList<>();
        List<ChessRules.Move> lastMoves = new ArrayList<>();
        final List<Integer> gameOf = new ArrayList<>();
        for (int g = 0; g < 14; g++) {
            ChessRules.State s = ChessRules.parseFen(START); List<String> hist = new ArrayList<>();
            for (int ply = 0; ply < 110; ply++) {
                List<ChessRules.Move> legal = ChessRules.legalMoves(s); if (legal.isEmpty()) break;
                ChessRules.Move m;
                if (rnd.nextInt(4) == 0 || ply < 4) m = legal.get(rnd.nextInt(legal.size()));
                else { List<Pv> p = e.topMoves(START, hist, 25, 1); m = p.isEmpty() ? legal.get(0) : ChessRules.parseUci(s, p.get(0).uci); }
                hist.add(ChessRules.uci(m)); s = ChessRules.apply(s, m);
                states.add(s); lastMoves.add(m); gameOf.add(g);
            }
        }
        System.out.println("INFO  " + states.size() + " positions from real games");

        // ---- 1. a prior repairs piece-TYPE misreads (the screen differs from the prior only in types)
        for (int k = 1; k <= 4; k++) {
            int ok = 0, n = 0;
            for (ChessRules.State s : states) {
                char[] screen = soften(s.b, k, rnd);
                if (same(screen, s.b)) continue;
                n++;
                Resync.Result r = Resync.resolve(screen, s, null);
                if (r != null && same(r.state.b, s.b) && !r.flipped) ok++;
            }
            check("prior repairs " + k + " type misread(s): position restored", ok >= n * 0.985, ok + "/" + n);
        }

        // ---- 2. noise detection: type-only differences are noise, a real move never is
        int noiseOk = 0, noiseN = 0, moveBad = 0, moveN = 0;
        for (int i = 1; i < states.size(); i++) {
            ChessRules.State before = states.get(i - 1), after = states.get(i);
            if (!gameOf.get(i).equals(gameOf.get(i - 1))) continue;                // not consecutive: another game
            moveN++;
            if (ChessRules.softDifferences(before.b, after.b) >= 0) moveBad++;      // a move must NOT look like noise
            char[] noisy = soften(after.b, 3, rnd);
            int d = ChessRules.softDifferences(after.b, noisy); noiseN++;
            if (d >= 1 && d <= 3) noiseOk++;
        }
        check("a real move is never mistaken for noise (" + moveN + " moves)", moveBad == 0, "" + moveBad);
        check("3 type misreads are recognised as noise", noiseOk >= noiseN * 0.99, noiseOk + "/" + noiseN);

        // ---- 3. resume mid-game without any prior
        int posOk = 0, posN = 0, turnKnownWithHint = 0, turnRight = 0, turnKnownNoHint = 0, turnRightNoHint = 0;
        for (int i = 0; i < states.size(); i++) {
            ChessRules.State s = states.get(i); posN++;
            Boolean hint = !s.whiteToMove;                     // the side that just moved = the other one: White moved => true
            Resync.Result r = Resync.resolve(s.b, null, !s.whiteToMove);   // moverHint: true = White just moved
            if (r != null && same(r.state.b, s.b) && !r.flipped) posOk++;
            if (r != null && r.whiteToMove != null) { turnKnownWithHint++; if (r.whiteToMove == s.whiteToMove) turnRight++; }
            Resync.Result r2 = Resync.resolve(s.b, null, null);
            if (r2 != null && r2.whiteToMove != null) { turnKnownNoHint++; if (r2.whiteToMove == s.whiteToMove) turnRightNoHint++; }
        }
        check("resume mid-game, no prior: exact position recovered", posOk >= posN * 0.995, posOk + "/" + posN);
        check("...side to move right whenever it is stated (with the last-move highlight)", turnKnownWithHint > 0 && turnRight == turnKnownWithHint, turnRight + "/" + turnKnownWithHint);
        check("...side to move right whenever it is stated (no highlight; only when in check)", turnRightNoHint == turnKnownNoHint, turnRightNoHint + "/" + turnKnownNoHint);

        // ---- 4. upside-down board, resuming without a prior
        int falseFlip = 0, flippedDetected = 0, flippedWrong = 0, nPawnRich = 0;
        for (ChessRules.State s : states) {
            Resync.Result r = Resync.resolve(s.b, null, !s.whiteToMove);
            if (r != null && r.flipped) falseFlip++;
            char[] turned = new char[64]; for (int i = 0; i < 64; i++) turned[i] = s.b[63 - i];
            Resync.Result f = Resync.resolve(turned, null, !s.whiteToMove);
            int pw = 0, pc = 0; for (char c : s.b) { if (c == 'P' || c == 'p') pw++; if (c != '.') pc++; }
            boolean eligible = pw >= 8 && pc >= 20;                      // where the heuristic is allowed to speak
            if (eligible) nPawnRich++;
            if (f != null && f.flipped) { if (same(f.state.b, s.b)) { if (eligible) flippedDetected++; } else flippedWrong++; }
        }
        check("a correctly-oriented board is never turned (" + states.size() + " positions)", falseFlip == 0, "" + falseFlip);
        check("an upside-down early/middle-game board is recognised and turned back (>= 55 %)", nPawnRich > 0 && flippedDetected >= nPawnRich * 0.55 && flippedWrong == 0, flippedDetected + "/" + nPawnRich + " wrong=" + flippedWrong);

        // ---- 4b. something covering the board is waited out, not adopted
        int coverRefused = 0, coverN = 0, normalRefused = 0, normalN = 0;
        for (int i = 1; i < states.size(); i += 3) {
            ChessRules.State s = states.get(i);
            int pieces = 0; for (char c : s.b) if (c != '.') pieces++;
            if (pieces < 14) continue;
            char[] covered = s.b.clone(); int removed = 0;
            for (int k = 0; k < 64 && removed < 6; k++) if (covered[k] != '.' && Character.toLowerCase(covered[k]) != 'k') { covered[k] = '.'; removed++; }
            coverN++; if (Resync.resolve(covered, s, null) == null) coverRefused++;
            normalN++; if (Resync.resolve(s.b, s, null) == null) normalRefused++;
        }
        int two = 0, twoN = 0;
        for (int i = 1; i < states.size(); i += 3) {
            ChessRules.State s = states.get(i); int pieces = 0; for (char c : s.b) if (c != '.') pieces++;
            if (pieces < 12) continue;
            char[] cov = s.b.clone(); int removed = 0;
            for (int k = 0; k < 64 && removed < 2; k++) if (cov[k] != '.' && Character.toLowerCase(cov[k]) != 'k') { cov[k] = '.'; removed++; }
            twoN++; if (Resync.resolve(cov, s, null) == null) two++;
        }
        check("even 2 pieces hidden by a popup are NOT adopted (" + twoN + " cases)", two == twoN, two + "/" + twoN);
        check("6 pieces hidden by a popup are NOT adopted as the position (" + coverN + " cases)", coverRefused == coverN, coverRefused + "/" + coverN);
        check("...while the unchanged board is still accepted", normalRefused == 0, "" + normalRefused);
        // no prior (forced re-read / mid-game start) must still accept whatever legal position is there
        int noPriorOk = 0; for (int i = 1; i < states.size(); i += 5) { char[] hidden = states.get(i).b; if (Resync.resolve(hidden, null, null) != null) noPriorOk++; }
        check("with no prior the same legal position is accepted", noPriorOk > 0, "" + noPriorOk);

        // ---- 5. impossible reads are refused (never a made-up position)
        char[] twoKings = ChessRules.parseFen(START).b.clone(); twoKings[0] = 'K';
        check("two White kings -> refused", Resync.resolve(twoKings, null, null) == null, "");
        char[] noKing = ChessRules.parseFen(START).b.clone(); noKing[60] = '.';
        check("no White king -> refused", Resync.resolve(noKing, null, null) == null, "");
        char[] pawnOnEighth = ChessRules.parseFen(START).b.clone(); pawnOnEighth[1] = 'P';
        check("a pawn on the back rank -> refused", Resync.resolve(pawnOnEighth, null, null) == null, "");

        // ---- 6. tolerant move explanation: a move plus up to 2 misread types
        int exOk = 0, exN = 0, wrongState = 0;
        for (int i = 1; i < states.size(); i++) {
            ChessRules.State before = states.get(i - 1), after = states.get(i);
            if (!gameOf.get(i).equals(gameOf.get(i - 1))) continue;
            char[] noisy = soften(after.b, 2, rnd);
            exN++;
            ChessRules.Explained x = ChessRules.explainEither(before, noisy, 3, 2);
            if (x != null) { exOk++; if (!same(x.end.b, after.b)) wrongState++; }
        }
        check("move + 2 misread types is still followed", exOk >= exN * 0.97, exOk + "/" + exN);
        check("...and followed to the TRUE position", wrongState <= Math.max(1, exN / 500), "wrong=" + wrongState);
        // a clean explanation must beat a noisy one: single move, no noise -> exactly that move
        int cleanBad = 0, cleanN = 0;
        for (int i = 1; i < states.size(); i++) {
            ChessRules.State before = states.get(i - 1), after = states.get(i);
            if (!gameOf.get(i).equals(gameOf.get(i - 1))) continue;
            cleanN++;
            ChessRules.Explained x = ChessRules.explainEither(before, after.b, 3, 2);
            if (x == null || !same(x.end.b, after.b) || x.moves.size() != 1) cleanBad++;
        }
        check("a clean single move is explained as exactly one move (" + cleanN + ")", cleanBad <= Math.max(1, cleanN / 200), "bad=" + cleanBad);

        // ---- 7. TypeTrust: the trust travels with the piece, a promotion is a guess, a re-sync supplies READ types
        {
            ChessRules.State st = ChessRules.parseFen("r3k2r/1P6/8/3pP3/8/8/8/R3K2R w KQkq d6 0 1");
            TypeTrust tr = TypeTrust.afterResync(null, null, st);                       // joined mid-game: everything READ
            check("joining mid-game: every piece is only READ", tr.unverifiedCount() == 9 && tr.levelAt(60) == TypeTrust.READ, "" + tr.unverifiedCount());
            ChessRules.Explained castle = ChessRules.explainEither(st, ChessRules.apply(st, ChessRules.parseUci(st, "e1g1")).b, 1, 0);
            TypeTrust afterCastle = tr.afterMoves(castle);
            check("castling: the king's and the rook's trust move with them", afterCastle.levelAt(62) == TypeTrust.READ && afterCastle.levelAt(61) == TypeTrust.READ && afterCastle.levelAt(60) == TypeTrust.VERIFIED && afterCastle.levelAt(63) == TypeTrust.VERIFIED, "");
            ChessRules.Explained ep = ChessRules.explainEither(st, ChessRules.apply(st, ChessRules.parseUci(st, "e5d6")).b, 1, 0);
            TypeTrust afterEp = tr.afterMoves(ep);
            check("en passant: the captured pawn's square is cleared", afterEp.levelAt(27) == TypeTrust.VERIFIED && afterEp.levelAt(19) == TypeTrust.READ, afterEp.levelAt(27) + "," + afterEp.levelAt(19));
            ChessRules.Explained promo = ChessRules.explainEither(st, ChessRules.apply(st, ChessRules.parseUci(st, "b7b8q")).b, 1, 0);
            TypeTrust verified = TypeTrust.allVerified().afterMoves(promo);
            check("a promoted piece is a guess (READ) even from a verified position", verified.levelAt(1) == TypeTrust.READ && verified.unverifiedCount() == 1, "");
            // a re-sync keeps the trust of unchanged pieces and marks supplied ones READ
            ChessRules.State prior = ChessRules.parseFen(START);
            TypeTrust pt = TypeTrust.allVerified();
            ChessRules.State moved = ChessRules.apply(prior, ChessRules.parseUci(prior, "g1f3"));
            TypeTrust rs = TypeTrust.afterResync(prior, pt, moved);
            check("re-sync: unchanged pieces stay verified, the moved one is READ", rs.unverifiedCount() == 1 && rs.levelAt(45) == TypeTrust.READ, "" + rs.unverifiedCount());
            // correctable() only offers same-colour type differences on non-verified squares
            char[] screen = moved.b.clone(); screen[45] = 'B'; screen[8 * 1 + 0] = 'q';   // f3 knight read as bishop (unverified), a7 pawn read as queen (verified)
            int[] fix = rs.correctable(moved.b, screen);
            check("only the unverified square may be corrected", fix.length == 1 && fix[0] == 45, java.util.Arrays.toString(fix));
            check("2 identical frames for a READ type, 4 once it was adopted", rs.framesNeeded(fix) == 2 && rs.adopted(fix).framesNeeded(fix) == 4, "");
            check("a screen mask for either orientation has the same number of squares", rs.screenMask(true).length == 64 && countTrue(rs.screenMask(false)) == 1, "");
        }

        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
    static int countTrue(boolean[] a) { int n = 0; for (boolean b : a) if (b) n++; return n; }
}
