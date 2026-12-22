import java.util.Arrays;

/**
 * One search thread: iterative deepening alpha-beta (principal variation
 * search) on its own copy of the board. Threads cooperate only through the
 * shared HashTable ("lazy SMP"). Thread 0 also watches the clock and reports.
 */
final class Searcher implements Runnable {

    static final int MATE = 32_000, MATE_BOUND = MATE - 1_000, INF = 32_100;
    static final int MAX_PLY = 120;

    private static final int EMPTY = SearchBoard.EMPTY;
    private static final int[][] LMR = new int[64][64];
    static {
        for (int d = 1; d < 64; d++)
            for (int m = 1; m < 64; m++) LMR[d][m] = (int) (0.8 + Math.log(d) * Math.log(m) / 2.25);
    }

    final Engine engine;
    final int id;
    SearchBoard b;
    private final HashTable tt;
    private final Eval eval = new Eval();

    long nodes;
    private int selDepth, rootPly;
    private boolean stop;

    private final int[][] moves = new int[MAX_PLY + 4][256], scores = new int[MAX_PLY + 4][256];
    private final int[][] tried = new int[MAX_PLY + 4][64], triedCaps = new int[MAX_PLY + 4][32];
    private final int[][] killers = new int[MAX_PLY + 4][2];
    private final int[] evals = new int[MAX_PLY + 4];
    private final int[] played = new int[MAX_PLY + 4];           // piece*64+to at each ply, 0 for a null move
    private final int[][] pv = new int[MAX_PLY + 4][MAX_PLY + 4];
    private final int[] pvLen = new int[MAX_PLY + 4];

    private final int[][] quietHist = new int[2][4096];
    private final int[] counter = new int[13 * 64];
    private final short[][] contHist = new short[13 * 64][13 * 64];
    private final int[][] capHist = new int[13 * 64][13];
    private final int[][] pawnCorr = new int[2][1 << 14];        // learned eval error by pawn structure

    // results of the last completed iteration
    int bestMove, bestScore, depthDone;
    int[] bestPv = new int[0];
    private int[] excluded = new int[0];                          // root moves skipped (MultiPV)

    Searcher(Engine engine, HashTable tt, int id) { this.engine = engine; this.tt = tt; this.id = id; }

    void clearHistory() {
        for (int[] h : quietHist) Arrays.fill(h, 0);
        for (short[] h : contHist) Arrays.fill(h, (short) 0);
        for (int[] h : capHist) Arrays.fill(h, 0);
        for (int[] h : pawnCorr) Arrays.fill(h, 0);
        Arrays.fill(counter, 0);
    }

    void prepare(SearchBoard board) {
        b = board;
        nodes = 0;
        stop = false;
        bestMove = 0; bestScore = 0; depthDone = 0;
        bestPv = new int[0];
        excluded = new int[0];
        for (int[] k : killers) k[0] = k[1] = 0;
        for (int[] h : quietHist) for (int i = 0; i < h.length; i++) h[i] /= 2;
    }

    // ------------------------------------------------------------------------
    //  Iterative deepening
    // ------------------------------------------------------------------------

