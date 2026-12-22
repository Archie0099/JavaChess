import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.util.*;
import java.util.List;
import javax.swing.*;

/**
 * The board: draws a position and turns mouse input into moves. Move a piece by
 * dragging it, or by clicking it and then its target. Right-drag draws an arrow,
 * right-click marks a square. It knows no rules; it asks its Host.
 *
 * Squares are numbered like the engine's: a8 = 0 ... h1 = 63.
 */
final class BoardView extends JComponent {

    interface Host {
        /** May the user pick up the piece on this square now? */
        boolean canPick(int sq);
        /** Squares it can legally go to. */
        Set<Integer> targets(int sq);
        boolean promotes(int from, int to);
        /** promo is Q, R, B, N, or 0. */
        void play(int from, int to, char promo);
        /** The user clicked while looking at an earlier position. */
        void clickedElsewhere();
    }

    static final String[] THEME_NAMES = {"Walnut", "Forest", "Ocean", "Slate", "Rose"};
    private static final int[][] THEMES = {{0xF0D9B5, 0xB58863}, {0xEBECD0, 0x739552}, {0xDEE3E6, 0x7D9DB5},
            {0xC9CCD1, 0x6E7681}, {0xF3E3E3, 0xB97A83}};

    private final Host host;
    private int[] pieces = new int[64];
    private int lastFrom = -1, lastTo = -1, checkSq = -1;
    private boolean flipped;
    private int theme;

    private int selected = -1;
    private Set<Integer> targets = Collections.emptySet();
    private boolean dragging, wasSelected, dropped;
    private int mx, my;
    private int promoFrom = -1, promoTo = -1;

    private int arrowStart = -1;
    private final List<int[]> userArrows = new ArrayList<>();
    private final List<int[]> arrows = new ArrayList<>();       // from, to, rgb
    private int badgeSq = -1;
    private Review.Grade badge;

    private final List<double[]> moving = new ArrayList<>();    // piece, from, to
    private long animStart;
    private final javax.swing.Timer anim = new javax.swing.Timer(12, e -> tick());
    static int animationMs = 170;

    BoardView(Host host) {
        this.host = host;
        setPreferredSize(new Dimension(640, 640));
        setMinimumSize(new Dimension(280, 280));
        setFocusable(true);
        MouseAdapter ma = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e)  { press(e); }
            @Override public void mouseReleased(MouseEvent e) { release(e); }
            @Override public void mouseDragged(MouseEvent e)  { mx = e.getX(); my = e.getY(); if (dragging) repaint(); }
            @Override public void mouseMoved(MouseEvent e) {
                int s = squareAt(e.getX(), e.getY());
                boolean hand = promoFrom >= 0 || s >= 0 && (targets.contains(s) || host.canPick(s));
                setCursor(Cursor.getPredefinedCursor(hand ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
            }
        };
        addMouseListener(ma);
        addMouseMotionListener(ma);
    }

    // ------------------------------------------------------------------------
    //  What to show
    // ------------------------------------------------------------------------

    void show(int[] now, int from, int to, int check, boolean animate) {
        moving.clear();
        if (animate && !dropped && animationMs > 0) findMovedPieces(pieces, now);
        dropped = false;
        pieces = now.clone();
        lastFrom = from; lastTo = to; checkSq = check;
        clearSelection();
        userArrows.clear();
        if (!moving.isEmpty()) { animStart = System.nanoTime(); anim.start(); }
        repaint();
    }

    /** Pair up pieces that left one square and appeared on another (also covers castling and take-backs). */
    private void findMovedPieces(int[] was, int[] now) {
        List<Integer> gone = new ArrayList<>();
        for (int s = 0; s < 64; s++) if (was[s] != 0 && was[s] != now[s]) gone.add(s);
        for (int s = 0; s < 64; s++) {
            if (now[s] == 0 || was[s] == now[s]) continue;
            int best = -1, bestDist = 99;
            for (int g : gone) if (was[g] == now[s] && Eval.distance(g, s) < bestDist) { best = g; bestDist = Eval.distance(g, s); }
            if (best < 0) continue;
            gone.remove((Integer) best);
            moving.add(new double[]{now[s], best, s});
        }
        if (moving.size() > 4) moving.clear();                   // a jump, not a move
    }

    private void tick() {
        if (System.nanoTime() - animStart > animationMs * 1_000_000L) { moving.clear(); anim.stop(); }
        repaint();
    }

    void setFlipped(boolean f) { flipped = f; clearSelection(); repaint(); }
    boolean isFlipped() { return flipped; }
    void setTheme(int t) { theme = Math.max(0, Math.min(THEMES.length - 1, t)); repaint(); }
    void setArrows(List<int[]> list) { arrows.clear(); arrows.addAll(list); repaint(); }
    void setBadge(int sq, Review.Grade g) { badgeSq = sq; badge = g; repaint(); }
    int pieceOn(int sq) { return pieces[sq]; }
    boolean hasNoArrows() { return arrows.isEmpty(); }

    void clearSelection() {
        selected = -1; targets = Collections.emptySet(); dragging = false; promoFrom = promoTo = -1;
    }

