import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.*;

/**
 * Draws ANY position in the look of a real screenshot (the "Checkmate!" app: cream/brown board,
 * flat shaded pieces, corner coordinates) by re-using the real piece and square images found in it.
 * Board in the screenshot: left 0, top 583, 720 px wide (90 px squares).
 */
public class RealTheme {
    public static final int L = 0, T = 583, S = 720, C = 90;
    final BufferedImage base;
    final BufferedImage[] empty = new BufferedImage[2];          // [0] light, [1] dark
    final Map<Character, BufferedImage> sprite = new HashMap<>();
    final Map<Character, Integer> spriteParity = new HashMap<>();
    static final int LIGHT = 0xEFD9B7, DARK = 0xB48866;

    public RealTheme(String path) throws Exception {
        base = ImageIO.read(new File(path));
        empty[0] = tile(1, 5);          // b3 (light), empty and label-free
        empty[1] = tile(2, 5);          // c3 (dark)
        // white pieces: rank 2 / rank 1 ; black: rank 8 and a7 (the only black pawn not under the panel)
        grab('P', 1, 6); grab('N', 1, 7); grab('B', 2, 7); grab('R', 7, 7); grab('Q', 3, 7); grab('K', 4, 7);
        grab('r', 0, 0); grab('n', 1, 0); grab('b', 2, 0); grab('q', 3, 0); grab('k', 4, 0); grab('p', 0, 1);
    }

    BufferedImage tile(int f, int r) { return base.getSubimage(L + f * C, T + r * C, C, C); }
    static int parity(int f, int r) { return (r + f) & 1; }          // 0 light, 1 dark

    void grab(char c, int f, int r) { sprite.put(c, tile(f, r)); spriteParity.put(c, parity(f, r)); }

    static int dist(int a, int b) {
        return Math.abs((a >> 16 & 255) - (b >> 16 & 255)) + Math.abs((a >> 8 & 255) - (b >> 8 & 255)) + Math.abs((a & 255) - (b & 255));
    }

    /** Sprites with the background halo removed: hard mask, edge pixels take the colour of their interior neighbours. */
    final Map<Character, int[]> cleaned = new HashMap<>();