    @Override public void run() {
        int[] root = new int[256];
        int nRoot = b.genLegal(root);
        if (nRoot == 0) return;
        bestMove = root[0];
        int[] base = new int[0];                                 // moves the caller does not want searched
        if (engine.searchMoves != null) {
            int allowed = 0;
            for (int i = 0; i < nRoot; i++) {
                boolean ok = false;
                for (int m : engine.searchMoves) ok |= m == root[i];
                if (ok) { if (allowed++ == 0) bestMove = root[i]; }
                else { base = Arrays.copyOf(base, base.length + 1); base[base.length - 1] = root[i]; }
            }
            if (allowed == 0) base = new int[0]; else nRoot = allowed;
        }
        int lines = id == 0 ? Math.min(engine.multiPv, nRoot) : 1;
        int[] prevScore = new int[lines];
        int stable = 0;

        for (int depth = 1; depth <= engine.depthLimit && depth < MAX_PLY - 8; depth++) {
            if (id != 0 && depth > 3 && (depth + id) % 3 == 0) continue;     // spread helpers over depths
            int before = bestMove, scoreBefore = bestScore;
            Engine.Line[] out = new Engine.Line[lines];
            excluded = base;
            for (int line = 0; line < lines; line++) {
                int s = aspiration(depth, prevScore[line]);
                if (stop && pvLen[0] == 0) break;
                if (stop && (line > 0 || depth == 1 && depthDone > 0)) break;
                // a stopped iteration still counts if it finished at least its first move
                prevScore[line] = s;
                int[] p = Arrays.copyOf(pv[0], pvLen[0]);
                out[line] = new Engine.Line(p, s, depth, selDepth);
                if (line == 0) { bestMove = p[0]; bestScore = s; bestPv = p; }
                excluded = Arrays.copyOf(excluded, excluded.length + 1);
                excluded[excluded.length - 1] = p[0];
                if (stop) break;
            }
            if (stop) break;
            depthDone = depth;
            if (lines > 1) {                                   // a later line can turn out better than the first
                Arrays.sort(out, (x, y) -> Integer.compare(y.score, x.score));
                for (int k = 0; k < lines; k++) prevScore[k] = out[k].score;
                bestMove = out[0].pv[0]; bestScore = out[0].score; bestPv = out[0].pv;
            }
            if (id == 0) {
                engine.report(out);
                stable = bestMove == before ? stable + 1 : 0;
                if (engine.enoughTime(stable, scoreBefore - bestScore, depth)) break;
                if (engine.stopOnMate && MATE - Math.abs(bestScore) <= depth) break;     // the mate is proven
                if (nRoot == 1 && engine.isTimed() && depth >= 4) break;
            }
        }
    }

    private int aspiration(int depth, int guess) {
        selDepth = 0;
        rootPly = b.plies();
        if (depth < 5) return search(-INF, INF, depth, 0, false, 0);
        int window = 14;
        int alpha = Math.max(-INF, guess - window), beta = Math.min(INF, guess + window);
        int d = depth;
        while (true) {
            int s = search(alpha, beta, d, 0, false, 0);
            if (stop) return pvLen[0] > 0 ? Math.max(s, alpha) : s;
            if (s <= alpha)     { beta = (alpha + beta) / 2; alpha = Math.max(-INF, s - window); d = depth; }
            else if (s >= beta) { beta = Math.min(INF, s + window); d = Math.max(1, Math.max(d - 1, depth - 3)); }
            else return s;
            window += window;
            if (window > 500) { alpha = -INF; beta = INF; }
        }
    }

    // ------------------------------------------------------------------------
    //  Main search
    // ------------------------------------------------------------------------

    private boolean timeUp() {
        if (stop) return true;
        if ((nodes & 255) == 0 && engine.shouldStop(this)) stop = true;
        return stop;
    }

