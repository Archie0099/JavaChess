import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.Map;

/**
 * Draws the pieces as vector shapes, so they are sharp at any board size and on
 * high-resolution screens. Same design as the original 60-pixel images: the
 * well-known set by Colin M. L. Burnett (CC BY-SA 3.0), on a 45 x 45 grid.
 */
final class PieceArt {
    private PieceArt() { }

    // body = filled with the piece colour and outlined; lines = drawn on top.
    // Order: pawn, knight, bishop, rook, queen, king
    private static final String[][] BODY = {
        {"M22.5,9 C20.29,9 18.5,10.79 18.5,13 C18.5,13.89 18.79,14.71 19.28,15.38 C17.33,16.5 16,18.59 16,21 C16,23.03 16.94,24.84 18.41,26.03 C15.41,27.09 11,31.58 11,39.5 L34,39.5 C34,31.58 29.59,27.09 26.59,26.03 C28.06,24.84 29,23.03 29,21 C29,18.59 27.67,16.5 25.72,15.38 C26.21,14.71 26.5,13.89 26.5,13 C26.5,10.79 24.71,9 22.5,9 Z"},
        {"M22,10 C32.5,11 38.5,18 38,39 L15,39 C15,30 25,32.5 23,18",
         "M24,18 C24.38,20.91 18.45,25.37 16,27 C13,29 13.18,31.34 11,31 C9.958,30.06 12.41,27.96 11,28 C10,28 11.19,29.23 10,30 C9,30 5.997,31 6,26 C6,24 12,14 12,14 C12,14 13.89,12.1 14,10.5 C13.27,9.506 13.5,8.5 13.5,7.5 C14.5,6.5 16.5,10 16.5,10 L18.5,10 C18.5,10 19.28,8.008 21,7 C22,7 22,10 22,10"},
        {"M9,36 C12.39,35.03 19.11,36.43 22.5,34 C25.89,36.43 32.61,35.03 36,36 C36,36 37.65,36.54 39,38 C38.32,38.97 37.35,38.99 36,38.5 C32.61,37.53 25.89,38.96 22.5,37.5 C19.11,38.96 12.39,37.53 9,38.5 C7.65,38.99 6.68,38.97 6,38 C7.35,36.54 9,36 9,36 Z",
         "M15,32 C17.5,34.5 27.5,34.5 30,32 C30.5,30.5 30,30 30,30 C30,27.5 27.5,26 27.5,26 C33,24.5 33.5,14.5 22.5,10.5 C11.5,14.5 12,24.5 17.5,26 C17.5,26 15,27.5 15,30 C15,30 14.5,30.5 15,32 Z",
         "O22.5,8,2.5"},
        {"M9,39 L36,39 L36,36 L9,36 Z", "M12.5,32 L14,29.5 L31,29.5 L32.5,32 Z", "M12,36 L12,32 L33,32 L33,36 Z",
         "M14,29.5 L14,16.5 L31,16.5 L31,29.5 Z", "M14,16.5 L11,14 L34,14 L31,16.5 Z",
         "M11,14 L11,9 L15,9 L15,11 L20,11 L20,9 L25,9 L25,11 L30,11 L30,9 L34,9 L34,14 Z"},
        {"M9,26 C17.5,24.5 30,24.5 36,26 L38.5,13.5 L31,25 L30.7,10.9 L25.5,24.5 L22.5,10 L19.5,24.5 L14.3,10.9 L14,25 L6.5,13.5 Z",
         "M9,26 C9,28 10.5,28 11.5,30 C12.5,31.5 12.5,31 12,33.5 C10.5,34.5 11,36 11,36 C9.5,37.5 11,38.5 11,38.5 C17.5,39.5 27.5,39.5 34,38.5 C34,38.5 35.5,37.5 34,36 C34,36 34.5,34.5 33,33.5 C32.5,31 32.5,31.5 33.5,30 C34.5,28 36,28 36,26 C27.5,24.5 17.5,24.5 9,26 Z",
         "O6,12,2", "O14,9,2", "O22.5,8,2", "O31,9,2", "O39,12,2"},
        {"M22.5,25 C22.5,25 27,17.5 25.5,14.5 C25.5,14.5 24.5,12 22.5,12 C20.5,12 19.5,14.5 19.5,14.5 C18,17.5 22.5,25 22.5,25 Z",
         "M12.5,37 C18,40.5 27,40.5 32.5,37 L32.5,30 C32.5,30 41.5,25.5 38.5,19.5 C34.5,13 25,16 22.5,23.5 L22.5,27 L22.5,23.5 C20,16 10.5,13 6.5,19.5 C3.5,25.5 12.5,30 12.5,30 Z"}
    };
    private static final String[] LINES = {
        "", "", "M17.5,26 L27.5,26 M15,30 L30,30 M22.5,15.5 L22.5,20.5 M20,18 L25,18",
        "M14,29.5 L31,29.5 M14,16.5 L31,16.5 M11,14 L34,14 M12,35.5 L33,35.5",
        "M11.5,30 C15,29 30,29 33.5,30 M12,33.5 C18,32.5 27,32.5 33,33.5",
        "M12.5,30 C18,27 27,27 32.5,30 M12.5,33.5 C18,30.5 27,30.5 32.5,33.5 M12.5,37 C18,34 27,34 32.5,37"
    };
    private static final String CROSS = "M22.5,11.6 L22.5,6 M20,8 L25,8";