    int[] cleanSprite(char c) {
        int[] cached = cleaned.get(c);
        if (cached != null) return cached;
        BufferedImage sp = sprite.get(c), srcBg = empty[spriteParity.get(c)];
        boolean[] mask = new boolean[C * C];
        for (int y = 0; y < C; y++) for (int x = 0; x < C; x++) {
            if (x <= 26 && y <= 28) continue;
            if (x >= 62 && y >= 62) continue;
            mask[y * C + x] = dist(sp.getRGB(x, y), srcBg.getRGB(x, y)) >= 24;
        }
        // interior = mask pixels whose 4 neighbours are all mask
        boolean[] interior = new boolean[C * C];
        for (int y = 1; y < C - 1; y++) for (int x = 1; x < C - 1; x++)
            interior[y * C + x] = mask[y * C + x] && mask[y * C + x - 1] && mask[y * C + x + 1] && mask[(y - 1) * C + x] && mask[(y + 1) * C + x];
        int[] out = new int[C * C];
        for (int y = 0; y < C; y++) for (int x = 0; x < C; x++) {
            int i = y * C + x;
            if (!mask[i]) { out[i] = 0; continue; }
            if (interior[i]) { out[i] = sp.getRGB(x, y); continue; }
            // edge pixel: average of interior pixels within 2 px, else drop it
            int r = 0, g = 0, b = 0, n = 0;
            for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) {
                int xx = x + dx, yy = y + dy;
                if (xx < 0 || yy < 0 || xx >= C || yy >= C || !interior[yy * C + xx]) continue;
                int p = sp.getRGB(xx, yy); r += p >> 16 & 255; g += p >> 8 & 255; b += p & 255; n++;
            }
            out[i] = n == 0 ? 0 : 0xFF000000 | (r / n) << 16 | (g / n) << 8 | (b / n);
        }
        for (int i = 0; i < C * C; i++) if (out[i] != 0) out[i] |= 0xFF000000;
        cleaned.put(c, out);
        return out;
    }

    void drawPiece(BufferedImage out, char c, int f, int r) {
        int[] px = cleanSprite(c);
        for (int y = 0; y < C; y++) for (int x = 0; x < C; x++) {
            int p = px[y * C + x];
            if (p != 0) out.setRGB(L + f * C + x, T + r * C + y, p);
        }
    }

    /** @param b White-POV position (row 0 = rank 8); whiteBottom: board orientation on screen;
     *  hl: screen squares (row*8+file) to tint like a last-move highlight; panel: draw an opaque rectangle (the overlay) */
    public BufferedImage render(char[] b, boolean whiteBottom, Set<Integer> hl, int hlColor, Rectangle panel) {
        BufferedImage out = new BufferedImage(base.getWidth(), base.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(base, 0, 0, null);                                        // keeps the app UI around the board
        for (int sr = 0; sr < 8; sr++) for (int sf = 0; sf < 8; sf++) {
            g.drawImage(empty[parity(sf, sr)], L + sf * C, T + sr * C, null);
        }
        g.dispose();
        for (int r = 0; r < 8; r++) for (int f = 0; f < 8; f++) {
            char c = b[r * 8 + f];
            int sr = whiteBottom ? r : 7 - r, sf = whiteBottom ? f : 7 - f;
            if (hl != null && hl.contains(sr * 8 + sf)) tint(out, sf, sr, hlColor);
            if (c != '.') drawPiece(out, c, sf, sr);
        }
        // coordinate labels (a-file numbers, rank-1 letters) as in the app
        Graphics2D g2 = out.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setFont(new Font("SansSerif", Font.BOLD, 22));
        for (int i = 0; i < 8; i++) {
            g2.setColor(new Color(parity(0, i) == 0 ? DARK : LIGHT));
            g2.drawString("" + (whiteBottom ? 8 - i : i + 1), L + 4, T + i * C + 22);
            g2.setColor(new Color(parity(i, 7) == 0 ? DARK : LIGHT));
            g2.drawString("" + (char) ('a' + (whiteBottom ? i : 7 - i)), L + i * C + C - 20, T + 7 * C + C - 6);
        }
        if (panel != null) {
            g2.setColor(new Color(42, 41, 39));
            g2.fillRoundRect(panel.x, panel.y, panel.width, panel.height, 40, 40);
        }
        g2.dispose();
        return out;
    }

    void tint(BufferedImage im, int sf, int sr, int rgb) {
        int a = 110;                                       // ~43 % like a typical yellow last-move overlay
        for (int y = 0; y < C; y++) for (int x = 0; x < C; x++) {
            int p = im.getRGB(L + sf * C + x, T + sr * C + y);
            int r = ((p >> 16 & 255) * (255 - a) + (rgb >> 16 & 255) * a) / 255;
            int gg = ((p >> 8 & 255) * (255 - a) + (rgb >> 8 & 255) * a) / 255;
            int bb = ((p & 255) * (255 - a) + (rgb & 255) * a) / 255;
            im.setRGB(L + sf * C + x, T + sr * C + y, 0xFF000000 | r << 16 | gg << 8 | bb);
        }
    }

    /** what the app's screen-capture delivers: the screen scaled so its long edge is 640 px */
    public static BufferedImage capture(BufferedImage full) {
        float sc = Math.min(1f, 640f / Math.max(full.getWidth(), full.getHeight()));
        int w = Math.round(full.getWidth() * sc), h = Math.round(full.getHeight() * sc);
        BufferedImage o = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = o.createGraphics();
        g.drawImage(full.getScaledInstance(w, h, Image.SCALE_AREA_AVERAGING), 0, 0, null);
        g.dispose();
        return o;
    }
}
