/**
 * Hand-written static evaluation, in centipawns.
 *
 * Every term has a middlegame and an endgame value packed into one int (see S);
 * the two are blended by how much material is left. Material and piece-square
 * scores are kept up to date by SearchBoard, so only the "understanding" terms
 * (pawns, mobility, king safety, threats, endgames) are worked out here.
 *
 * One instance per search thread: it owns a small pawn-structure cache.
 */
final class Eval {

    private static final int WHITE = SearchBoard.WHITE, BLACK = SearchBoard.BLACK;

    static int S(int mg, int eg) { return (eg << 16) + mg; }
    static int mg(int s) { return (short) s; }
    static int eg(int s) { return (s + 0x8000) >> 16; }

    // ---- material + piece-square tables (the public "PeSTO" values) --------
    private static final int[] MG_VAL = {82, 337, 365, 477, 1025, 0};
    private static final int[] EG_VAL = {94, 281, 297, 512, 936, 0};

    private static final int[][] MG = {
        {0,0,0,0,0,0,0,0, 98,134,61,95,68,126,34,-11, -6,7,26,31,65,56,25,-20, -14,13,6,21,23,12,17,-23,
         -27,-2,-5,12,17,6,10,-25, -26,-4,-4,-10,3,3,33,-12, -35,-1,-20,-23,-15,24,38,-22, 0,0,0,0,0,0,0,0},
        {-167,-89,-34,-49,61,-97,-15,-107, -73,-41,72,36,23,62,7,-17, -47,60,37,65,84,129,73,44, -9,17,19,53,37,69,18,22,
         -13,4,16,13,28,19,21,-8, -23,-9,12,10,19,17,25,-16, -29,-53,-12,-3,-1,18,-14,-19, -105,-21,-58,-33,-17,-28,-19,-23},
        {-29,4,-82,-37,-25,-42,7,-8, -26,16,-18,-13,30,59,18,-47, -16,37,43,40,35,50,37,-2, -4,5,19,50,37,37,7,-2,
         -6,13,13,26,34,12,10,4, 0,15,15,15,14,27,18,10, 4,15,16,0,7,21,33,1, -33,-3,-14,-21,-13,-12,-39,-21},
        {32,42,32,51,63,9,31,43, 27,32,58,62,80,67,26,44, -5,19,26,36,17,45,61,16, -24,-11,7,26,24,35,-8,-20,
         -36,-26,-12,-1,9,-7,6,-23, -45,-25,-16,-17,3,0,-5,-33, -44,-16,-20,-9,-1,11,-6,-71, -19,-13,1,17,16,7,-37,-26},
        {-28,0,29,12,59,44,43,45, -24,-39,-5,1,-16,57,28,54, -13,-17,7,8,29,56,47,57, -27,-27,-16,-16,-1,17,-2,1,
         -9,-26,-9,-10,-2,-4,3,-3, -14,2,-11,-2,-5,2,14,5, -35,-8,11,2,8,15,-3,1, -1,-18,-9,10,-15,-25,-31,-50},
        {-65,23,16,-15,-56,-34,2,13, 29,-1,-20,-7,-8,-4,-38,-29, -9,24,2,-16,-20,6,22,-22, -17,-20,-12,-27,-30,-25,-14,-36,
         -49,-1,-27,-39,-46,-44,-33,-51, -14,-14,-22,-46,-44,-30,-15,-27, 1,7,-8,-64,-43,-16,9,8, -15,36,12,-54,8,-28,24,14}
    };
    private static final int[][] EG = {
        {0,0,0,0,0,0,0,0, 178,173,158,134,147,132,165,187, 94,100,85,67,56,53,82,84, 32,24,13,5,-2,4,17,17,
         13,9,-3,-7,-7,-8,3,-1, 4,7,-6,1,0,-5,-1,-8, 13,8,8,10,13,0,2,-7, 0,0,0,0,0,0,0,0},
        {-58,-38,-13,-28,-31,-27,-63,-99, -25,-8,-25,-2,-9,-25,-24,-52, -24,-20,10,9,-1,-9,-19,-41, -17,3,22,22,22,11,8,-18,
         -18,-6,16,25,16,17,4,-18, -23,-3,-1,15,10,-3,-20,-22, -42,-20,-10,-5,-2,-20,-23,-44, -29,-51,-23,-15,-22,-18,-50,-64},
        {-14,-21,-11,-8,-7,-9,-17,-24, -8,-4,7,-12,-3,-13,-4,-14, 2,-8,0,-1,-2,6,0,4, -3,9,12,9,14,10,3,2,
         -6,3,13,19,7,10,-3,-9, -12,-3,8,10,13,3,-7,-15, -14,-18,-7,-1,4,-9,-15,-27, -23,-9,-23,-5,-9,-16,-5,-17},
        {13,10,18,15,12,12,8,5, 11,13,13,11,-3,3,8,3, 7,7,7,5,4,-3,-5,-3, 4,3,13,1,2,1,-1,2,
         3,5,8,4,-5,-6,-8,-11, -4,0,-5,-1,-7,-12,-8,-16, -6,-6,0,2,-9,-9,-11,-3, -9,2,3,-1,-5,-13,4,-20},
        {-9,22,22,27,27,19,10,20, -17,20,32,41,58,25,30,0, -20,6,9,49,47,35,19,9, 3,22,24,45,57,40,57,36,
         -18,28,19,47,31,34,39,23, -16,-27,15,6,9,17,10,5, -22,-23,-30,-16,-16,-23,-36,-32, -33,-28,-22,-43,-5,-32,-20,-41},
        {-74,-35,-18,-18,-11,15,4,-17, -12,17,14,17,17,38,23,11, 10,17,23,15,20,45,44,13, -8,22,24,27,26,33,26,3,
         -18,-4,21,24,27,23,9,-11, -19,-3,11,21,23,16,7,-9, -27,-11,4,13,14,4,-5,-17, -53,-34,-21,-11,-28,-14,-24,-43}
    };

