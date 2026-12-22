import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.util.function.IntConsumer;
import javax.swing.*;

/** Colours, fonts and the few custom-drawn controls the window is made of. */
final class Ui {
    private Ui() { }

    static final Color BG = new Color(0x211F1C), PANEL = new Color(0x2B2926), RAISED = new Color(0x3A3733),
            HOVER = new Color(0x4A4641), INK = new Color(0xECE9E4), MUTED = new Color(0xA39F98),
            ACCENT = new Color(0x5E9A2F), ACCENT_HOVER = new Color(0x6DB036), WARN = new Color(0xE0604F);

    static Font font(int style, float size) { return new Font("Segoe UI", style, 12).deriveFont(size); }

    static Graphics2D smooth(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g2;
    }

    static JLabel label(String text, int style, float size, Color c) {
        JLabel l = new JLabel(text) {                             // always as wide as the panel: never clipped by rounding
            @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
        };
        l.setFont(font(style, size));
        l.setForeground(c);
        l.setAlignmentX(0);
        return l;
    }

    /** Flat rounded button, with text or a small drawn symbol (first, prev, next, last, flip, menu). */
    static final class Button extends JButton {
        private final String symbol;
        private final boolean primary;
        private boolean on;

        Button(String text, boolean primary, Runnable action) { this(text, null, primary, action); }

        private Button(String text, String symbol, boolean primary, Runnable action) {
            super(text);
            this.symbol = symbol;
            this.primary = primary;
            setFont(font(Font.BOLD, 13f));
            setForeground(INK);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setRolloverEnabled(true);
            setMargin(new Insets(0, 0, 0, 0));
            setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addActionListener(e -> action.run());
        }
        static Button symbol(String symbol, String tip, Runnable action) {
            Button b = new Button("", symbol, false, action);
            b.setToolTipText(tip);
            b.getAccessibleContext().setAccessibleName(tip);
            b.setPreferredSize(new Dimension(44, 34));
            return b;
        }
        void setOn(boolean on) { if (this.on != on) { this.on = on; repaint(); } }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            boolean hot = getModel().isRollover() && isEnabled();
            Color c = primary || on ? (hot ? ACCENT_HOVER : ACCENT) : hot ? HOVER : RAISED;
            if (!isEnabled()) c = PANEL;
            g2.setColor(c);
            g2.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), 9, 9));
            if (isFocusOwner()) {
                g2.setColor(MUTED);
                g2.draw(new RoundRectangle2D.Double(1, 1, getWidth() - 2, getHeight() - 2, 8, 8));
            }
            g2.setColor(isEnabled() ? INK : new Color(0x6B6762));
            if (symbol != null) drawSymbol(g2, getWidth() / 2.0, getHeight() / 2.0);
            else {
                g2.setFont(getFont());
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(getText(), (getWidth() - fm.stringWidth(getText())) / 2f,
                        (getHeight() - fm.getHeight()) / 2f + fm.getAscent());
            }
            g2.dispose();
        }

        private void drawSymbol(Graphics2D g, double x, double y) {
            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            switch (symbol) {
                case "first": tri(g, x + 1, y, -1); g.fill(new Rectangle2D.Double(x - 8, y - 6, 2.5, 12)); break;
                case "last":  tri(g, x - 1, y, 1);  g.fill(new Rectangle2D.Double(x + 5.5, y - 6, 2.5, 12)); break;
                case "prev":  tri(g, x, y, -1); break;
                case "next":  tri(g, x, y, 1); break;
                case "flip":
                    for (int d = -1; d <= 1; d += 2) {
                        g.draw(new Line2D.Double(x + 4 * d, y - 6, x + 4 * d, y + 6));
                        g.draw(new Line2D.Double(x + 4 * d, y - 6 * d, x + 4 * d - 3, y - 3 * d));
                        g.draw(new Line2D.Double(x + 4 * d, y - 6 * d, x + 4 * d + 3, y - 3 * d));
                    }
                    break;
                default: for (int i = -5; i <= 5; i += 5) g.draw(new Line2D.Double(x - 7, y + i, x + 7, y + i));
            }
        }
        private static void tri(Graphics2D g, double x, double y, int dir) {
            Path2D p = new Path2D.Double();
            p.moveTo(x - 4 * dir, y - 6.5); p.lineTo(x + 5 * dir, y); p.lineTo(x - 4 * dir, y + 6.5); p.closePath();
            g.fill(p);
        }
    }

    /** A row of equally wide buttons that closes up when some of them are hidden. */
    static final class Row extends JPanel {
        Row() { super(null); setOpaque(false); setAlignmentX(0); }
        @Override public void doLayout() {
            int n = 0, i = 0, gap = 6;
            for (Component c : getComponents()) if (c.isVisible()) n++;
            for (Component c : getComponents()) {
                if (!c.isVisible()) continue;
                int x0 = i * (getWidth() + gap) / n, x1 = (i + 1) * (getWidth() + gap) / n - gap;
                c.setBounds(x0, 0, x1 - x0, getHeight());
                i++;
            }
        }
        @Override public Dimension getPreferredSize() { return new Dimension(200, 34); }
        @Override public Dimension getMinimumSize() { return new Dimension(100, 34); }
        @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, 34); }
    }

    /** A set of buttons of which exactly one is selected. */
    static final class Choice extends JPanel {
        private final Button[] buttons;
        private int index;
        private final IntConsumer onChange;

        Choice(String[] options, int columns, int selected, IntConsumer onChange) {
            super(new GridLayout(0, columns, 6, 6));
            setOpaque(false);
            setAlignmentX(0);
            this.onChange = onChange;
            buttons = new Button[options.length];
            for (int i = 0; i < options.length; i++) {
                final int k = i;
                buttons[i] = new Button(options[i], false, () -> select(k));
                add(buttons[i]);
            }
            select(Math.max(0, Math.min(options.length - 1, selected)));
        }
        void select(int k) {
            index = k;
            for (int i = 0; i < buttons.length; i++) buttons[i].setOn(i == k);
            if (onChange != null) onChange.accept(k);
        }
        int index() { return index; }
        @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
    }

    static JScrollPane scroll(JComponent c) {
        JScrollPane s = new JScrollPane(c, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        s.setBorder(BorderFactory.createEmptyBorder());
        s.getViewport().setBackground(PANEL);
        s.setBackground(PANEL);
        s.getVerticalScrollBar().setUnitIncrement(24);
        s.getVerticalScrollBar().setPreferredSize(new Dimension(9, 0));
        s.getVerticalScrollBar().setUI(new javax.swing.plaf.basic.BasicScrollBarUI() {
            @Override protected void paintTrack(Graphics g, JComponent c, Rectangle r) { g.setColor(PANEL); g.fillRect(r.x, r.y, r.width, r.height); }
            @Override protected void paintThumb(Graphics g, JComponent c, Rectangle r) {
                Graphics2D g2 = smooth(g);
                g2.setColor(HOVER);
                g2.fillRoundRect(r.x + 1, r.y + 1, r.width - 2, r.height - 2, 7, 7);
                g2.dispose();
            }
            private JButton none() { JButton b = new JButton(); b.setPreferredSize(new Dimension(0, 0)); return b; }
            @Override protected JButton createDecreaseButton(int o) { return none(); }
            @Override protected JButton createIncreaseButton(int o) { return none(); }
        });
        return s;
    }
}
