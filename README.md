# JavaChess

JavaChess is a chess game with its own engine, written in Java. It runs as a desktop app and in the browser, where the same Java code is compiled to WebAssembly. You can play the engine at six levels, a friend on the same device, or a friend online by sending them a link.

Play in your browser: https://archie0099.github.io/JavaChess/

![JavaChess demo](docs/demo.gif)

## Features

- **Opponents:** six engine levels from Beginner to Maximum, two players on one device, or an online game through an invite link.
- **Game review:** grades every move by how much it lowered your winning chances, marks inaccuracies, mistakes and blunders, and shows the better move.
- **Analysis:** an evaluation bar, the three best lines, and a free board where you can try your own ideas.
- **During a game:** clocks with increment, custom times that can differ for the two sides, premoves, hints, take back, the name of the opening, and draw offers and rematches online.
- **Files:** save and open games as PGN, copy and paste positions as FEN.
- **Full rules:** castling, en passant, promotion, the 50-move rule, threefold repetition, and insufficient material.
- **UCI:** the engine also runs inside Arena, CuteChess, and other chess programs.

## Getting started

In the browser there is nothing to install. The page works on phones and computers, and the engine runs on your own device.

For the desktop app you need a JDK, version 11 or newer. On Windows, run `build.bat` once and then open `Play JavaChess.bat`. On other systems:

```
mkdir build
javac -encoding UTF-8 -d build src/*.java
cp src/openings.txt src/book.txt build/
java -cp build ChessGUI
```

To use the engine in a chess program on Windows, add `JavaChess-UCI.bat` as a UCI engine. Elsewhere, run `java -cp build UCI`.

## How it works

The engine stores the board as 64-bit masks, one per kind of piece, and looks up sliding moves in precomputed tables. It searches with principal variation search and iterative deepening, and uses a transposition table, null-move pruning, late-move reductions, singular extensions, static exchange evaluation, and several history tables to spend its time on the moves that matter. The evaluation is written by hand: piece placement, pawn structure, mobility, king safety, threats, and endgame knowledge.

The opening book was built by the engine itself. It judged about 7,800 positions from named openings and kept the moves that hold up.

The rules exist twice: once as plain objects for the desktop window, and once as the engine's fast board. A test plays random games on both at the same time and compares every legal move, check, draw, and position.

The browser version compiles the engine with TeaVM. It runs in a background worker, so the page stays responsive while the engine thinks. Browsers without the needed WebAssembly support get a plain JavaScript build, which plays weaker.

Online games go through a small server on Cloudflare Workers that passes moves between the two players and keeps the clocks. Both browsers check every move themselves. The same server also runs as a plain Node program, which the tests use.

## Layout

- `src/` holds the Java source, the opening files, and the Java tests.
- `web/` holds the browser version: the page (`site/`), the Java entry point (`java/`), the server for online games (`relay/`), and the build and test scripts.
- `docs/` holds the built page that GitHub Pages serves, and the demo GIF.

## Tests

`run-tests.bat` runs all the Java tests. One at a time, from the `build` folder:

```
java Perft                # move generation against published totals
java CrossCheck 60        # both rule engines agree on random games
java SANTest              # move notation
java EngineTest all       # rules, basic mates, tactics, UCI behaviour
java GuiTest              # the desktop window, with simulated clicks
java EngineMatch          # plays two UCI engines against each other
```

The browser version is built with `node web/build.mjs` and tested in a real browser with `node web/test.mjs play`, and likewise `features`, `phone`, `online`, `premove`, and `trouble` (lost connections, cheating clients, old browsers). These need Playwright. The server for online games has its own test: `npm test` in `web/relay`.

## Credits

Pieces by Colin M. L. Burnett, CC BY-SA 3.0. Opening names from the Lichess chess-openings list, CC0. Piece-square values from PeSTO by Ronald Friederich. The browser build uses TeaVM, Apache License 2.0.