    /** PSQ[piece code][square], white positive / black negative. */
    static final int[][] PSQ = new int[13][64];
    static {
        for (int k = 0; k < 6; k++)
            for (int s = 0; s < 64; s++) {
                PSQ[k + 1][s] =  S(MG_VAL[k] + MG[k][s], EG_VAL[k] + EG[k][s]);
                PSQ[k + 7][s] = -S(MG_VAL[k] + MG[k][s ^ 56], EG_VAL[k] + EG[k][s ^ 56]);
            }
    }

    // ---- other weights -----------------------------------------------------
    private static final int TEMPO = 14;
    private static final int BISHOP_PAIR = S(24, 48);
    private static final int DOUBLED = S(-6, -18), ISOLATED = S(-12, -12), BACKWARD = S(-8, -9), PHALANX = S(7, 5);
    private static final int ROOK_OPEN = S(32, 8), ROOK_HALF_OPEN = S(14, 6);
    private static final int OUTPOST = S(24, 14);
    private static final int PAWN_HITS_MINOR = S(48, 30), PAWN_HITS_MAJOR = S(62, 26), MINOR_HITS_MAJOR = S(34, 24);
    private static final int HANGING = S(28, 26);
    private static final int[] PASSED_MG = {0, 0, 0, 4, 18, 36, 56, 0};     // by steps from home
    private static final int[] PASSED_EG = {0, 8, 12, 28, 50, 82, 110, 0};
    private static final int[] KING_UNITS = {0, 0, 3, 3, 4, 6, 0};           // by piece kind

    private static final int[] MOB_BASE = {0, 0, 4, 6, 7, 13, 0};
    private static final int[] MOB = {0, 0, S(5, 5), S(5, 5), S(3, 5), S(2, 5), 0};