    // ------------------------------------------------------------------------
    //  Mouse
    // ------------------------------------------------------------------------

    private double tile() { return Math.min(getWidth(), getHeight()) / 8.0; }
    private double originX() { return (getWidth() - 8 * tile()) / 2; }
    private double originY() { return (getHeight() - 8 * tile()) / 2; }
    private int col(int s) { return flipped ? 7 - (s & 7) : s & 7; }
    private int row(int s) { return flipped ? 7 - (s >> 3) : s >> 3; }

    int squareAt(int x, int y) {
        int c = (int) Math.floor((x - originX()) / tile()), r = (int) Math.floor((y - originY()) / tile());
        if (c < 0 || c > 7 || r < 0 || r > 7) return -1;
        return flipped ? (7 - r) * 8 + 7 - c : r * 8 + c;
    }

    /** Centre of a square on screen. */
    Point centre(int s) {
        double t = tile();
        return new Point((int) (originX() + (col(s) + 0.5) * t), (int) (originY() + (row(s) + 0.5) * t));
    }

    private void press(MouseEvent e) {
        requestFocusInWindow();
        mx = e.getX(); my = e.getY();
        int s = squareAt(mx, my);
        if (SwingUtilities.isRightMouseButton(e)) { clearSelection(); arrowStart = s; repaint(); return; }
        if (!SwingUtilities.isLeftMouseButton(e)) return;
        userArrows.clear();
        if (promoFrom >= 0) {
            int f = promoFrom, t = promoTo;
            char c = promoChoice(s);
            clearSelection();
            if (c != 0) host.play(f, t, c);
            repaint();
            return;
        }
        if (s < 0) { clearSelection(); repaint(); return; }
        if (selected >= 0 && targets.contains(s)) { commit(selected, s, false); return; }
        if (host.canPick(s)) {
            wasSelected = selected == s;
            selected = s;
            targets = host.targets(s);
            dragging = true;
        } else {
            clearSelection();
            host.clickedElsewhere();
        }
        repaint();
    }

    private void release(MouseEvent e) {
        int s = squareAt(e.getX(), e.getY());
        if (SwingUtilities.isRightMouseButton(e)) {
            if (arrowStart >= 0 && s >= 0) {
                int[] a = {arrowStart, s, 0xE0912C};
                if (!userArrows.removeIf(u -> u[0] == a[0] && u[1] == a[1])) userArrows.add(a);
            }
            arrowStart = -1;
            repaint();
            return;
        }
        if (!dragging) return;
        dragging = false;
        if (s == selected) { if (wasSelected) clearSelection(); }
        else if (targets.contains(s)) commit(selected, s, true);
        repaint();
    }

    private void commit(int from, int to, boolean byDrop) {
        if (host.promotes(from, to)) {
            dragging = false;
            targets = Collections.emptySet();
            promoFrom = from; promoTo = to;
            repaint();
            return;
        }
        clearSelection();
        dropped = byDrop;                                        // it is already there: do not animate it again
        host.play(from, to, (char) 0);
        dropped = false;
    }

    private char promoChoice(int s) {
        if (s < 0 || (s & 7) != (promoTo & 7)) return 0;
        int i = Math.abs((s >> 3) - (promoTo >> 3));
        return i < 4 ? "QNRB".charAt(i) : 0;
    }

    // ------------------------------------------------------------------------
    //  Painting
    // ------------------------------------------------------------------------

