import android.graphics.Bitmap;
import com.opencheps.engine.CarballoEngine;
import com.opencheps.engine.Pv;
import com.opencheps.vision.*;

import java.awt.image.BufferedImage;
import java.util.*;

/**
 * Resuming in the MIDDLE of a game on the real theme, from a saved calibration only (no start position):
 *   javac -d /tmp/orm -sourcepath tools/stubs:app/src/main/java tools/RealTheme.java tools/ResumeCheck.java
 *   java -Djava.awt.headless=true -cp /tmp/orm ResumeCheck tools/sample/checkmate_start.png
 */
public class ResumeCheck {
    static int fails = 0;
    static void check(String n, boolean ok, String x) { if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + n + (x.isEmpty() ? "" : "  [" + x + "]")); }
    static final String START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";

    static Bitmap shot(RealTheme th, char[] b, boolean whiteBottom, Set<Integer> hl) {
        return new Bitmap(RealTheme.capture(th.render(b, whiteBottom, hl, 0xF5F56A, null)));
    }

    public static void main(String[] a) throws Exception {
        RealTheme th = new RealTheme(a.length > 0 ? a[0] : "tools/sample/checkmate_start.png");
        CarballoEngine eng = new CarballoEngine(8);
        Random rnd = new Random(8);
        char[] start = ChessRules.parseFen(START).b;

        // ---- calibrate once at the start position, then save
        Bitmap first = shot(th, start, true, null);
        BoardDetector.Board board = BoardDetector.locate(first);
        PieceClassifier cal = new PieceClassifier();
        check("calibration on the real start position", board != null && cal.tryBootstrap(first, board), "");
        byte[] saved = cal.exportCalibration();
        check("calibration exports (" + (saved == null ? 0 : saved.length / 1024) + " KB)", saved != null && saved.length > 1000 && saved.length < 400_000, "");

        // ---- import checks
        PieceClassifier probe = new PieceClassifier();
        check("a saved calibration imports", probe.importCalibration(saved) && probe.isTrained(), "");
        check("garbage is refused", !new PieceClassifier().importCalibration(new byte[500]) && !new PieceClassifier().importCalibration(null), "");
        byte[] truncated = Arrays.copyOf(saved, saved.length / 2);
        check("a truncated save is refused", !new PieceClassifier().importCalibration(truncated), "");
        byte[] wrongVersion = saved.clone(); wrongVersion[7] ^= 0x55;
        check("another format version is refused", !new PieceClassifier().importCalibration(wrongVersion), "");
        // flip random bytes in the middle: either refused or (if it still parses) never crashes
        boolean noCrash = true;
        for (int i = 0; i < 50; i++) { byte[] z = saved.clone(); for (int k = 0; k < 20; k++) z[100 + rnd.nextInt(z.length - 100)] ^= (byte) rnd.nextInt(256); try { new PieceClassifier().importCalibration(z); } catch (Throwable t) { noCrash = false; } }
        check("50 corrupted saves: refused or accepted, never a crash", noCrash, "");

        // ---- theme check: same board -> small distance; another theme -> large
        double dSame = probe.themeDistance(shot(th, start, true, null), board);
        Bitmap other = VisionCheck.render(start, true, null);
        BoardDetector.Board ob = BoardDetector.locate(other);
        double dOther = ob == null ? 9 : probe.themeDistance(other, ob);
        check("same theme: theme distance small", dSame < 0.05, String.format("%.3f", dSame));
        check("a different theme: theme distance large (saved calibration not trusted)", dOther > 0.12, String.format("%.3f", dOther));

        // ---- resume in the middle of games
        int positions = 0, exact = 0, wrongSilent = 0, refused = 0, followedEnd = 0, followedN = 0;
        for (int g = 0; g < Integer.getInteger("games", 6); g++) {
            boolean wb = g % 2 == 0;
            ChessRules.State truth = ChessRules.parseFen(START); List<String> hist = new ArrayList<>();
            List<ChessRules.State> trail = new ArrayList<>(); List<ChessRules.Move> moves = new ArrayList<>();
            for (int ply = 0; ply < 90; ply++) {
                List<ChessRules.Move> legal = ChessRules.legalMoves(truth); if (legal.isEmpty()) break;
                ChessRules.Move m;
                if (rnd.nextInt(4) == 0 || ply < 4) m = legal.get(rnd.nextInt(legal.size()));
                else { List<Pv> p = eng.topMoves(START, hist, 25, 1); m = p.isEmpty() ? legal.get(0) : ChessRules.parseUci(truth, p.get(0).uci); }
                hist.add(ChessRules.uci(m)); truth = ChessRules.apply(truth, m); trail.add(truth); moves.add(m);
            }
            // resume at several points of this game, each time with a BRAND-NEW classifier from the saved bytes
            for (int cut = 12; cut < trail.size() - 14; cut += Integer.getInteger("step", 11)) {
                ChessRules.State t = trail.get(cut); ChessRules.Move last = moves.get(cut);
                Set<Integer> hl = new HashSet<>();
                for (int sq : new int[]{last.from, last.to}) { int r = sq / 8, f = sq % 8; hl.add((wb ? r : 7 - r) * 8 + (wb ? f : 7 - f)); }
                Bitmap bmp = shot(th, t.b, wb, hl);
                BoardDetector.Board bd = BoardDetector.locate(bmp);
                PieceClassifier pc = new PieceClassifier();
                positions++;
                if (bd == null || !pc.importCalibration(saved) || pc.themeDistance(bmp, bd) > 0.08) { refused++; continue; }
                char[] read = ChessRules.fromGrid((Boolean.getBoolean("constrained") ? pc.classifyBoardConstrained(bmp, bd) : pc.classifyBoardFresh(bmp, bd)), wb);
                Boolean mover = Character.isUpperCase(t.b[last.to]);        // the highlight tells who just moved (piece on the target square)
                Resync.Result r = Resync.resolve(read, null, mover);
                if (r == null) { refused++; continue; }
                if (Arrays.equals(r.state.b, t.b)) exact++; else wrongSilent++;
                // follow the next 12 plies from the resumed state with the normal tracker
                if (r != null && Arrays.equals(r.state.b, t.b)) {
                    ChessRules.State tr = new ChessRules.State(t.b, t.whiteToMove, t.wK, t.wQ, t.bK, t.bQ, -1);
                    BoardDetector.Board cur = bd; boolean ok = true; int stepsOk = 0;
                    pc.commitConfirmed(ChessRules.toGrid(t.b, wb), bmp, cur);
                    for (int k = 1; k <= 12 && cut + k < trail.size(); k++) {
                        ChessRules.State nt = trail.get(cut + k); ChessRules.Move mv = moves.get(cut + k);
                        Set<Integer> h2 = new HashSet<>();
                        for (int sq : new int[]{mv.from, mv.to}) { int rr = sq / 8, ff = sq % 8; h2.add((wb ? rr : 7 - rr) * 8 + (wb ? ff : 7 - ff)); }
                        Bitmap b2 = shot(th, nt.b, wb, h2);
                        BoardDetector.Board nb = BoardDetector.locate(b2, cur); if (nb != null) cur = nb;
                        char[] rd = ChessRules.fromGrid(pc.classifyBoard(b2, cur), wb);
                        ChessRules.Explained x = ChessRules.explainEither(tr, rd, 3, 2);
                        if (x == null) {
                            Resync.Result rr2 = Resync.resolve(ChessRules.fromGrid(pc.classifyBoardFresh(b2, cur), wb), tr, !nt.whiteToMove);
                            if (rr2 == null) { ok = false; break; }
                            tr = rr2.state;
                        } else tr = x.end;
                        if (!Arrays.equals(tr.b, nt.b)) { ok = false; break; }
                        pc.commitConfirmed(ChessRules.toGrid(tr.b, wb), b2, cur);
                        stepsOk++;
                    }
                    followedN++; if (ok) followedEnd++;
                }
            }
        }
        System.out.printf("INFO  resumed from the saved calibration at %d mid-game positions: exact=%d, refused(unreadable)=%d, wrong=%d%n", positions, exact, refused, wrongSilent);
        check("resuming mid-game: never a silently WRONG position", wrongSilent == 0, "" + wrongSilent);
        check("resuming mid-game: the exact position is read in >= 90 % of cases", exact >= positions * 0.90, exact + "/" + positions);
        check("after resuming, the next 12 moves are followed in >= 90 % of cases", followedN > 0 && followedEnd >= followedN * 0.90, followedEnd + "/" + followedN);
        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