    private static final Map<Integer, Image> cache = new HashMap<>();

    /** Paint piece `code` (SearchBoard codes) into a square of side `size` at x, y. */
    static void paint(Graphics2D g, int code, double x, double y, double size) {
        double scale = Math.max(1, g.getTransform().getScaleX());
        int px = (int) Math.ceil(size * scale);
        if (px < 4) return;
        if (cache.size() > 200) cache.clear();                       // the window was resized a lot
        Image img = cache.computeIfAbsent(code * 10_000 + px, k -> render(code, px));
        AffineTransform t = AffineTransform.getTranslateInstance(x, y);
        t.scale(size / px, size / px);
        g.drawImage(img, t, null);
    }

    private static Image render(int code, int px) {
        BufferedImage im = new BufferedImage(px, px, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = im.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.scale(px / 45.0, px / 45.0);
        boolean white = code <= 6;
        int k = (code - 1) % 6;
        Color fill = white ? new Color(0xFFFFFF) : new Color(0x2B2B2B), edge = new Color(0x111111);
        Color detail = white ? edge : new Color(0xEDEDED);
        g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        if (k == 5) { g.setColor(edge); g.draw(path(CROSS)); }
        for (String d : BODY[k]) {
            Shape s = path(d);
            g.setColor(fill); g.fill(s);
            g.setColor(edge); g.draw(s);
        }
        g.setColor(detail);
        if (!LINES[k].isEmpty()) g.draw(path(LINES[k]));
        if (k == 1) {                                                // eye and nostril
            g.fill(new Ellipse2D.Double(8.5, 25, 1, 1));
            g.draw(new Ellipse2D.Double(8.5, 25, 1, 1));
            AffineTransform t = new AffineTransform(0.866, 0.5, -0.5, 0.866, 9.693, -5.173);
            Shape eye = t.createTransformedShape(new Ellipse2D.Double(14, 14, 1, 3));
            g.fill(eye); g.draw(eye);
        }
        g.dispose();
        return im;
    }

    /** The tiny part of SVG path syntax used above: M, L, C, Z, and O = circle(cx, cy, r). */
    private static Shape path(String d) {
        if (d.startsWith("O")) {
            String[] n = d.substring(1).split(",");
            double r = Double.parseDouble(n[2]);
            return new Ellipse2D.Double(Double.parseDouble(n[0]) - r, Double.parseDouble(n[1]) - r, 2 * r, 2 * r);
        }
        Path2D p = new Path2D.Double();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("([MLCZ])([^MLCZ]*)").matcher(d);
        while (m.find()) {
            String[] s = m.group(2).trim().split("[ ,]+");
            double[] n = new double[6];
            for (int i = 0; i < s.length && i < 6; i++) if (!s[i].isEmpty()) n[i] = Double.parseDouble(s[i]);
            switch (m.group(1).charAt(0)) {
                case 'M': p.moveTo(n[0], n[1]); break;
                case 'L': p.lineTo(n[0], n[1]); break;
                case 'C': p.curveTo(n[0], n[1], n[2], n[3], n[4], n[5]); break;
                default:  p.closePath();
            }
        }
        return p;
    }
}