    @Override protected void paintComponent(Graphics g0) {
        Graphics2D g = Ui.smooth(g0);
        double t = tile(), ox = originX(), oy = originY();
        Color light = new Color(THEMES[theme][0]), dark = new Color(THEMES[theme][1]);
        g.setFont(Ui.font(Font.BOLD, (float) Math.max(9, t * 0.16)));
        FontMetrics fm = g.getFontMetrics();

        for (int s = 0; s < 64; s++) {
            double x = ox + col(s) * t, y = oy + row(s) * t;
            boolean isLight = ((s >> 3) + s & 1) == 0;
            Rectangle2D cell = new Rectangle2D.Double(x, y, t + 0.6, t + 0.6);
            g.setColor(isLight ? light : dark);
            g.fill(cell);
            if (s == lastFrom || s == lastTo) { g.setColor(new Color(255, 213, 0, 95)); g.fill(cell); }
            if (s == selected)                { g.setColor(new Color(30, 130, 60, 130)); g.fill(cell); }
            if (s == checkSq) {
                g.setPaint(new RadialGradientPaint(new Point2D.Double(x + t / 2, y + t / 2), (float) (t * 0.62),
                        new float[]{0f, 0.45f, 1f}, new Color[]{new Color(255, 0, 0, 230), new Color(225, 0, 0, 170), new Color(160, 0, 0, 0)}));
                g.fill(cell);
            }
            g.setColor(isLight ? dark : light);
            if (col(s) == 0) g.drawString(String.valueOf(8 - (s >> 3)), (float) (x + t * 0.04), (float) (y + fm.getAscent() * 0.95));
            if (row(s) == 7) { String f = String.valueOf((char) ('a' + (s & 7))); g.drawString(f, (float) (x + t * 0.96 - fm.stringWidth(f)), (float) (y + t * 0.95)); }
        }

        Set<Integer> landing = new HashSet<>();
        for (double[] m : moving) landing.add((int) m[2]);
        for (int s = 0; s < 64; s++) {
            if (pieces[s] == 0 || landing.contains(s) || s == promoFrom) continue;
            Composite was = g.getComposite();
            if (dragging && s == selected) g.setComposite(AlphaComposite.SrcOver.derive(0.35f));
            PieceArt.paint(g, pieces[s], ox + col(s) * t, oy + row(s) * t, t);
            g.setComposite(was);
        }
        double k = Math.min(1, (System.nanoTime() - animStart) / (animationMs * 1e6));
        k = 1 - (1 - k) * (1 - k) * (1 - k);
        for (double[] m : moving) {
            int a = (int) m[1], b = (int) m[2];
            PieceArt.paint(g, (int) m[0], ox + (col(a) + (col(b) - col(a)) * k) * t, oy + (row(a) + (row(b) - row(a)) * k) * t, t);
        }

        g.setColor(new Color(20, 60, 25, 90));
        for (int s : targets) {
            double x = ox + col(s) * t, y = oy + row(s) * t;
            boolean capture = pieces[s] != 0 || (pieces[selected] - 1) % 6 == 0 && ((s ^ selected) & 7) != 0;
            if (capture) {
                g.setStroke(new BasicStroke((float) (t * 0.085)));
                g.draw(new Ellipse2D.Double(x + t * 0.06, y + t * 0.06, t * 0.88, t * 0.88));
            } else g.fill(new Ellipse2D.Double(x + t * 0.35, y + t * 0.35, t * 0.3, t * 0.3));
        }

        for (int[] a : arrows) arrow(g, a, t);
        for (int[] a : userArrows) arrow(g, a, t);
        if (badge != null && badgeSq >= 0 && !badge.mark.isEmpty() && moving.isEmpty()) paintBadge(g, t, ox, oy);
        if (promoFrom >= 0) paintPromotion(g, t, ox, oy);
        if (dragging && selected >= 0) PieceArt.paint(g, pieces[selected], mx - t * 0.55, my - t * 0.55, t * 1.1);
        g.dispose();
    }

    private void arrow(Graphics2D g, int[] a, double t) {
        Color c = new Color(a[2]);
        g.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), 190));
        Point p = centre(a[0]), q = centre(a[1]);
        if (a[0] == a[1]) {
            g.setStroke(new BasicStroke((float) (t * 0.07)));
            g.draw(new Ellipse2D.Double(p.x - t * 0.45, p.y - t * 0.45, t * 0.9, t * 0.9));
            return;
        }
        double ang = Math.atan2(q.y - p.y, q.x - p.x), len = p.distance(q);
        AffineTransform old = g.getTransform();
        g.translate(p.x, p.y);
        g.rotate(ang);
        double w = t * 0.085, head = t * 0.38, tip = len - t * 0.08;
        Path2D s = new Path2D.Double();
        s.moveTo(t * 0.3, -w); s.lineTo(tip - head, -w); s.lineTo(tip - head, -t * 0.22); s.lineTo(tip, 0);
        s.lineTo(tip - head, t * 0.22); s.lineTo(tip - head, w); s.lineTo(t * 0.3, w); s.closePath();
        g.fill(s);
        g.setTransform(old);
    }

    private void paintBadge(Graphics2D g, double t, double ox, double oy) {
        double d = t * 0.38;
        double x = Math.min(ox + (col(badgeSq) + 1) * t - d * 0.62, ox + 8 * t - d), y = Math.max(oy, oy + row(badgeSq) * t - d * 0.38);
        g.setColor(new Color(0, 0, 0, 70)); g.fill(new Ellipse2D.Double(x, y + 1.5, d, d));
        g.setColor(new Color(badge.rgb));   g.fill(new Ellipse2D.Double(x, y, d, d));
        g.setColor(Color.WHITE);
        g.setFont(Ui.font(Font.BOLD, (float) (d * 0.62)));
        FontMetrics fm = g.getFontMetrics();
        g.drawString(badge.mark, (float) (x + (d - fm.stringWidth(badge.mark)) / 2), (float) (y + (d - fm.getHeight()) / 2 + fm.getAscent()));
    }

    private void paintPromotion(Graphics2D g, double t, double ox, double oy) {
        g.setColor(new Color(0, 0, 0, 120));
        g.fill(new Rectangle2D.Double(ox, oy, 8 * t, 8 * t));
        int dir = promoTo < 8 ? 8 : -8, o = promoTo < 8 ? 0 : 6;
        int[] kinds = {5, 2, 4, 3};
        for (int i = 0; i < 4; i++) {
            int s = promoTo + i * dir;
            double x = ox + col(s) * t, y = oy + row(s) * t;
            g.setColor(new Color(0xF4F1EA));
            g.fill(new Ellipse2D.Double(x + 2, y + 2, t - 4, t - 4));
            PieceArt.paint(g, kinds[i] + o, x + t * 0.08, y + t * 0.08, t * 0.84);
        }
    }
}