    // ---- masks -------------------------------------------------------------
    private static final long[] FILE = new long[8], NEXT_FILES = new long[8];
    private static final long[][] PASSED_MASK = new long[2][64], BEHIND_MASK = new long[2][64];
    static {
        for (int f = 0; f < 8; f++) FILE[f] = SearchBoard.FILE_A << f;
        for (int f = 0; f < 8; f++) NEXT_FILES[f] = (f > 0 ? FILE[f - 1] : 0) | (f < 7 ? FILE[f + 1] : 0);
        for (int s = 0; s < 64; s++) {
            int r = s >> 3, c = s & 7;
            for (int rr = 0; rr < 8; rr++) {
                long row = 0xFFL << (8 * rr);
                if (rr < r) PASSED_MASK[WHITE][s] |= row & (FILE[c] | NEXT_FILES[c]);
                if (rr > r) PASSED_MASK[BLACK][s] |= row & (FILE[c] | NEXT_FILES[c]);
                if (rr >= r) BEHIND_MASK[WHITE][s] |= row & NEXT_FILES[c];
                if (rr <= r) BEHIND_MASK[BLACK][s] |= row & NEXT_FILES[c];
            }
        }
    }

    static long pawnAttacks(long p, int side) {
        return side == WHITE
            ? ((p >>> 9) & ~SearchBoard.FILE_H) | ((p >>> 7) & ~SearchBoard.FILE_A)
            : ((p << 7)  & ~SearchBoard.FILE_H) | ((p << 9)  & ~SearchBoard.FILE_A);
    }

    static int distance(int a, int b) {
        return Math.max(Math.abs((a >> 3) - (b >> 3)), Math.abs((a & 7) - (b & 7)));
    }

    // ---- pawn cache --------------------------------------------------------
    private static final int PC = 1 << 13;
    private final long[] pKey = new long[PC], pPassed = new long[PC];
    private final int[]  pScore = new int[PC];

    // per-call scratch, indexed by side
    private final long[] pawnAtt = new long[2], allAtt = new long[2], minorAtt = new long[2];
    private final int[]  danger = new int[2], attackers = new int[2];

    /** Score from the point of view of the side to move. */
    int evaluate(SearchBoard b) {
        if (b.insufficientMaterial()) return 0;
        long[] bb = b.bb;

        int score = b.psq;
        int i = (int) (b.pawnHash & (PC - 1));
        if (pKey[i] != b.pawnHash || b.pawnHash == 0) {
            pKey[i] = b.pawnHash;
            pPassed[i] = 0;
            pScore[i] = pawns(bb, WHITE, i) - pawns(bb, BLACK, i);
        }
        score += pScore[i];

        for (int us = 0; us < 2; us++) {
            pawnAtt[us] = pawnAttacks(bb[us == WHITE ? 1 : 7], us);
            allAtt[us] = pawnAtt[us] | SearchBoard.KING_ATT[b.kingSq[us]];
            minorAtt[us] = 0; danger[us] = 0; attackers[us] = 0;
        }
        score += pieces(b, WHITE) - pieces(b, BLACK);
        score += threats(b, WHITE) - threats(b, BLACK);
        score += passed(b, pPassed[i], WHITE) - passed(b, pPassed[i], BLACK);
        score += kingSafety(b, WHITE) - kingSafety(b, BLACK);

        int wMinor = Long.bitCount(bb[2] | bb[3]), bMinor = Long.bitCount(bb[8] | bb[9]);
        int wR = Long.bitCount(bb[4]), bR = Long.bitCount(bb[10]);
        int wQ = Long.bitCount(bb[5]), bQ = Long.bitCount(bb[11]);
        int phase = Math.min(24, wMinor + bMinor + 2 * (wR + bR) + 4 * (wQ + bQ));

        int egScore = eg(score);
        if (phase <= 12) egScore = scaleEndgame(b, egScore, wMinor, bMinor, wR, bR, wQ, bQ);
        int e = (mg(score) * phase + egScore * (24 - phase)) / 24;
        if (phase <= 12) {
            int m = mopUp(b);
            // against a bare king only the mating plan matters: general piece-placement
            // advice would pull the pieces towards the centre instead
            if (m != 0) e = m + (m > 0 ? 1 : -1) * (325 * (wMinor + bMinor) + 500 * (wR + bR) + 950 * (wQ + bQ))
                          + 100 * (Long.bitCount(bb[1]) - Long.bitCount(bb[7]));
        }

        // fade towards a draw as the 50-move counter runs up
        e = e * (220 - Math.min(b.halfmove, 100)) / 220;
        return (b.side == WHITE ? e : -e) + TEMPO;
    }

