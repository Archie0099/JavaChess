import java.awt.*;
import java.awt.datatransfer.*;
import java.awt.event.ActionEvent;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.IntConsumer;
import java.util.prefs.Preferences;
import javax.swing.*;

/**
 * The whole window content: board, side panel and everything that happens in a
 * game. All state lives on the Swing thread. Engine work runs one job at a time
 * on a background thread; each job has a number, and an answer that arrives
 * after its job was cancelled is thrown away.
 */
final class GameScreen extends JPanel implements BoardView.Host {

    /** VERSUS = against the engine, FRIENDS = two people, EXPLORE = free analysis board. */
    enum Mode { VERSUS, FRIENDS, EXPLORE }

    private static final String[] TIMES = {"No clock", "3 + 2", "5 + 0", "10 + 5", "15 + 10"};
    private static final int[][] TIME_VALUES = {{0, 0}, {180, 2}, {300, 0}, {600, 5}, {900, 10}};

    // ---- game state
    Game game = new Game();
    Mode mode = Mode.FRIENDS;
    Level level = Level.CLUB;
    boolean humanWhite = true;
    String result;                               // null while playing, else "1-0", "0-1", "1/2-1/2"
    String reason = "";
    int shown;                                   // which half-move the board shows
    private String whiteName = "White", blackName = "Black";
    final long[] clock = {-1, -1};
    private long incrementMs, clockAt;