    private int search(int alpha, int beta, int depth, int ply, boolean cutNode, int skip) {
        pvLen[ply] = 0;
        boolean inCheck = b.inCheck(b.side);
        if (inCheck) depth++;
        if (depth <= 0) return quiesce(alpha, beta, ply);
        nodes++;
        if (timeUp()) return 0;

        boolean root = ply == 0, pvNode = beta - alpha > 1;
        if (!root) {
            if (b.halfmove >= 100 && (!inCheck || hasLegalMove(ply))) return 0;   // mate beats the 50-move rule
            if (b.isDrawnByRepetition(ply) || b.insufficientMaterial()) return 0;
            if (ply >= MAX_PLY) return inCheck ? 0 : evaluate();
            alpha = Math.max(alpha, -MATE + ply);
            beta = Math.min(beta, MATE - ply - 1);
            if (alpha >= beta) return alpha;
        }

        // ---- transposition table
        long key = b.hash;
        long entry = skip != 0 ? 0 : tt.probe(key);
        int ttMove = 0, ttScore = 0, ttDepth = 0, ttBound = HashTable.NONE;
        if (entry != 0) {
            ttMove = HashTable.move(entry);
            ttScore = fromTT(HashTable.score(entry), ply);
            ttDepth = HashTable.depth(entry);
            ttBound = HashTable.bound(entry);
            if (!pvNode && ttDepth >= depth && b.halfmove < 90
                    && (ttBound == HashTable.EXACT || ttBound == HashTable.LOWER && ttScore >= beta
                        || ttBound == HashTable.UPPER && ttScore <= alpha)) return ttScore;
        }
        if (root && excluded.length > 0) ttMove = 0;

        // ---- static evaluation
        int raw = HashTable.NO_EVAL, ev = -INF;
        if (!inCheck) {
            if (skip != 0) ev = evals[ply];
            else {
                raw = entry != 0 ? HashTable.eval(entry) : HashTable.NO_EVAL;
                if (raw == HashTable.NO_EVAL) raw = evaluate();
                ev = corrected(raw);
                evals[ply] = ev;
                if (entry != 0 && Math.abs(ttScore) < MATE_BOUND
                        && (ttBound == HashTable.EXACT || ttBound == (ttScore > ev ? HashTable.LOWER : HashTable.UPPER)))
                    ev = ttScore;
            }
        } else evals[ply] = -INF;
        boolean improving = !inCheck && ply >= 2 && evals[ply - 2] != -INF && evals[ply] > evals[ply - 2];

        // ---- whole-node pruning
        if (!pvNode && !inCheck && skip == 0 && Math.abs(beta) < MATE_BOUND) {
            if (depth <= 8 && ev - 80 * (depth - (improving ? 1 : 0)) >= beta) return (ev + beta) / 2;
            if (depth <= 3 && ev + 260 * depth < alpha) {
                int s = quiesce(alpha, beta, ply);
                if (s <= alpha) return s;
            }
            if (depth >= 3 && ev >= beta && played[ply] != 0 && hasPieces(b.side)) {
                int r = 3 + depth / 3 + Math.min(3, (ev - beta) / 180);
                played[ply + 1] = 0;
                b.makeNull();
                int s = -search(-beta, -beta + 1, depth - r, ply + 1, !cutNode, 0);
                b.unmakeNull();
                if (stop) return 0;
                if (s >= beta) return s >= MATE_BOUND ? beta : s;
            }
        }
        if (depth >= 4 && ttMove == 0 && (pvNode || cutNode) && skip == 0) depth--;      // no idea where to look yet

        // ---- moves
        int[] buf = moves[ply], sc = scores[ply];
        killers[ply + 1][0] = killers[ply + 1][1] = 0;
        boolean haveTT = ttMove != 0 && b.isPseudoLegal(ttMove);
        // stages: hash move, good captures, quiet moves, losing captures
        int n = -1, i = haveTT ? -1 : 0;
        if (!haveTT) ttMove = 0;
        boolean quietsReady = false;

        int best = -INF, bestMv = 0, origAlpha = alpha, legal = 0, nTried = 0, nCaps = 0;
        boolean skipQuiets = false;
        int us = b.side;

        while (true) {
            int m;
            if (i < 0) { m = ttMove; i = 0; }
            else {
                if (n < 0) { n = b.genCaptures(buf); order(buf, sc, 0, n, ply); }
                m = i < n ? pick(buf, sc, i, n) : 0;
                if (!quietsReady && (m == 0 || sc[i] < GOOD)) {
                    quietsReady = true;
                    if (!skipQuiets) {
                        int from = n;
                        n = b.genQuiets(buf, n);
                        order(buf, sc, from, n, ply);
                        continue;
                    }
                }
                if (m == 0) break;
                if (sc[i] >= GOOD && !b.seeAtLeast(m, -20)) { sc[i] -= 3 * GOOD; continue; }   // loses material: try it last
                i++;
                if (haveTT && m == ttMove) continue;
            }
            try_move: {
                if (m == skip && skip != 0) break try_move;
                if (root && isExcluded(m)) break try_move;
                int f = m & 63, t = (m >>> 6) & 63, piece = b.sq[f];
                boolean capture = b.sq[t] != EMPTY || (m & SearchBoard.F_EP) != 0;
                boolean quiet = !capture && (m >>> 12 & 15) == 0;
                if (quiet && skipQuiets) break try_move;
                int hist = quiet ? quietScore(m, piece, t, ply) : 0;

                // ---- skip moves that are very unlikely to matter
                if (!root && best > -MATE_BOUND && legal > 0 && hasPieces(us)) {
                    int red = Math.max(0, depth - LMR[Math.min(63, depth)][Math.min(63, legal + 1)]);
                    if (quiet) {
                        if (depth <= 8 && legal >= (3 + depth * depth) / (improving ? 1 : 2)) { skipQuiets = true; break try_move; }
                        if (!inCheck && red <= 8 && ev + 90 + 85 * red <= alpha) { skipQuiets = true; break try_move; }
                        if (depth <= 4 && hist < -3500 * depth) break try_move;
                        if (red <= 8 && !b.seeAtLeast(m, -25 * red * red)) break try_move;
                    } else if (depth <= 7 && !b.seeAtLeast(m, -95 * depth)) break try_move;
                }

                // ---- singular extension: is the hash move the only good one?
                int ext = 0;
                if (!root && depth >= 8 && m == ttMove && skip == 0 && ttDepth >= depth - 3
                        && (ttBound & HashTable.LOWER) != 0 && Math.abs(ttScore) < MATE_BOUND && ply < 2 * depthDone + 10) {
                    int sBeta = ttScore - 2 * depth;
                    int s = search(sBeta - 1, sBeta, (depth - 1) / 2 - (inCheck ? 1 : 0), ply, cutNode, m);
                    pvLen[ply] = 0;
                    if (stop) return 0;
                    if (s < sBeta) ext = !pvNode && s < sBeta - 20 ? 2 : 1;
                    else if (sBeta >= beta) return sBeta;
                    else if (ttScore >= beta) ext = -1;
                    if (inCheck && ext > 0) ext = 0;               // already extended for the check
                }

                b.make(m);
                if (b.inCheck(us)) { b.unmake(); break try_move; }
                legal++;
                played[ply + 1] = piece * 64 + t;
                int nd = depth - 1 + ext;
                int s = 0;
                boolean full = true;

                if (depth >= 2 && legal > (root ? 2 : 1)) {
                    int r = LMR[Math.min(63, depth)][Math.min(63, legal)];
                    if (quiet) {
                        if (m == killers[ply][0] || m == killers[ply][1]) r--;
                        r -= Math.max(-2, Math.min(2, hist / 7000));
                    } else r = b.sq[t] != EMPTY ? r / 2 : r;
                    if (cutNode) r++;
                    if (!improving) r++;
                    if (pvNode) r--;
                    if (b.inCheck(b.side)) r--;
                    int d = Math.max(1, Math.min(nd, nd - r));
                    s = -search(-alpha - 1, -alpha, d, ply + 1, true, 0);
                    full = s > alpha && d < nd;
                    if (full) s = -search(-alpha - 1, -alpha, nd, ply + 1, !cutNode, 0);
                } else if (!pvNode || legal > 1) {
                    s = -search(-alpha - 1, -alpha, nd, ply + 1, !cutNode, 0);
                }
                if (pvNode && (legal == 1 || s > alpha)) s = -search(-beta, -alpha, nd, ply + 1, false, 0);
                b.unmake();
                if (stop) return best > -INF ? best : 0;

                if (s > best) {
                    best = s;
                    if (s > alpha) {
                        bestMv = m;
                        if (pvNode) {
                            pv[ply][0] = m;
                            System.arraycopy(pv[ply + 1], 0, pv[ply], 1, pvLen[ply + 1]);
                            pvLen[ply] = pvLen[ply + 1] + 1;
                        }
                        if (s >= beta) {
                            reward(m, piece, t, quiet, depth, ply, nTried, nCaps);
                            break;
                        }
                        alpha = s;
                    }
                }
                if (quiet) { if (nTried < 64) tried[ply][nTried++] = m; }
                else if (nCaps < 32) triedCaps[ply][nCaps++] = m;
            }
        }

        if (legal == 0) {
            if (skip != 0 || root) return alpha;
            // every move may have been skipped as an "excluded" one, never as a pruned one:
            // pruning only starts once a legal move has been searched
            return inCheck ? -MATE + ply : 0;
        }

        if (skip == 0 && !(root && excluded.length > 0)) {
            int bound = best >= beta ? HashTable.LOWER : best > origAlpha ? HashTable.EXACT : HashTable.UPPER;
            tt.store(key, bestMv, toTT(best, ply), depth, bound, raw);
            if (!inCheck && (bestMv == 0 || b.sq[(bestMv >>> 6) & 63] == EMPTY) && Math.abs(best) < MATE_BOUND
                    && !(bound == HashTable.LOWER && best <= evals[ply]) && !(bound == HashTable.UPPER && best >= evals[ply]))
                learnCorrection(best - raw, depth);
        }
        return best;
    }