    private int pawns(long[] bb, int us, int slot) {
        long own = bb[us == WHITE ? 1 : 7], opp = bb[us == WHITE ? 7 : 1];
        long oppAtt = pawnAttacks(opp, us ^ 1);
        int e = 0, fwd = us == WHITE ? -8 : 8;
        for (long p = own; p != 0; p &= p - 1) {
            int s = Long.numberOfTrailingZeros(p), c = s & 7;
            long ahead = PASSED_MASK[us][s] & FILE[c];
            if ((own & ahead) != 0) e += DOUBLED;
            if ((own & NEXT_FILES[c]) == 0) e += ISOLATED;
            else if ((own & BEHIND_MASK[us][s]) == 0 && (oppAtt & (1L << (s + fwd))) != 0) e += BACKWARD;
            if ((own & NEXT_FILES[c] & (0xFFL << (s & 56))) != 0) e += PHALANX;
            if ((opp & PASSED_MASK[us][s]) == 0 && (own & ahead) == 0) pPassed[slot] |= 1L << s;
        }
        return e;
    }

    private int pieces(SearchBoard b, int us) {
        long[] bb = b.bb;
        int o = us == WHITE ? 0 : 6, them = us ^ 1;
        long all = b.occ[0] | b.occ[1], ownPawns = bb[1 + o], oppPawns = bb[7 - o];
        long area = ~(ownPawns | bb[6 + o] | pawnAtt[them]);
        int ek = b.kingSq[them];
        long ring = SearchBoard.KING_ATT[ek] | (1L << ek);
        ring |= us == WHITE ? ring << 8 : ring >>> 8;             // one row towards us
        int e = 0;

        for (int kind = 2; kind <= 5; kind++) {
            for (long p = bb[kind + o]; p != 0; p &= p - 1) {
                int s = Long.numberOfTrailingZeros(p);
                long a;
                switch (kind) {
                    case 2: a = SearchBoard.KNIGHT_ATT[s]; break;
                    case 3: a = SearchBoard.bishopAttacks(s, all ^ bb[5 + o]); break;
                    case 4: a = SearchBoard.rookAttacks(s, all ^ bb[5 + o] ^ bb[4 + o]); break;
                    default: a = SearchBoard.bishopAttacks(s, all) | SearchBoard.rookAttacks(s, all);
                }
                allAtt[us] |= a;
                if (kind <= 3) minorAtt[us] |= a;
                e += (Long.bitCount(a & area) - MOB_BASE[kind]) * MOB[kind];
                long hits = a & ring;
                if (hits != 0) { attackers[us]++; danger[us] += KING_UNITS[kind] * Long.bitCount(hits); }

                if (kind <= 3) {
                    int step = us == WHITE ? 7 - (s >> 3) : s >> 3;
                    if (step >= 3 && step <= 5 && (pawnAtt[us] & (1L << s)) != 0
                            && (oppPawns & PASSED_MASK[us][s] & NEXT_FILES[s & 7]) == 0)
                        e += kind == 2 ? OUTPOST : OUTPOST / 2 & ~0x8000;
                } else if (kind == 4 && (ownPawns & FILE[s & 7]) == 0) {
                    e += (oppPawns & FILE[s & 7]) == 0 ? ROOK_OPEN : ROOK_HALF_OPEN;
                }
            }
        }
        if ((bb[3 + o] & bb[3 + o] - 1) != 0) e += BISHOP_PAIR;
        return e;
    }

