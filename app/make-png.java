// Makes the icon of the Linux application (a PNG of one size) from the logo, as it is: the icons of Linux desktops have no shape of their own to
// fit in, and the logo is drawn on a transparent background, as on Windows.
// Run by the build with the java of its toolchain, in a process of its own: `java -Djava.awt.headless=true make-png.java <logo.png> <size> <out.png>`.
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import javax.imageio.ImageIO;

class MakePng {
    public static void main(String[] args) throws IOException {
        BufferedImage logo = ImageIO.read(new File(args[0]));
        int size = Integer.parseInt(args[1]);
        File out = new File(args[2]);
        out.getParentFile().mkdirs();
        ImageIO.write(scaled(logo, size), "png", out);
    }

    // Halved again and again before the last step, as make-ico.java does: one bicubic step skips most of the pixels of a large image.
    static BufferedImage scaled(BufferedImage image, int size) {
        BufferedImage current = image;
        while (current.getWidth() / 2 >= size) current = draw(current, current.getWidth() / 2);
        return draw(current, size);
    }

    static BufferedImage draw(BufferedImage image, int size) {
        BufferedImage scaled = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = scaled.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        graphics.drawImage(image, 0, 0, size, size, null);
        graphics.dispose();
        return scaled;
    }
}