    // ------------------------------------------------------------------------
    //  Quiescence: only captures (or every evasion when in check)
    // ------------------------------------------------------------------------

    private int quiesce(int alpha, int beta, int ply) {
        pvLen[ply] = 0;
        nodes++;
        if (timeUp()) return 0;
        if (ply > selDepth) selDepth = ply;
        if (b.halfmove >= 100 && (!b.inCheck(b.side) || hasLegalMove(ply))) return 0;
        if (b.isDrawnByRepetition(ply) || b.insufficientMaterial()) return 0;
        boolean inCheck = b.inCheck(b.side);
        if (ply >= MAX_PLY) return inCheck ? 0 : evaluate();

        long entry = tt.probe(b.hash);
        int ttMove = 0;
        if (entry != 0) {
            int s = fromTT(HashTable.score(entry), ply), bd = HashTable.bound(entry);
            if (beta - alpha == 1 && (bd == HashTable.EXACT || bd == HashTable.LOWER && s >= beta
                    || bd == HashTable.UPPER && s <= alpha)) return s;
            ttMove = HashTable.move(entry);
        }

        int best = -INF, raw = HashTable.NO_EVAL, stand = -INF, origAlpha = alpha;
        int[] buf = moves[ply], sc = scores[ply];
        int n;
        if (inCheck) n = b.genMoves(buf);
        else {
            raw = entry != 0 ? HashTable.eval(entry) : HashTable.NO_EVAL;
            if (raw == HashTable.NO_EVAL) raw = evaluate();
            best = stand = corrected(raw);
            if (best >= beta) return best;
            if (best > alpha) alpha = best;
            n = b.genCaptures(buf);
        }
        order(buf, sc, 0, n, ply);
        if (ttMove != 0) for (int i = 0; i < n; i++) if (buf[i] == ttMove) sc[i] = Integer.MAX_VALUE;

        int legal = 0, bestMv = 0, us = b.side;
        for (int i = 0; i < n; i++) {
            int m = pick(buf, sc, i, n);
            int t = (m >>> 6) & 63;
            if (best > -MATE_BOUND) {
                if (inCheck) {
                    if (legal > 0 && b.sq[t] == EMPTY && (m >>> 12) == 0) continue;   // one quiet evasion is enough
                } else {
                    int pr = (m >>> 12) & 15;
                    if (pr != 0 && pr != SearchBoard.WQ && pr != SearchBoard.BQ) continue;
                    if (pr == 0 && stand + SearchBoard.SEE_VAL[b.sq[t]] + 160 <= alpha) continue;
                }
                if (!b.seeAtLeast(m, 0)) continue;
            }
            int piece = b.sq[m & 63];
            b.make(m);
            if (b.inCheck(us)) { b.unmake(); continue; }
            legal++;
            played[ply + 1] = piece * 64 + t;
            int s = -quiesce(-beta, -alpha, ply + 1);
            b.unmake();
            if (stop) return 0;
            if (s > best) {
                best = s;
                if (s > alpha) {
                    bestMv = m;
                    alpha = s;
                    if (s >= beta) break;
                }
            }
        }
        if (inCheck && legal == 0) return -MATE + ply;
        tt.store(b.hash, bestMv, toTT(best, ply), 0,
                best >= beta ? HashTable.LOWER : best > origAlpha ? HashTable.EXACT : HashTable.UPPER, raw);
        return best;
    }