    // ---- engine
    private volatile Engine engine;
    private volatile int job;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> Engine.daemon(r, "engine"));
    boolean thinking, analysing, reviewing;
    private boolean assisting;                   // the running job is a hint or live analysis of the shown position
    private String knownResult;                  // result of an explored game that the board alone cannot tell
    Review review;
    private Integer liveEval;                    // White's score of the shown position while analysing
    private String liveEvalText = "";

    // ---- parts
    final BoardView board = new BoardView(this);
    private final Panels.EvalBar evalBar = new Panels.EvalBar();
    private final Panels.PlayerBar top = new Panels.PlayerBar(), bottom = new Panels.PlayerBar();
    private final Panels.MoveList moveList = new Panels.MoveList(this::goTo);
    private final Panels.Graph graph = new Panels.Graph(this::goTo);
    private final JLabel opening = Ui.label(" ", Font.PLAIN, 13f, Ui.MUTED);
    private final JLabel headline = Ui.label(" ", Font.BOLD, 17f, Ui.INK), detail = Ui.label(" ", Font.PLAIN, 13f, Ui.MUTED);
    private final JLabel[] lines = new JLabel[3];
    private final JPanel linesPanel = column(), endRow = new Ui.Row();
    private final CardLayout cards = new CardLayout();
    private final JPanel side = new JPanel(cards);
    private Ui.Button takeBack, hint, resign, analyse, reviewBtn, rematch, explore, backToGame;
    private Ui.Choice opponentPick, colourPick, timePick;
    private JPanel colourBox;
    private final javax.swing.Timer ticker = new javax.swing.Timer(100, e -> tick());
    private final javax.swing.Timer analyseSoon = new javax.swing.Timer(150, e -> runAnalysis());
    private final Preferences prefs = preferences();

    GameScreen() {
        super(new BorderLayout(12, 0));
        setBackground(Ui.BG);
        setBorder(BorderFactory.createEmptyBorder(14, 14, 14, 14));
        JPanel boardArea = new JPanel(null) {                    // board as big as fits, bar exactly as tall
            @Override public void doLayout() {
                int bar = evalBar.isVisible() ? 32 : 0;
                int size = Math.max(80, Math.min(getWidth() - bar, getHeight()) / 8 * 8);
                int x = (getWidth() - bar - size) / 2, y = (getHeight() - size) / 2;
                evalBar.setBounds(x, y, 24, size);
                board.setBounds(x + bar, y, size, size);
            }
            @Override public Dimension getPreferredSize() { return new Dimension(680, 680); }
        };
        boardArea.setOpaque(false);
        boardArea.add(evalBar);
        boardArea.add(board);
        add(boardArea, BorderLayout.CENTER);
        side.setOpaque(false);
        side.setPreferredSize(new Dimension(344, 640));
        side.add(setupCard(), "setup");
        side.add(gameCard(), "game");
        add(side, BorderLayout.EAST);
        board.setTheme(pref("theme", 0));
        Sounds.on = pref("sound", 1) == 1;
        analyseSoon.setRepeats(false);
        keys();
        worker.submit(() -> {                    // loads the opening files; the board is already usable
            engine = new Engine(64, 1);
            SwingUtilities.invokeLater(this::refresh);
        });
        show(0, false);
        showSetup();
    }

    // ------------------------------------------------------------------------
    //  Building the side panel
    // ------------------------------------------------------------------------

    private static JPanel column() {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setOpaque(false);
        p.setAlignmentX(0);
        return p;
    }

    private JPanel setupCard() {
        JPanel p = column();
        p.setOpaque(true);
        p.setBackground(Ui.PANEL);
        p.setBorder(BorderFactory.createEmptyBorder(20, 20, 20, 20));
        p.add(Ui.label("New game", Font.BOLD, 24f, Ui.INK));
        p.add(Box.createVerticalStrut(16));
        p.add(Ui.label("Opponent", Font.BOLD, 13f, Ui.MUTED));
        p.add(Box.createVerticalStrut(6));
        String[] who = new String[Level.values().length + 1];
        for (Level l : Level.values()) who[l.ordinal()] = l.label;
        who[who.length - 1] = "A friend";
        colourBox = column();
        opponentPick = new Ui.Choice(who, 2, pref("opponent", Level.CLUB.ordinal()), i -> colourBox.setVisible(i < Level.values().length));
        p.add(opponentPick);
        p.add(Box.createVerticalStrut(16));
        colourBox.add(Ui.label("You play", Font.BOLD, 13f, Ui.MUTED));
        colourBox.add(Box.createVerticalStrut(6));
        colourPick = new Ui.Choice(new String[]{"White", "Random", "Black"}, 3, pref("colour", 0), null);
        colourBox.add(colourPick);
        colourBox.add(Box.createVerticalStrut(16));
        p.add(colourBox);
        p.add(Ui.label("Time (minutes + seconds per move)", Font.BOLD, 13f, Ui.MUTED));
        p.add(Box.createVerticalStrut(6));
        timePick = new Ui.Choice(TIMES, 3, pref("time", 0), null);
        p.add(timePick);
        p.add(Box.createVerticalStrut(22));
        p.add(wide(new Ui.Button("Start game", true, this::startFromSetup)));
        p.add(Box.createVerticalStrut(8));
        p.add(wide(new Ui.Button("Analysis board", false, () -> explore(new Game()))));
        p.add(Box.createVerticalStrut(8));
        p.add(wide(new Ui.Button("Open a saved game", false, this::openFile)));
        p.add(Box.createVerticalStrut(8));
        backToGame = new Ui.Button("Back to the game", false, () -> cards.show(side, "game"));
        p.add(wide(backToGame));
        p.add(Box.createVerticalGlue());
        return p;
    }

    private static JComponent wide(Ui.Button b) {
        b.setAlignmentX(0);
        b.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        b.setPreferredSize(new Dimension(200, 40));
        return b;
    }

    private JPanel gameCard() {
        JPanel info = column();
        info.setBorder(BorderFactory.createEmptyBorder(8, 14, 8, 14));
        info.add(opening);
        info.add(headline);
        info.add(detail);
        reviewBtn = new Ui.Button("Review game", true, this::startReview);
        explore = new Ui.Button("Explore", false, () -> explore(null));
        rematch = new Ui.Button("Rematch", false, this::rematch);
        endRow.add(reviewBtn);
        endRow.add(explore);
        endRow.add(rematch);
        info.add(Box.createVerticalStrut(6));
        info.add(endRow);

        JPanel south = column();
        south.setBorder(BorderFactory.createEmptyBorder(8, 10, 10, 10));
        graph.setAlignmentX(0);
        south.add(graph);
        for (int i = 0; i < 3; i++) {
            lines[i] = Ui.label(" ", Font.PLAIN, 12.5f, i == 0 ? Ui.INK : Ui.MUTED);
            linesPanel.add(lines[i]);
            linesPanel.add(Box.createVerticalStrut(3));
        }
        south.add(linesPanel);
        south.add(Box.createVerticalStrut(8));
        JPanel nav = new Ui.Row();
        nav.add(Ui.Button.symbol("first", "First position (Home)", () -> goTo(0)));
        nav.add(Ui.Button.symbol("prev", "One move back (left arrow)", () -> goTo(shown - 1)));
        nav.add(Ui.Button.symbol("next", "One move forward (right arrow)", () -> goTo(shown + 1)));
        nav.add(Ui.Button.symbol("last", "Latest position (End)", () -> goTo(game.totalPlies())));
        nav.add(Ui.Button.symbol("flip", "Turn the board (F)", this::flip));
        Ui.Button[] menu = new Ui.Button[1];
        menu[0] = Ui.Button.symbol("menu", "Menu", () -> menu().show(menu[0], 0, menu[0].getHeight()));
        nav.add(menu[0]);
        south.add(nav);
        south.add(Box.createVerticalStrut(6));
        JPanel act = new Ui.Row();
        takeBack = new Ui.Button("Take back", false, this::takeBack);
        hint = new Ui.Button("Hint", false, this::hint);
        resign = new Ui.Button("Resign", false, this::resign);
        analyse = new Ui.Button("Analyse", false, this::toggleAnalysis);
        act.add(takeBack); act.add(hint); act.add(analyse); act.add(resign);
        south.add(act);

        JPanel middle = new JPanel(new BorderLayout());
        middle.setBackground(Ui.PANEL);
        middle.add(info, BorderLayout.NORTH);
        middle.add(Ui.scroll(moveList), BorderLayout.CENTER);
        middle.add(south, BorderLayout.SOUTH);
        JPanel p = new JPanel(new BorderLayout(0, 8));
        p.setOpaque(false);
        p.add(top, BorderLayout.NORTH);
        p.add(middle, BorderLayout.CENTER);
        p.add(bottom, BorderLayout.SOUTH);
        return p;
    }

    private JPopupMenu menu() {
        JPopupMenu m = new JPopupMenu();
        item(m, "New game...", this::showSetup);
        m.addSeparator();
        item(m, "Save game (PGN)...", this::saveFile);
        item(m, "Open game (PGN)...", this::openFile);
        item(m, "Copy game (PGN)", () -> copy(pgn()));
        item(m, "Copy position (FEN)", () -> copy(boardAt(shown).toFEN()));
        item(m, "Paste game or position", this::paste);
        m.addSeparator();
        JMenu colours = new JMenu("Board colours");
        for (int i = 0; i < BoardView.THEME_NAMES.length; i++) {
            final int k = i;
            JMenuItem it = new JMenuItem(BoardView.THEME_NAMES[i]);
            it.addActionListener(e -> { board.setTheme(k); setPref("theme", k); });
            colours.add(it);
        }
        m.add(colours);
        item(m, Sounds.on ? "Sound off" : "Sound on", () -> { Sounds.on = !Sounds.on; setPref("sound", Sounds.on ? 1 : 0); });
        return m;
    }

    private static void item(JPopupMenu m, String text, Runnable r) {
        JMenuItem it = new JMenuItem(text);
        it.addActionListener(e -> r.run());
        m.add(it);
    }

    private void keys() {
        key("LEFT", () -> goTo(shown - 1));
        key("RIGHT", () -> goTo(shown + 1));
        key("HOME", () -> goTo(0));
        key("END", () -> goTo(game.totalPlies()));
        key("F", this::flip);
        key("H", this::hint);
        key("ctrl N", this::showSetup);
        key("ctrl Z", this::takeBack);
        key("ctrl C", () -> copy(pgn()));
        key("ctrl V", this::paste);
        key("ctrl S", this::saveFile);
        key("ctrl O", this::openFile);
    }
    private void key(String k, Runnable r) {
        getInputMap(WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(k), k);
        getActionMap().put(k, new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { r.run(); } });
    }

    // ------------------------------------------------------------------------
    //  Starting and ending games
    // ------------------------------------------------------------------------

    void showSetup() {
        backToGame.setVisible(game.totalPlies() > 0);
        cards.show(side, "setup");
    }

    private void startFromSetup() {
        int who = opponentPick.index(), colour = colourPick.index(), t = timePick.index();
        setPref("opponent", who); setPref("colour", colour); setPref("time", t);
        boolean white = colour == 0 || colour == 1 && Math.random() < 0.5;
        Level l = who < Level.values().length ? Level.values()[who] : null;
        start(l, white, TIME_VALUES[t][0] * 1000L, TIME_VALUES[t][1] * 1000L);
    }

    /** @param opponent null for two people at one board; @param baseMs 0 for no clock */
    void start(Level opponent, boolean white, long baseMs, long incMs) {
        cancelJob();
        game = new Game();
        mode = opponent == null ? Mode.FRIENDS : Mode.VERSUS;
        level = opponent;
        humanWhite = opponent == null || white;
        String bot = opponent == null ? "" : "JavaChess " + opponent.label;
        whiteName = opponent == null ? "White" : white ? "You" : bot;
        blackName = opponent == null ? "Black" : white ? bot : "You";
        clock[0] = clock[1] = baseMs > 0 ? baseMs : -1;
        incrementMs = incMs;
        board.setFlipped(!humanWhite);
        clearForNewPosition();
        cards.show(side, "game");
        show(0, false);
        if (engine != null && opponent != null) worker.submit(() -> engine.newGame());
        nextTurn();
    }

    private void clearForNewPosition() {
        result = null; reason = "";
        knownResult = null;
        review = null;
        analysing = false;
        liveEval = null;
        board.setArrows(new ArrayList<>());
        clockAt = System.nanoTime();
        if (clock[0] >= 0) ticker.start(); else ticker.stop();
    }

    private void rematch() {
        long base = TIME_VALUES[pref("time", 0)][0] * 1000L, inc = TIME_VALUES[pref("time", 0)][1] * 1000L;
        if (mode == Mode.VERSUS) start(level, !humanWhite, base, inc);
        else start(null, true, base, inc);
    }

    /** Turn this game (or a new one) into a free board where both sides can be moved. */
    void explore(Game g) {
        cancelJob();
        int at = shown;
        boolean same = g == null;
        if (g != null) { game = g; review = null; whiteName = "White"; blackName = "Black"; at = g.ply(); }
        mode = Mode.EXPLORE;
        knownResult = same ? result != null ? result : knownResult : null;
        result = null; reason = "";
        clock[0] = clock[1] = -1;
        ticker.stop();
        while (game.ply() > at) game.undo();
        while (game.ply() < at && game.canRedo()) game.redo();
        if (!same) liveEval = null;
        analysing = true;
        cards.show(side, "game");
        show(at, false);
    }

    void finish(String res, String why) {
        if (result != null) return;
        cancelJob();
        analysing = false;
        liveEval = null;
        board.setArrows(new ArrayList<>());
        result = res; reason = why;
        ticker.stop();
        Sounds.end();
        refresh();
    }

    private void resign() {
        if (mode != Mode.VERSUS || result != null) return;
        finish(humanWhite ? "0-1" : "1-0", "You resigned");
    }

    // ------------------------------------------------------------------------
    //  Moves
    // ------------------------------------------------------------------------

    private boolean humanToMove() {
        if (result != null || shown != game.ply()) return false;
        return mode != Mode.VERSUS || (game.getCurrentPlayer() == PieceColor.WHITE) == humanWhite;
    }

    @Override public boolean canPick(int sq) {
        if (!humanToMove() || reviewing) return false;
        Piece p = game.getBoard().getPiece(new Position(sq >> 3, sq & 7));
        return p != null && p.getColor() == game.getCurrentPlayer();
    }

    @Override public Set<Integer> targets(int sq) {
        Set<Integer> t = new HashSet<>();
        for (Move m : game.getLegalMovesFor(new Position(sq >> 3, sq & 7))) t.add(m.to.row * 8 + m.to.col);
        return t;
    }

    @Override public boolean promotes(int from, int to) {
        return game.getBoard().getPiece(new Position(from >> 3, from & 7)) instanceof Pawn && (to < 8 || to >= 56);
    }

    @Override public void clickedElsewhere() {
        // clicking the board while looking back at an earlier position returns to the game
        if (mode != Mode.EXPLORE && result == null && shown != game.ply()) goTo(game.ply());
    }

    @Override public void play(int from, int to, char promo) {
        if (!canPick(from)) return;
        for (Move m : game.getLegalMovesFor(new Position(from >> 3, from & 7)))
            if (m.to.row * 8 + m.to.col == to && (!m.isPromotion || m.promotion == promo)) { make(m); return; }
    }

    private void make(Move m) {
        boolean capture = m.capturedPiece != null || m.isEnPassant;
        int us = game.getCurrentPlayer() == PieceColor.WHITE ? 0 : 1;
        cancelJob();
        settleClock();
        if (result != null) return;                             // the flag fell just now
        boolean sameLine = game.canRedo() && game.getAllMoves().get(game.ply()).equals(m);
        if (sameLine) game.redo();                              // replaying the game's own move keeps the rest of it
        else {
            if (!game.makeMove(m)) return;
            review = null;
            knownResult = null;
        }
        if (clock[us] >= 0 && game.ply() > 2) clock[us] += incrementMs;
        if (game.isInCheck(game.getCurrentPlayer())) Sounds.check();
        else if (capture) Sounds.capture();
        else Sounds.move();
        show(game.ply(), true);
        nextTurn();
    }

    /** After any change of position: end the game, or let the engine move. */
    private void nextTurn() {
        if (result == null && game.isGameOver()) {
            if (mode == Mode.EXPLORE) return;
            finish(game.getPGNResult(), game.getResultString().replaceFirst("^(White|Black) wins by (.)", "By $2").replace("Draw by", "By"));
            return;
        }
        if (mode == Mode.VERSUS && result == null && !humanToMove() && shown == game.ply()) startThinking();
    }

    private void startThinking() {
        SearchBoard b = Engine.boardFromGame(game);
        Level lv = level;
        long left = clock[b.side];
        long max = left < 0 ? Long.MAX_VALUE : left / 25 + incrementMs * 7 / 10;
        thinking = true;
        startJob(id -> {
            long t0 = System.nanoTime();
            engine.setThreads(lv == Level.MAXIMUM ? Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 1)) : 1);
            int m = engine.chooseMove(b, lv, max, null);
            long rest = Math.min(350, max) - (System.nanoTime() - t0) / 1_000_000;
            if (rest > 0) try { Thread.sleep(rest); } catch (InterruptedException e) { return; }    // instant replies feel wrong
            onUi(id, () -> {
                thinking = false;
                Move mv = Engine.toMove(m, game.getAllLegalMoves(game.getCurrentPlayer()));
                if (shown != game.ply()) shown = game.ply();
                if (mv != null) make(mv);
            });
        });
        refresh();
    }

    /** Lost on time: taking a move back would only lose again at once. */
    private boolean flagged() { return clock[0] == 0 || clock[1] == 0; }

    private void takeBack() {
        if (reviewing || mode == Mode.EXPLORE || game.ply() == 0) return;
        if (mode == Mode.VERSUS && !humanWhite && game.ply() <= 1) return;       // only the engine has moved
        settleClock();                                          // the time already used stays used
        if (flagged()) return;
        cancelJob();
        result = null; reason = ""; review = null; analysing = false;
        game.undo();
        if (mode == Mode.VERSUS && (game.getCurrentPlayer() == PieceColor.WHITE) != humanWhite) game.undo();
        game.dropUndone();
        if (clock[0] >= 0) ticker.start();
        show(game.ply(), true);
        nextTurn();
    }

    void goTo(int ply) {
        ply = Math.max(0, Math.min(game.totalPlies(), ply));
        if (ply == shown || reviewing) return;
        boolean step = Math.abs(ply - shown) == 1;
        moveExplorerTo(ply);
        show(ply, step);
    }

    /** On the analysis board, looking at a position also means playing on from there. */
    private void moveExplorerTo(int ply) {
        if (mode != Mode.EXPLORE) return;
        while (game.ply() > ply) game.undo();
        while (game.ply() < ply) game.redo();
    }

    private void flip() {
        board.setFlipped(!board.isFlipped());
        refresh();
    }

    // ------------------------------------------------------------------------
    //  Clock
    // ------------------------------------------------------------------------

    private void settleClock() {
        long now = System.nanoTime(), used = (now - clockAt) / 1_000_000;
        clockAt = now;
        if (clock[0] < 0 || result != null || game.ply() < 2) return;            // both get a free first move
        int us = game.getCurrentPlayer() == PieceColor.WHITE ? 0 : 1;
        clock[us] -= used;
        if (clock[us] > 0) return;
        clock[us] = 0;
        SearchBoard b = Engine.boardFromGame(game);
        boolean bare = b.occ[us ^ 1] == b.bb[us == 0 ? 12 : 6];
        finish(bare ? "1/2-1/2" : us == 0 ? "0-1" : "1-0", bare ? "Time ran out, but a lone king cannot win" : "On time");
    }

    private void tick() {
        settleClock();
        updateBars();
    }

    // ------------------------------------------------------------------------
    //  Engine jobs
    // ------------------------------------------------------------------------

    private void cancelJob() {
        job++;
        thinking = reviewing = assisting = false;
        analyseSoon.stop();
        Engine e = engine;
        if (e != null) e.stop();
    }

    /**
     * Run on the engine thread. The order matters: the stop flag is cleared first
     * and the job number checked after, so a cancel at any moment is noticed.
     */
    private void startJob(IntConsumer body) {
        int id = job;
        worker.submit(() -> {
            engine.prepareForSearch();
            if (id != job) return;
            try { body.accept(id); }
            catch (Throwable t) {
                t.printStackTrace();
                onUi(id, () -> { thinking = reviewing = false; headline.setText("The engine had a problem"); detail.setText(t.toString()); });
            }
        });
    }

    private void onUi(int id, Runnable r) { SwingUtilities.invokeLater(() -> { if (id == job) r.run(); }); }

    private void hint() {
        if (mode != Mode.VERSUS || thinking || !humanToMove()) return;
        cancelJob();
        assisting = true;
        SearchBoard b = Engine.boardFromGame(game);
        startJob(id -> {
            Engine.Line[] l = engine.search(b, Engine.Limits.time(700), null);
            if (l.length > 0) onUi(id, () -> board.setArrows(Collections.singletonList(arrow(l[0].pv[0], 0x3C8F3C))));
        });
    }

    private static int[] arrow(int move, int rgb) { return new int[]{move & 63, (move >>> 6) & 63, rgb}; }

    String analysisLine() { return lines[0].getText(); }

    void toggleAnalysis() {
        if (mode == Mode.VERSUS && result == null || reviewing) return;
        analysing = !analysing;
        if (!analysing) { cancelJob(); liveEval = null; board.setArrows(new ArrayList<>()); }
        refresh();
        if (analysing) analyseSoon.restart();
    }

    private void runAnalysis() {
        if (!analysing) return;
        cancelJob();
        assisting = true;
        SearchBoard b = boardAt(shown);
        int first = game.getStartSide() == PieceColor.BLACK ? 1 : 0;
        int ply = shown + first + 2 * (game.getStartFullmove() - 1);
        if (b.genLegal(new int[256]) == 0) {
            boolean mate = b.inCheck(b.side);
            liveEval = !mate ? 0 : b.side == SearchBoard.WHITE ? -10_000 : 10_000;
            liveEvalText = mate ? "#" : "0.0";
            for (JLabel l : lines) l.setText(" ");
            lines[0].setText(mate ? "Checkmate" : "Stalemate");
            refresh();
            return;
        }
        Engine.Limits lim = new Engine.Limits();
        lim.infinite = true;
        lim.multiPv = 3;
        startJob(id -> {
            engine.setThreads(Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors() - 1)));
            engine.search(b, lim, found -> {
                String[] text = new String[3];
                for (int i = 0; i < 3; i++) {
                    text[i] = " ";
                    if (i >= found.length || found[i] == null) continue;
                    text[i] = scoreText(found[i], b.side) + "   " + San.line(b, found[i].pv, ply, 9);
                }
                Engine.Line best = found[0];
                int white = (best.isMate() ? (best.score > 0 ? 10_000 : -10_000) : best.score) * (b.side == 0 ? 1 : -1);
                onUi(id, () -> {
                    for (int i = 0; i < 3; i++) lines[i].setText(text[i]);
                    lines[0].setToolTipText("Depth " + best.depth);
                    liveEval = white;
                    liveEvalText = best.isMate() ? "#" + Math.abs(best.mateIn()) : barText(white);
                    evalBar.set(liveEval, liveEvalText, board.isFlipped());
                    if (best.depth >= 8) board.setArrows(Collections.singletonList(arrow(best.pv[0], 0x3C8F3C)));
                });
            });
        });
    }

    private static String barText(int cp) {
        double pawns = Math.abs(cp) / 100.0;
        return pawns >= 10 ? String.valueOf(Math.round(pawns)) : String.format(Locale.ROOT, "%.1f", pawns);
    }

    /** "+1.35" or "#4", always from White's side. */
    static String scoreText(Engine.Line l, int side) {
        int sign = side == SearchBoard.WHITE ? 1 : -1;
        if (l.isMate()) return (l.mateIn() * sign < 0 ? "-" : "") + "#" + Math.abs(l.mateIn());
        return String.format(Locale.ROOT, "%+.2f", l.score * sign / 100.0);
    }

    void startReview() {
        if (game.totalPlies() == 0 || reviewing) return;
        cancelJob();
        analysing = false;
        liveEval = null;
        board.setArrows(new ArrayList<>());
        reviewing = true;
        List<Move> played = game.getAllMoves();                // a copy: the engine thread never touches the live game
        String from = game.getStartFen();
        int n = played.size();
        refresh();
        startJob(id -> {
            engine.setThreads(1);
            Review r = Review.run(engine, from, played, 60_000,
                    done -> onUi(id, () -> detail.setText(100 * done / (n + 1) + "% done")), () -> id != job);
            onUi(id, () -> {
                reviewing = false;
                review = r;
                int at = shown == n ? 1 : shown;                // from the final position, go to the start
                moveExplorerTo(at);
                show(at, false);
            });
        });
    }

    // ------------------------------------------------------------------------
    //  Showing the current state
    // ------------------------------------------------------------------------

    /** The engine's board after that many half-moves of this game. */
    private SearchBoard boardAt(int ply) {
        SearchBoard b = game.getStartFen() == null ? SearchBoard.startpos() : SearchBoard.fromFEN(game.getStartFen());
        List<Move> all = game.getAllMoves();
        for (int i = 0; i < ply; i++) b.make(b.parseMove(CrossCheck.coord(all.get(i))));
        return b;
    }

    private void show(int ply, boolean animate) {
        if (assisting) cancelJob();                              // its arrows belong to the position we are leaving
        shown = ply;
        SearchBoard b = boardAt(ply);
        Move last = ply > 0 ? game.getAllMoves().get(ply - 1) : null;
        board.show(b.sq, last == null ? -1 : last.from.row * 8 + last.from.col, last == null ? -1 : last.to.row * 8 + last.to.col,
                b.inCheck(b.side) ? b.kingSq[b.side] : -1, animate);
        board.setArrows(new ArrayList<>());
        board.setBadge(-1, null);
        if (review != null && ply > 0) {
            Review.Judged j = review.moves[ply - 1];
            board.setBadge(last.to.row * 8 + last.to.col, j.grade);
            if (j.grade.ordinal() >= Review.Grade.INACCURACY.ordinal())
                board.setArrows(Collections.singletonList(new int[]{j.bestFrom, j.bestTo, 0x3C8F3C}));
        }
        if (analysing) { liveEval = null; analyseSoon.restart(); }
        refresh();
    }

    void refresh() {
        updateBars();
        moveList.update(game.getFullSAN(), shown, game.getStartSide() == PieceColor.BLACK ? 1 : 0, game.getStartFullmove(), review);
        String name = openingName();
        opening.setText(name == null ? " " : name);

        boolean over = result != null, versus = mode == Mode.VERSUS;
        String h = "", d = "";
        if (reviewing) { h = "Reviewing the game..."; d = "0% done"; }
        else if (review != null) {
            h = String.format(Locale.ROOT, "Accuracy: White %.0f%%, Black %.0f%%", review.accuracy[0], review.accuracy[1]);
            if (shown > 0) {
                Review.Judged j = review.moves[shown - 1];
                d = game.getFullSAN().get(shown - 1) + ": " + j.grade.label.toLowerCase()
                        + (j.grade.ordinal() >= Review.Grade.INACCURACY.ordinal() ? ". Best was " + j.best : "");
            } else d = "Click a move, or use the arrow keys";
        }
        else if (over) {
            h = result.equals("1/2-1/2") ? "Draw" : !versus ? (result.equals("1-0") ? "White won" : "Black won")
                    : result.equals("1-0") == humanWhite ? "You won!" : "You lost";
            d = reason;
        }
        else if (thinking) h = "Thinking...";
        else if (mode == Mode.EXPLORE) { h = "Analysis board"; d = "Move the pieces of either side"; }
        else h = versus ? "Your move" : game.getCurrentPlayer() == PieceColor.WHITE ? "White to move" : "Black to move";
        headline.setText(h);
        detail.setText(d.isEmpty() ? " " : d);

        endRow.setVisible(!reviewing && (over || mode == Mode.EXPLORE && game.totalPlies() > 0));
        reviewBtn.setVisible(review == null && game.totalPlies() > 0);
        explore.setVisible(over);
        rematch.setVisible(over);
        takeBack.setVisible(mode != Mode.EXPLORE);
        hint.setVisible(versus && !over);
        resign.setVisible(versus && !over);
        analyse.setVisible(!versus || over);
        analyse.setOn(analysing);
        takeBack.setEnabled(game.ply() > (versus && !humanWhite ? 1 : 0) && !reviewing && !flagged());
        hint.setEnabled(!thinking);
        graph.setVisible(review != null);
        graph.set(review, shown);
        linesPanel.setVisible(analysing);
        boolean bar = analysing || review != null;
        if (evalBar.isVisible() != bar) { evalBar.setVisible(bar); evalBar.getParent().revalidate(); evalBar.getParent().doLayout(); }
        if (analysing && liveEval != null) evalBar.set(liveEval, liveEvalText, board.isFlipped());
        else if (review != null) {
            int cp = review.white[shown];
            evalBar.set(cp, Math.abs(cp) >= 10_000 ? "#" : barText(cp), board.isFlipped());
        } else evalBar.set(null, "", board.isFlipped());
        repaint();
    }

    private String openingName() {
        Engine e = engine;
        if (e == null || game.getStartFen() != null) return null;
        String name = null;
        SearchBoard b = SearchBoard.startpos();
        List<Move> all = game.getAllMoves();
        for (int i = 0; i < shown && i < 40; i++) {
            b.make(b.parseMove(CrossCheck.coord(all.get(i))));
            String n = e.book.nameOf(b);
            if (n != null) name = n;
        }
        return name;
    }

    private void updateBars() {
        int[] count = new int[13];
        for (int s = 0; s < 64; s++) count[board.pieceOn(s)]++;
        int[] full = {8, 2, 2, 2, 1, 1}, val = {1, 3, 3, 5, 9, 0};
        int diff = 0;
        for (int k = 0; k < 5; k++) diff += val[k] * (count[k + 1] - count[k + 7]);
        for (Panels.PlayerBar p : new Panels.PlayerBar[]{top, bottom}) {
            boolean white = (p == bottom) != board.isFlipped();
            p.white = white;
            p.name = white ? whiteName : blackName;
            p.note = "";
            p.clockMs = clock[white ? 0 : 1];
            p.active = result == null && mode != Mode.EXPLORE && (game.getCurrentPlayer() == PieceColor.WHITE) == white;
            for (int k = 0; k < 6; k++) p.captured[k] = game.getStartFen() != null ? 0 : Math.max(0, full[k] - count[k + (white ? 7 : 1)]);
            p.lead = white ? diff : -diff;
            p.repaint();
        }
    }

    // ------------------------------------------------------------------------
    //  Files, clipboard, settings
    // ------------------------------------------------------------------------

    String pgn() {
        Game g = game;
        while (g.canRedo() && mode == Mode.EXPLORE) g.redo();
        String res = result != null ? result : g.getPGNResult();
        if (res.equals("*") && knownResult != null) res = knownResult;
        String text = Pgn.write(g, whiteName, blackName, res);
        if (mode == Mode.EXPLORE) while (g.ply() > shown) g.undo();
        return text;
    }

    /** Load PGN or FEN text; false (with a message) if it is neither. */
    boolean load(String text) {
        text = text.trim();
        try {
            if (text.matches("(?s)[1-8pnbrqkPNBRQK]+(/[1-8pnbrqkPNBRQK]+){7}.*")) { explore(new Game(text)); return true; }
            Pgn.Loaded l = Pgn.read(text);
            if (l.game.totalPlies() == 0 && l.game.getStartFen() == null) throw new IllegalArgumentException("No moves found");
            explore(l.game);
            knownResult = l.result;
            whiteName = l.tags.getOrDefault("White", "White");
            blackName = l.tags.getOrDefault("Black", "Black");
            goTo(0);
            refresh();
            return true;
        } catch (IllegalArgumentException e) {
            message("This is not a chess game or position I can read.\n" + e.getMessage());
            return false;
        }
    }

    private void copy(String s) { Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(s), null); }

    private void paste() {
        try { load((String) Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor)); }
        catch (Exception e) { message("There is no text to paste."); }
    }

    private void saveFile() {
        JFileChooser fc = new JFileChooser();
        fc.setSelectedFile(new File("game.pgn"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File f = fc.getSelectedFile();
        if (!f.getName().contains(".")) f = new File(f.getPath() + ".pgn");
        if (f.exists() && JOptionPane.showConfirmDialog(this, f.getName() + " already exists. Replace it?", "Save game",
                JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        try { Files.write(f.toPath(), pgn().getBytes(StandardCharsets.UTF_8)); }
        catch (Exception e) { message("Could not save: " + e.getMessage()); }
    }

    private void openFile() {
        JFileChooser fc = new JFileChooser();
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try { load(new String(Files.readAllBytes(fc.getSelectedFile().toPath()), StandardCharsets.UTF_8)); }
        catch (Exception e) { message("Could not open the file: " + e.getMessage()); }
    }

    private void message(String s) {
        if (GraphicsEnvironment.isHeadless()) System.out.println("[message] " + s);
        else JOptionPane.showMessageDialog(this, s, "JavaChess", JOptionPane.INFORMATION_MESSAGE);
    }

    private static Preferences preferences() {
        if (Boolean.getBoolean("chess.test")) return null;       // tests must not touch the player's settings
        try { return Preferences.userRoot().node("javachess"); } catch (Throwable t) { return null; }
    }
    private int pref(String k, int def) { return prefs == null ? def : prefs.getInt(k, def); }
    private void setPref(String k, int v) { if (prefs != null) prefs.putInt(k, v); }
}