    private int threats(SearchBoard b, int us) {
        long[] bb = b.bb;
        int o = us == WHITE ? 6 : 0;                               // enemy piece codes
        long minors = bb[2 + o] | bb[3 + o], majors = bb[4 + o] | bb[5 + o];
        int e = Long.bitCount(pawnAtt[us] & minors) * PAWN_HITS_MINOR
              + Long.bitCount(pawnAtt[us] & majors) * PAWN_HITS_MAJOR
              + Long.bitCount(minorAtt[us] & majors) * MINOR_HITS_MAJOR;
        long loose = b.occ[us ^ 1] & ~bb[6 + o] & allAtt[us] & ~allAtt[us ^ 1];
        return e + Long.bitCount(loose) * HANGING;
    }

    private int passed(SearchBoard b, long all, int us) {
        int e = 0, them = us ^ 1, o = us == WHITE ? 0 : 6;
        for (long p = all & b.bb[1 + o]; p != 0; p &= p - 1) {
            int s = Long.numberOfTrailingZeros(p);
            int step = us == WHITE ? 6 - (s >> 3) : (s >> 3) - 1;  // 0 = still at home
            int stop = us == WHITE ? s - 8 : s + 8;
            int r = step + 1;
            int m = PASSED_MG[r], g = PASSED_EG[r];
            if (r >= 3) {
                int w = r - 2;
                g += w * (5 * Math.min(5, distance(b.kingSq[them], stop)) - 2 * Math.min(5, distance(b.kingSq[us], stop)));
                if (b.sq[stop] != SearchBoard.EMPTY) { g -= 9 * w; m -= 4 * w; }
                else if ((allAtt[them] & (1L << stop)) == 0) { g += 8 * w; m += 3 * w; }
            }
            // rule of the square: nobody left to stop it but a king that is too far away
            long guards = b.occ[them] & ~b.bb[7 - o] & ~b.bb[12 - o];
            if (guards == 0) {
                int queenSq = us == WHITE ? s & 7 : 56 + (s & 7);
                int left = Math.min(5, us == WHITE ? s >> 3 : 7 - (s >> 3));
                long path = PASSED_MASK[us][s] & FILE[s & 7];
                if ((path & (b.occ[0] | b.occ[1])) == 0
                        && distance(b.kingSq[them], queenSq) - (b.side == them ? 1 : 0) > left) g += 420;
            }
            e += S(m, g);
        }
        return e;
    }

    /** Penalty-aware king shelter plus the attack this side is making on the enemy king. */
    private int kingSafety(SearchBoard b, int us) {
        int o = us == WHITE ? 0 : 6, them = us ^ 1;
        long own = b.bb[1 + o], opp = b.bb[7 - o];
        int k = b.kingSq[us], c = k & 7, shelter = 0;
        for (int f = Math.max(0, c - 1); f <= Math.min(7, c + 1); f++) {
            long mine = own & FILE[f] & (us == WHITE ? (1L << (k & 56)) - 1 : ~((1L << (k & 56)) - 1) << 8);
            if (mine == 0) shelter -= (opp & FILE[f]) == 0 ? 26 : 18;
            else {
                int s = us == WHITE ? 63 - Long.numberOfLeadingZeros(mine) : Long.numberOfTrailingZeros(mine);
                int gap = Math.abs((s >> 3) - (k >> 3));
                shelter += gap == 1 ? 12 : gap == 2 ? 5 : -8;
            }
        }
        int e = S(shelter, 0);
        if (attackers[us] >= 2 && (b.bb[5 + o] != 0 || attackers[us] >= 3)) {
            int d = danger[us];
            long zone = SearchBoard.KING_ATT[b.kingSq[them]];
            d += 2 * Long.bitCount(zone & allAtt[us] & ~(allAtt[them] & ~zone));
            if (b.bb[5 + o] == 0) d /= 2;
            d = Math.min(d, 50);
            e += S(d * d / 5, d);
        }
        return e;
    }