    // ------------------------------------------------------------------------
    //  Evaluation with learned correction
    // ------------------------------------------------------------------------

    private int evaluate() { return Math.max(-8000, Math.min(8000, eval.evaluate(b))); }

    private int corrected(int raw) {
        return raw + pawnCorr[b.side][(int) (b.pawnHash >>> 50)] / 256;
    }

    private void learnCorrection(int error, int depth) {
        int i = (int) (b.pawnHash >>> 50), w = Math.min(16, depth + 1);
        int target = Math.max(-64, Math.min(64, error)) * 256;
        int[] h = pawnCorr[b.side];
        h[i] += (target - h[i]) * w / 256;
    }

    // ------------------------------------------------------------------------
    //  Move ordering
    // ------------------------------------------------------------------------

    private int quietScore(int m, int piece, int t, int ply) {
        int pt = piece * 64 + t;
        int s = quietHist[b.side][m & 4095];
        if (played[ply] != 0) s += contHist[played[ply]][pt];
        if (ply > 0 && played[ply - 1] != 0) s += contHist[played[ply - 1]][pt];
        return s;
    }

    /** Captures and promotions score above GOOD, killers just below it, other quiets by history. */
    private static final int GOOD = 5_000_000;

    private void order(int[] buf, int[] sc, int from, int n, int ply) {
        int k0 = killers[ply][0], k1 = killers[ply][1], cm = counter[played[ply]];
        for (int i = from; i < n; i++) {
            int m = buf[i], t = (m >>> 6) & 63, victim = b.sq[t], pr = (m >>> 12) & 15, piece = b.sq[m & 63];
            if (victim != EMPTY || (m & SearchBoard.F_EP) != 0 || pr != 0) {
                int v = (m & SearchBoard.F_EP) != 0 ? 1 : victim;
                int s = SearchBoard.SEE_VAL[v] * 16 + capHist[piece * 64 + t][victim] / 8;
                if (pr != 0) s += (pr == SearchBoard.WQ || pr == SearchBoard.BQ) ? 15_000 : -30_000;
                sc[i] = s + 2 * GOOD - 1_000_000;
            }
            else if (m == k0) sc[i] = 4_000_002;
            else if (m == k1) sc[i] = 4_000_001;
            else if (m == cm) sc[i] = 4_000_000;
            else sc[i] = quietScore(m, piece, t, ply);
        }
    }

