import android.graphics.Bitmap;
import com.opencheps.vision.BoardDetector;
import com.opencheps.vision.ChessRules;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.*;

/**
 * Board detector on synthetic phone screens (sizes, positions, themes, UI clutter, crowded boards):
 *   javac -d /tmp/ocd -sourcepath tools/stubs:app/src/main/java tools/VisionCheck.java tools/DetectorCheck.java
 *   java -Djava.awt.headless=true -cp /tmp/ocd DetectorCheck
 */
public class DetectorCheck {
    static final Color[][] THEMES = {
        {new Color(238,238,210), new Color(118,150,86)},      // chess.com green
        {new Color(240,217,181), new Color(181,136,99)},      // lichess brown
        {new Color(222,227,230), new Color(140,162,173)},     // blue-grey
        {new Color(235,236,208), new Color(119,149,86)},
        {new Color(255,206,158), new Color(209,139,71)},      // wood-ish
    };

    static Bitmap render(int W, int H, int left, int top, int side, Color[] th, char[] b, boolean whiteBottom, Random rnd, boolean clutter) {
        BufferedImage im = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = im.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setPaint(new GradientPaint(0, 0, new Color(30, 30, 36), 0, H, new Color(60, 58, 70))); g.fillRect(0, 0, W, H);
        if (clutter) {            // header bar, player strips, buttons, text-like noise
            g.setColor(new Color(50, 50, 56)); g.fillRect(0, 0, W, Math.max(20, top / 4));
            for (int i = 0; i < 40; i++) { g.setColor(new Color(rnd.nextInt(255), rnd.nextInt(255), rnd.nextInt(255))); g.fillRect(rnd.nextInt(W - 30), rnd.nextInt(H - 8), 6 + rnd.nextInt(30), 4); }
        }
        int sq = side / 8;
        for (int r = 0; r < 8; r++) for (int f = 0; f < 8; f++) {
            boolean light = ((r + f) & 1) == 0;
            g.setColor(light ? th[0] : th[1]);
            g.fillRect(left + f * sq, top + r * sq, sq, sq);
        }
        for (int r = 0; r < 8; r++) for (int f = 0; f < 8; f++) {
            char c = b[r * 8 + f];
            if (c == '.') continue;
            int sr = whiteBottom ? r : 7 - r, sf = whiteBottom ? f : 7 - f;
            VisionCheck.piece(g, c, left + sf * sq, top + sr * sq, sq);
        }
        g.dispose();
        return new Bitmap(im);
    }

    public static void main(String[] a) {
        Random rnd = new Random(5);
        String[] fens = {
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w", "r1bqk1nr/pppp1ppp/2n5/2b1p3/2B1P3/5N2/PPPP1PPP/RNBQK2R w",
            "r3k2r/8/8/8/8/8/8/R3K2R w", "8/8/4k3/8/3P4/8/5K2/8 w", "rnbqkb1r/pp2pppp/3p1n2/8/3NP3/2N5/PPP2PPP/R1BQKB1R b",
            "2r2rk1/pp1bqppp/2n1pn2/3p4/3P4/2NBPN2/PP3PPP/R2Q1RK1 w"};
        int total = 0, ok = 0, worst = 0;
        java.util.List<String> bad = new ArrayList<>();
        for (int t = 0; t < 120; t++) {
            int W = 600 + rnd.nextInt(200) * 1, H = 1100 + rnd.nextInt(400);
            int margin = rnd.nextInt(4) == 0 ? 0 : rnd.nextInt(40);
            int side = Math.min(W - 2 * margin, 440 + rnd.nextInt(200)); side -= side % 8;
            int left = margin + (W - 2 * margin - side) / 2, top = 150 + rnd.nextInt(Math.max(1, H - side - 300));
            Color[] th = THEMES[rnd.nextInt(THEMES.length)];
            ChessRules.State s = ChessRules.parseFen(fens[rnd.nextInt(fens.length)]);
            Bitmap shot = render(W, H, left, top, side, th, s.b, rnd.nextBoolean(), rnd, rnd.nextInt(3) > 0);
            BoardDetector.Board d = BoardDetector.locate(shot);
            total++;
            int err = d == null ? 999 : Math.max(Math.max(Math.abs(d.left - left), Math.abs(d.top - top)), Math.abs(d.side - side));
            int tol = Math.max(3, side / 8 / 12);           // a twelfth of a square
            if (err <= tol) ok++; else bad.add("W" + W + "xH" + H + " board(" + left + "," + top + "," + side + ") -> " + (d == null ? "null" : "(" + d.left + "," + d.top + "," + d.side + ")"));
            if (err < 999) worst = Math.max(worst, err);
        }
        System.out.println("boards located within 1/12 square: " + ok + "/" + total + "  (worst error " + worst + " px)");
        for (int i = 0; i < Math.min(8, bad.size()); i++) System.out.println("  MISS " + bad.get(i));

        // noise / no board must be rejected
        int rejected = 0;
        for (int t = 0; t < 10; t++) {
            BufferedImage im = new BufferedImage(720, 1280, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < 1280; y++) for (int x = 0; x < 720; x++) im.setRGB(x, y, 0xFF000000 | rnd.nextInt(0xFFFFFF));
            if (BoardDetector.locate(new Bitmap(im)) == null) rejected++;
        }
        BufferedImage flat = new BufferedImage(720, 1280, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = flat.createGraphics(); g.setColor(new Color(40, 40, 50)); g.fillRect(0, 0, 720, 1280);
        for (int i = 0; i < 60; i++) { g.setColor(new Color(rnd.nextInt(255), rnd.nextInt(255), rnd.nextInt(255))); g.fillRect(rnd.nextInt(700), rnd.nextInt(1260), 40 + rnd.nextInt(200), 6); }
        g.dispose();
        boolean flatRejected = BoardDetector.locate(new Bitmap(flat)) == null;
        System.out.println("random noise rejected: " + rejected + "/10, UI clutter without a board rejected: " + flatRejected);
        boolean pass = ok >= total * 0.97 && rejected == 10 && flatRejected;
        System.out.println(pass ? "ALL OK" : "FAILED");
        System.exit(pass ? 0 : 1);
    }
}
