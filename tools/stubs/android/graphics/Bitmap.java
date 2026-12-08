package android.graphics;

import java.awt.image.BufferedImage;

/** Desktop stand-in for android.graphics.Bitmap (only what the vision code calls). */
public class Bitmap {
    public final BufferedImage img;
    public Bitmap(BufferedImage img) { this.img = img; }
    public int getWidth() { return img.getWidth(); }
    public int getHeight() { return img.getHeight(); }
    public void getPixels(int[] px, int offset, int stride, int x, int y, int w, int h) {
        for (int j = 0; j < h; j++)
            for (int i = 0; i < w; i++)
                px[offset + j * stride + i] = img.getRGB(x + i, y + j);
    }
}