    private static int pick(int[] buf, int[] sc, int i, int n) {
        int bi = i, bs = sc[i];
        for (int j = i + 1; j < n; j++) if (sc[j] > bs) { bs = sc[j]; bi = j; }
        int m = buf[bi];
        buf[bi] = buf[i]; sc[bi] = sc[i];
        buf[i] = m; sc[i] = bs;
        return m;
    }

    /** The move refuted the position: remember it, and mark down those tried before it. */
    private void reward(int m, int piece, int t, boolean quiet, int depth, int ply, int nTried, int nCaps) {
        int bonus = Math.min(1800, 16 * depth * depth + 120 * depth);
        if (quiet) {
            if (killers[ply][0] != m) { killers[ply][1] = killers[ply][0]; killers[ply][0] = m; }
            if (played[ply] != 0) counter[played[ply]] = m;
            quietBonus(m, piece, t, ply, bonus);
            for (int i = 0; i < nTried; i++) {
                int q = tried[ply][i];
                quietBonus(q, b.sq[q & 63], (q >>> 6) & 63, ply, -bonus);
            }
        } else capBonus(m, bonus);
        for (int i = 0; i < nCaps; i++) capBonus(triedCaps[ply][i], -bonus);
    }

    private void quietBonus(int m, int piece, int t, int ply, int bonus) {
        int[] h = quietHist[b.side];
        int i = m & 4095, pt = piece * 64 + t;
        h[i] += bonus - h[i] * Math.abs(bonus) / 16384;
        for (int back = 0; back < 2 && ply - back >= 0; back++) {
            int p = played[ply - back];
            if (p == 0) continue;
            short[] c = contHist[p];
            c[pt] += bonus - c[pt] * Math.abs(bonus) / 16384;
        }
    }

    private void capBonus(int m, int bonus) {
        int t = (m >>> 6) & 63;
        int[] h = capHist[b.sq[m & 63] * 64 + t];
        int v = b.sq[t];
        h[v] += bonus - h[v] * Math.abs(bonus) / 16384;
    }

    // ------------------------------------------------------------------------
    //  Small helpers
    // ------------------------------------------------------------------------

    private boolean isExcluded(int m) {
        for (int e : excluded) if (e == m) return true;
        return false;
    }

    private boolean hasPieces(int side) {
        int o = side == SearchBoard.WHITE ? 0 : 6;
        return (b.bb[2 + o] | b.bb[3 + o] | b.bb[4 + o] | b.bb[5 + o]) != 0;
    }

    private boolean hasLegalMove(int ply) {
        int[] buf = moves[ply];
        int n = b.genMoves(buf), us = b.side;
        for (int i = 0; i < n; i++) {
            b.make(buf[i]);
            boolean ok = !b.inCheck(us);
            b.unmake();
            if (ok) return true;
        }
        return false;
    }

    private static int toTT(int s, int ply)   { return s > MATE_BOUND ? s + ply : s < -MATE_BOUND ? s - ply : s; }
    private static int fromTT(int s, int ply) { return s > MATE_BOUND ? s - ply : s < -MATE_BOUND ? s + ply : s; }
}
