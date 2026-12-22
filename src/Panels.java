import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.util.*;
import java.util.List;
import java.util.function.IntConsumer;
import javax.swing.*;

/** The custom-drawn parts of the side panel. */
final class Panels {
    private Panels() { }

    /** Name, captured pieces and clock of one player. */
    static final class PlayerBar extends JComponent {
        String name = "", note = "";
        boolean white, active;
        long clockMs = -1;
        int[] captured = new int[6];
        int lead;
        PlayerBar() { setPreferredSize(new Dimension(320, 56)); setMaximumSize(new Dimension(Integer.MAX_VALUE, 56)); }

        static String time(long ms) {
            if (ms < 0) ms = 0;
            long s = ms / 1000;
            if (ms < 20_000) return String.format("0:%02d.%d", s, ms % 1000 / 100);
            return s >= 3600 ? String.format("%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format("%d:%02d", s / 60, s % 60);
        }
        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.smooth(g0);
            int w = getWidth(), h = getHeight();
            g.setColor(Ui.PANEL);
            g.fillRoundRect(0, 0, w, h, 12, 12);
            if (active) { g.setColor(Ui.ACCENT); g.fillRoundRect(0, 8, 4, h - 16, 4, 4); }
            g.setColor(white ? new Color(0xF2F0EC) : new Color(0x151412));
            g.fillOval(14, 13, 13, 13);
            g.setColor(Ui.MUTED);
            g.drawOval(14, 13, 13, 13);
            g.setColor(Ui.INK);
            g.setFont(Ui.font(Font.BOLD, 14.5f));
            g.drawString(name, 35, 25);
            int nw = g.getFontMetrics().stringWidth(name);
            g.setFont(Ui.font(Font.PLAIN, 12.5f));
            g.setColor(Ui.MUTED);
            g.drawString(note, 43 + nw, 25);
            double x = 32;
            int taken = 0, kinds = 0;
            for (int k = 0; k < 5; k++) { taken += captured[k]; if (captured[k] > 0) kinds++; }
            if (taken > 0) {                                        // light strip, so black pieces stay visible
                g.setColor(new Color(0x8D877E));
                g.fillRoundRect(31, 30, 7 + 8 * taken + 7 * kinds, 21, 8, 8);
            }
            for (int k = 0; k < 5; k++) for (int i = 0; i < captured[k]; i++) {
                PieceArt.paint(g, k + (white ? 7 : 1), x, 30, 20);
                x += i + 1 < captured[k] ? 8 : 15;
            }
            g.setColor(Ui.MUTED);
            if (lead > 0) g.drawString("+" + lead, (float) x + (taken > 0 ? 14 : 5), 45);
            if (clockMs >= 0) {
                String s = time(clockMs);
                g.setFont(Ui.font(Font.BOLD, 20f));
                int tw = g.getFontMetrics().stringWidth(s);
                g.setColor(active ? (clockMs < 20_000 ? Ui.WARN : Ui.ACCENT) : Ui.RAISED);
                g.fillRoundRect(w - tw - 30, 10, tw + 20, h - 20, 9, 9);
                g.setColor(Ui.INK);
                g.drawString(s, w - tw - 20, h / 2 + 7);
            }
            g.dispose();
        }
    }