    // ---- endgame knowledge -------------------------------------------------

    private int scaleEndgame(SearchBoard b, int e, int wm, int bm, int wr, int br, int wq, int bq) {
        boolean white = e > 0;
        long pawns = b.bb[white ? 1 : 7];
        int strong = white ? 325 * wm + 500 * wr + 950 * wq : 325 * bm + 500 * br + 950 * bq;
        int weak   = white ? 325 * bm + 500 * br + 950 * bq : 325 * wm + 500 * wr + 950 * wq;
        // without pawns you need more than a minor piece extra to win
        if (pawns == 0 && strong - weak <= 330 && strong < 1500) return e / 8;
        // opposite-coloured bishops and nothing else
        if (wm == 1 && bm == 1 && wr + br + wq + bq == 0 && b.bb[3] != 0 && b.bb[9] != 0
                && lightSquare(Long.numberOfTrailingZeros(b.bb[3])) != lightSquare(Long.numberOfTrailingZeros(b.bb[9])))
            return e / 2;
        // rook pawns only + a bishop that cannot cover the queening corner
        if (weak == 0 && strong == 325 && pawns != 0) {
            int o = white ? 0 : 6;
            for (int f = 0; f < 8; f += 7) {
                if ((pawns & ~FILE[f]) != 0 || b.bb[3 + o] == 0) continue;
                int corner = white ? f : 56 + f;
                if (lightSquare(Long.numberOfTrailingZeros(b.bb[3 + o])) != lightSquare(corner)
                        && distance(b.kingSq[white ? BLACK : WHITE], corner) <= 1) return e / 16;
            }
        }
        return e;
    }

    private static boolean lightSquare(int s) { return (((s >> 3) + s) & 1) == 0; }

    /** Drive a bare king to the edge (or, for bishop + knight, to the right corner). */
    private int mopUp(SearchBoard b) {
        int us;
        if (b.occ[BLACK] == b.bb[12]) us = WHITE;
        else if (b.occ[WHITE] == b.bb[6]) us = BLACK;
        else return 0;
        int o = us == WHITE ? 0 : 6;
        long[] bb = b.bb;
        long bishops = bb[3 + o], knights = bb[2 + o];
        boolean heavy = (bb[4 + o] | bb[5 + o]) != 0;
        boolean pair = false;
        if (bishops != 0) {
            long light = 0xAA55AA55AA55AA55L;
            pair = (bishops & light) != 0 && (bishops & ~light) != 0;
        }
        boolean bn = bishops != 0 && knights != 0;
        if (!heavy && !pair && !bn) return 0;

        int weak = b.kingSq[us ^ 1], strong = b.kingSq[us];
        int r = weak >> 3, c = weak & 7;
        int edge = Math.min(Math.min(r, 7 - r), Math.min(c, 7 - c));
        int far = Math.abs((strong >> 3) - r) + Math.abs((strong & 7) - c);
        int v = 400 + (3 - edge) * 40 + (14 - far) * 12;
        if (!heavy && !pair) {
            int toLight = Math.min(r + c, 14 - r - c);              // steps to a8 / h1
            int toDark  = Math.min(7 - r + c, r + 7 - c);           // steps to a1 / h8
            boolean lightBishop = lightSquare(Long.numberOfTrailingZeros(bishops));
            int corner = lightBishop ? toLight : toDark;
            v = 400 + (7 - corner) * 90 + (14 - far) * 12;     // the wrong corners are no help
            for (long p = knights; p != 0; p &= p - 1) v -= 6 * distance(Long.numberOfTrailingZeros(p), weak);
        }
        return us == WHITE ? v : -v;
    }
}
