import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.concurrent.Callable;
import javax.swing.*;

/**
 * Drives the real window content with simulated mouse input, without opening a
 * window. Optionally saves screenshots:   java GuiTest [folder for pictures]
 */
public class GuiTest {
    static GameScreen s;
    static int fails = 0;
    static String pics;

    static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok    " : "  FAIL  ") + what);
        if (!ok) fails++;
    }

    static <T> T ui(Callable<T> c) throws Exception {
        Object[] out = new Object[1];
        Exception[] err = new Exception[1];
        SwingUtilities.invokeAndWait(() -> { try { out[0] = c.call(); } catch (Exception e) { err[0] = e; } });
        if (err[0] != null) throw err[0];
        @SuppressWarnings("unchecked") T t = (T) out[0];
        return t;
    }
    static void run(Runnable r) throws Exception { ui(() -> { r.run(); return 0; }); }

    static boolean waitFor(Callable<Boolean> c, long ms) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) { if (ui(c)) return true; Thread.sleep(20); }
        return false;
    }

    static void layout(Component c) {
        c.invalidate();                                          // without a window Swing never re-measures by itself
        c.doLayout();
        if (c instanceof Container) for (Component k : ((Container) c).getComponents()) layout(k);
    }

    static void mouse(int id, int button, Point p) {
        int mask = button == 1 ? InputEvent.BUTTON1_DOWN_MASK : InputEvent.BUTTON3_DOWN_MASK;
        s.board.dispatchEvent(new MouseEvent(s.board, id, System.currentTimeMillis(), mask, p.x, p.y, 1, false,
                id == MouseEvent.MOUSE_DRAGGED ? 0 : button));
    }
    static int sq(String a) { return SearchBoard.algToSq(a); }
    static void click(String a) throws Exception {
        run(() -> { Point p = s.board.centre(sq(a)); mouse(MouseEvent.MOUSE_PRESSED, 1, p); mouse(MouseEvent.MOUSE_RELEASED, 1, p); });
    }
    static void drag(String a, String b) throws Exception {
        run(() -> { mouse(MouseEvent.MOUSE_PRESSED, 1, s.board.centre(sq(a))); mouse(MouseEvent.MOUSE_DRAGGED, 1, s.board.centre(sq(b)));
                    mouse(MouseEvent.MOUSE_RELEASED, 1, s.board.centre(sq(b))); });
    }
    static void moves(String... m) throws Exception { for (String x : m) { click(x.substring(0, 2)); click(x.substring(2, 4)); } }
    static int ply() throws Exception { return ui(() -> s.game.ply()); }
    static String fen() throws Exception { return ui(() -> s.game.toFEN()); }

    static void picture(String name) throws Exception {
        if (pics == null) return;
        Thread.sleep(250);                                       // let the slide animation end
        run(() -> {
            layout(s);
            BufferedImage im = new BufferedImage(s.getWidth(), s.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = im.createGraphics();
            s.printAll(g);
            g.dispose();
            try { javax.imageio.ImageIO.write(im, "png", new File(pics, name + ".png")); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    public static void main(String[] a) throws Exception {
        System.setProperty("java.awt.headless", "true");
        System.setProperty("chess.test", "true");
        pics = a.length > 0 ? a[0] : null;
        Sounds.on = false;
        run(() -> { s = new GameScreen(); Sounds.on = false; s.setSize(1060, 720); layout(s); });
        picture("1-setup");

        System.out.println("against the engine:");
        run(() -> s.start(Level.BEGINNER, true, 0, 0));
        run(() -> layout(s));
        drag("e2", "e5");
        check(ply() == 0, "an illegal drag does nothing");
        drag("e2", "e4");
        check(ply() == 1, "dragging a piece moves it");
        click("d2");
        check(ply() == 1 && ui(() -> !s.canPick(sq("d2"))), "cannot move while it is the engine's turn");
        check(waitFor(() -> s.game.ply() == 2 && !s.thinking, 15_000), "the engine answers");
        click("g1");
        picture("2-play");
        click("f3");
        check(ply() >= 3, "clicking a piece and then a square moves it");
        waitFor(() -> s.game.ply() == 4, 15_000);
        press("Take back");
        check(ply() == 2 && ui(() -> !s.thinking), "take back returns to your previous turn");
        drag("d2", "d4");
        press("Take back");
        Thread.sleep(900);
        check(ply() == 2 && ui(() -> !s.thinking), "take back while the engine is thinking cancels its move");
        press("Hint");
        check(waitFor(() -> !s.board.hasNoArrows(), 5_000), "hint shows an arrow");
        press("Resign");
        check("0-1".equals(ui(() -> s.result)), "resigning loses the game");

        run(() -> s.start(Level.BEGINNER, false, 0, 0));
        check(waitFor(() -> s.game.ply() == 1 && !s.thinking, 15_000) && ui(() -> s.board.isFlipped()), "playing Black: board turned, engine starts");
        press("Take back");
        check(ply() == 1, "the engine's opening move cannot be taken back into a dead end");
        for (int i = 0; i < 25; i++) { final int k = i; run(() -> s.start(Level.BEGINNER, k % 2 == 0, 0, 0)); if (i % 3 == 0) Thread.sleep(30); }
        run(() -> s.start(Level.BEGINNER, true, 0, 0));
        Thread.sleep(700);
        check(ply() == 0, "restarting quickly never lets an old answer into the new game");
        drag("e2", "e4");
        check(waitFor(() -> s.game.ply() == 2, 15_000), "... and the engine still works afterwards");

        run(() -> s.start(Level.BEGINNER, true, 0, 0));
        moves("e2e4");
        waitFor(() -> s.game.ply() == 2 && !s.thinking, 15_000);
        moves("d2d3");
        waitFor(() -> s.game.ply() == 4 && !s.thinking, 15_000);
        press("Take back");
        check(ui(() -> s.game.totalPlies()) == 2, "moves taken back disappear from the move list");
        run(() -> { s.goTo(0); s.goTo(s.game.totalPlies()); });
        check(ui(() -> s.shown) == 2, "and 'last position' still works");
        press("Hint");
        moves("d2d3");
        waitFor(() -> s.game.ply() == 4 && !s.thinking, 15_000);
        check(ui(() -> s.board.hasNoArrows()), "a late hint never shows up after you have moved");
        press("Take back");
        press("Resign");
        press("Review game");
        check(waitFor(() -> s.review != null, 40_000) && ui(() -> s.review.moves.length) == 2, "take back, resign, review works");
        press("Explore");
        for (int i = 0; i < 4; i++) run(() -> s.goTo(s.shown + 1));
        check(ui(() -> s.shown) == 2, "and can be stepped through afterwards");
        check(ui(() -> s.pgn()).contains("[Result \"0-1\"]"), "a resigned game keeps its result when explored and saved");

        System.out.println("two players:");
        run(() -> s.start(null, true, 0, 0));
        moves("f2f3", "e7e5", "g2g4", "d8h4");
        check("0-1".equals(ui(() -> s.result)) && ui(() -> s.reason).equals("By checkmate"), "checkmate ends the game: " + ui(() -> s.reason));
        picture("3-mate");
        moves("e1f2");
        check(ply() == 4, "no moves after the game is over");
        run(() -> s.goTo(2));
        check(ui(() -> s.shown) == 2 && ply() == 4, "looking back does not change the game");
        press("Review game");
        check(waitFor(() -> s.review != null, 40_000), "review finishes");
        check(ui(() -> s.review.moves[2].grade) == Review.Grade.BLUNDER, "2.g4 is called a blunder");
        run(() -> s.goTo(3));
        picture("4-review");
        press("Explore");
        moves("e7e6");
        check(ui(() -> s.mode) == GameScreen.Mode.EXPLORE && ply() == 3, "explore: Black's pawn is already on e5, so nothing moves");
        moves("b8c6");
        check(ply() == 4 && ui(() -> s.game.getFullSAN().get(3)).equals("Nc6"), "explore: a different move starts a new branch");
        check(waitFor(() -> s.analysisLine().length() > 12, 10_000), "live analysis shows a line: " + ui(() -> s.analysisLine()));
        run(() -> s.goTo(1));
        check(ply() == 1 && ui(() -> s.game.totalPlies()) == 4, "explore: stepping back keeps the later moves");
        moves("e7e5");
        check(ui(() -> s.game.totalPlies()) == 4, "explore: replaying the same move keeps the later moves");

        run(() -> s.start(null, true, 0, 0));
        press("Analyse");
        moves("f2f3", "e7e5", "g2g4");
        Thread.sleep(500);
        moves("d8h4");
        Thread.sleep(400);
        check(ui(() -> !s.analysing && s.board.hasNoArrows()), "analysis ends with the game");
        run(() -> s.load("1. f3 e5 2. g4 Qh4# 0-1"));
        boolean clean = true;
        for (int i = 0; i < 6; i++) {
            run(() -> s.goTo(3));
            Thread.sleep(200 + 40 * i);
            run(() -> s.goTo(4));
            Thread.sleep(300);
            clean &= ui(() -> s.board.hasNoArrows());
        }
        check(clean, "an analysis arrow never lingers on the next position");
        run(() -> s.load("[Result \"1-0\"]\n\n1. e4 e5 2. Nf3 Nc6 3. Bb5 a6 1-0"));
        check(ui(() -> s.pgn()).contains("[Result \"1-0\"]"), "a resignation in an opened file is kept when saving");
        press("Review game");
        waitFor(() -> s.review != null, 40_000);
        moves("d2d4");
        check(ply() == 1 && ui(() -> s.game.getFullSAN().get(0)).equals("d4"), "after a review you can play on from the position shown");
        check(!ui(() -> s.pgn()).contains("[Result \"1-0\"]"), "but a changed game does not keep the old result");

        System.out.println("special moves and files:");
        run(() -> s.load("7k/P7/8/8/8/8/8/K7 w - - 0 1"));
        drag("a7", "a8");
        picture("5-promotion");
        click("e4");
        check(ply() == 0, "clicking away cancels a promotion");
        drag("a7", "a8");
        click("a7");
        check(fen().startsWith("N6k/"), "second choice in the picker is a knight: " + fen());
        run(() -> s.load("r3k2r/8/8/3pP3/8/8/8/R3K2R w KQkq d6 0 1"));
        drag("e5", "d6");
        check(fen().startsWith("r3k2r/8/3P4/8/"), "en passant removes the pawn");
        click("e8"); click("c8"); drag("e1", "g1");
        check(fen().startsWith("2kr3r/8/3P4/8/8/8/8/R4RK1"), "both kinds of castling: " + fen());
        String pgn = "[White \"Morphy\"]\n[Black \"Duke / Count\"]\n[Result \"1-0\"]\n\n1.e4 e5 2.Nf3 d6 3.d4 Bg4 4.dxe5 Bxf3 5.Qxf3 dxe5 6.Bc4 Nf6 "
                + "7.Qb3 Qe7 8.Nc3 c6 9.Bg5 b5 10.Nxb5 cxb5 11.Bxb5+ Nbd7 12.O-O-O Rd8 13.Rxd7 Rxd7 14.Rd1 Qe6 15.Bxd7+ Nxd7 16.Qb8+ Nxb8 17.Rd8# 1-0";
        check(ui(() -> s.load(pgn)) && ui(() -> s.game.totalPlies()) == 33 && ui(() -> s.shown) == 0, "opens a PGN file at the start");
        String again = ui(() -> s.pgn());
        check(again.contains("17. Rd8# 1-0") && again.contains("Morphy") && ui(() -> s.shown) == 0, "and writes it back out");
        run(() -> s.goTo(27));
        waitFor(() -> s.analysisLine().contains("Bxd7") || s.analysisLine().length() > 12, 10_000);
        Thread.sleep(1500);
        picture("6-analysis");
        check(!ui(() -> s.load("hello there")) && ui(() -> s.game.totalPlies()) == 33, "nonsense text is refused and changes nothing");
        press("Review game");
        check(waitFor(() -> s.review != null, 60_000), "reviewing a full game");
        run(() -> s.goTo(18));
        picture("7-review");

        System.out.println("clock:");
        run(() -> s.start(null, true, 500, 0));
        moves("e2e4", "e7e5");
        check(waitFor(() -> s.result != null, 3_000) && ui(() -> s.result).equals("0-1"), "running out of time loses: " + ui(() -> s.reason));
        run(() -> { s.start(Level.CLUB, true, 60_000, 1_000); });
        moves("e2e4");
        waitFor(() -> s.game.ply() == 2, 10_000);
        moves("d2d4");
        waitFor(() -> s.game.ply() == 4, 10_000);
        check(ui(() -> s.clock[0]) > 59_000 && ui(() -> s.clock[0]) <= 62_000 && ui(() -> s.result) == null, "clock counts down and adds the increment");
        run(() -> { s.start(null, true, 3_000, 0); });
        moves("e2e4", "e7e5", "d2d4");
        Thread.sleep(400);
        long[] before = ui(() -> s.clock.clone());
        press("Take back");
        long[] after = ui(() -> s.clock.clone());
        check(ui(() -> s.game.ply()) == 2 && after[0] <= before[0] && after[1] <= before[1] && after[1] > before[1] - 1_000,
                "take back leaves the clocks alone: " + before[0] + " / " + before[1] + " ms, then " + after[0] + " / " + after[1]);
        check(waitFor(() -> s.result != null, 5_000) && !ui(() -> find(s, "Take back").isEnabled()), "a game lost on time cannot be taken back");
        run(() -> { s.setSize(780, 600); layout(s); });
        picture("8-small");

        System.out.println(fails == 0 ? "ALL WINDOW TESTS PASSED" : fails + " FAILURES");
        System.exit(fails == 0 ? 0 : 1);
    }

    /** Click the visible button with this text. */
    static void press(String text) throws Exception {
        run(() -> { AbstractButton b = find(s, text); if (b == null) throw new IllegalStateException("no button " + text); b.doClick(0); });
    }
    static AbstractButton find(Container c, String text) {
        for (Component k : c.getComponents()) {
            if (!k.isVisible()) continue;
            if (k instanceof AbstractButton && text.equals(((AbstractButton) k).getText())) return (AbstractButton) k;
            if (k instanceof Container) { AbstractButton b = find((Container) k, text); if (b != null) return b; }
        }
        return null;
    }
}