    /** The list of moves; click one to look at that position. */
    static final class MoveList extends JComponent {
        private static final int ROW = 27;
        private List<String> san = new ArrayList<>();
        private int current, firstPly, firstNumber = 1;    // firstPly = 1 when Black moved first
        Review review;
        MoveList(IntConsumer onPick) {
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    int half = e.getX() < 46 + (getWidth() - 46) / 2 ? 0 : 1;
                    int i = e.getY() / ROW * 2 + half - firstPly;
                    if (i >= 0 && i < san.size()) onPick.accept(i + 1);
                }
            });
        }
        void update(List<String> moves, int ply, int first, int number, Review r) {
            san = moves; current = ply; firstPly = first; firstNumber = number; review = r;
            setPreferredSize(new Dimension(100, ((moves.size() + first + 1) / 2) * ROW + 6));
            revalidate();
            int y = Math.max(0, (ply - 1 + first) / 2) * ROW;
            scrollRectToVisible(new Rectangle(0, y - ROW, 10, ROW * 3));
            repaint();
        }
        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.smooth(g0);
            Rectangle clip = g.getClipBounds() == null ? new Rectangle(0, 0, getWidth(), getHeight()) : g.getClipBounds();
            g.setColor(Ui.PANEL);
            g.fillRect(clip.x, clip.y, clip.width, clip.height);
            int half = (getWidth() - 46) / 2;
            for (int i = 0; i < san.size(); i++) {
                int cell = i + firstPly, y = cell / 2 * ROW, x = 46 + cell % 2 * half;
                if (y > clip.y + clip.height || y + ROW < clip.y) continue;
                if (cell % 2 == 0 || i == 0) {
                    g.setFont(Ui.font(Font.PLAIN, 12.5f));
                    g.setColor(Ui.MUTED);
                    g.drawString(cell / 2 + firstNumber + ".", 14, y + 18);
                }
                if (i + 1 == current) { g.setColor(Ui.HOVER); g.fillRoundRect(x - 6, y + 1, half - 6, ROW - 3, 7, 7); }
                Review.Grade q = review != null && i < review.moves.length ? review.moves[i].grade : null;
                g.setFont(Ui.font(Font.BOLD, 14f));
                g.setColor(q != null && !q.mark.isEmpty() ? new Color(q.rgb) : Ui.INK);
                g.drawString(san.get(i) + (q == null ? "" : q.mark), x + 2, y + 19);
            }
            g.dispose();
        }
    }

    /** Vertical bar: how much of it is white is White's winning chance. */
    static final class EvalBar extends JComponent {
        private Integer cp;
        private boolean flipped;
        private String text = "";
        EvalBar() { setPreferredSize(new Dimension(24, 100)); }
        void set(Integer whiteCp, String label, boolean flip) { cp = whiteCp; text = label; flipped = flip; repaint(); }
        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.smooth(g0);
            int w = getWidth(), h = getHeight();
            g.setClip(new RoundRectangle2D.Double(0, 0, w, h, 6, 6));
            double p = cp == null ? 0.5 : Math.max(0.03, Math.min(0.97, Review.winChance(cp) / 100));
            int wh = (int) (h * p);
            g.setColor(new Color(0x45423D)); g.fillRect(0, 0, w, h);
            g.setColor(new Color(0xF2F0EC)); g.fillRect(0, flipped ? 0 : h - wh, w, wh);
            g.setFont(Ui.font(Font.BOLD, 9.5f));
            boolean whiteAhead = cp == null || cp >= 0;
            g.setColor(whiteAhead ? new Color(0x302E2B) : Ui.INK);
            boolean bottom = whiteAhead != flipped;
            g.drawString(text, (w - g.getFontMetrics().stringWidth(text)) / 2, bottom ? h - 6 : 13);
            g.dispose();
        }
    }

    /** The course of the game: White's winning chances after every move. */
    static final class Graph extends JComponent {
        private Review r;
        private int current;
        Graph(IntConsumer onPick) {
            setPreferredSize(new Dimension(320, 84));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 84));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            MouseAdapter ma = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) { go(e); }
                @Override public void mouseDragged(MouseEvent e) { go(e); }
                private void go(MouseEvent e) {
                    if (r == null || r.white.length < 2) return;
                    int n = r.white.length - 1;
                    onPick.accept(Math.max(0, Math.min(n, (int) Math.round(e.getX() * (double) n / getWidth()))));
                }
            };
            addMouseListener(ma);
            addMouseMotionListener(ma);
        }
        void set(Review r, int ply) { this.r = r; current = ply; repaint(); }
        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.smooth(g0);
            int w = getWidth(), h = getHeight();
            g.setClip(new RoundRectangle2D.Double(0, 0, w, h, 10, 10));
            g.setColor(new Color(0x45423D)); g.fillRect(0, 0, w, h);
            if (r != null && r.white.length > 1) {
                int n = r.white.length - 1;
                Path2D p = new Path2D.Double();
                p.moveTo(0, h);
                for (int i = 0; i <= n; i++) p.lineTo(w * (double) i / n, y(i, h));
                p.lineTo(w, h);
                p.closePath();
                g.setColor(new Color(0xE4E1DB)); g.fill(p);
                g.setColor(new Color(128, 128, 128, 120)); g.drawLine(0, h / 2, w, h / 2);
                double cx = w * (double) current / n;
                g.setColor(Ui.ACCENT); g.setStroke(new BasicStroke(2f)); g.draw(new Line2D.Double(cx, 0, cx, h));
                for (int i = 0; i < n; i++) {
                    Review.Grade q = r.moves[i].grade;
                    if (q.ordinal() < Review.Grade.INACCURACY.ordinal()) continue;
                    double x = w * (double) (i + 1) / n, yy = Math.max(5, Math.min(h - 5, y(i + 1, h)));
                    g.setColor(new Color(q.rgb)); g.fill(new Ellipse2D.Double(x - 4, yy - 4, 8, 8));
                }
            }
            g.dispose();
        }
        private double y(int i, int h) { return h * (1 - Review.winChance(r.white[i]) / 100); }
    }
}
