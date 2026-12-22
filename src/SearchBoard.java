import java.util.Arrays;
import java.util.Random;

/**
 * The engine's fast board: bitboards plus a piece-per-square array.
 *
 *   - 64-bit masks per piece type, magic lookup tables for sliding pieces
 *   - make / unmake (never copies the board)
 *   - incremental Zobrist hash: pieces, side, castling rights, en-passant file
 *   - incremental piece-square score, so evaluation starts almost for free
 *
 * Conventions: row 0 = rank 8, square = row*8 + col (a8 = 0, h1 = 63), and a
 * bitboard's bit i is square i. White pawns move towards LOWER squares.
 *
 * Moves are ints: bits 0-5 from | 6-11 to | 12-15 promotion piece | flags.
 *
 * The en-passant square is only recorded when an en-passant capture is really
 * legal. That is what the threefold-repetition rule asks for: two positions are
 * "the same" when the same moves are possible in both.
 */
final class SearchBoard {

    // ---- piece codes -------------------------------------------------------
    static final int EMPTY = 0;
    static final int WP = 1, WN = 2, WB = 3, WR = 4, WQ = 5, WK = 6;
    static final int BP = 7, BN = 8, BB = 9, BR = 10, BQ = 11, BK = 12;

    static final int WHITE = 0, BLACK = 1;

    // ---- move encoding -----------------------------------------------------
    static final int F_EP     = 1 << 16;   // en-passant capture
    static final int F_CASTLE = 1 << 17;   // castling
    static final int F_DPP    = 1 << 18;   // double pawn push

    static int from(int m)  { return m & 63; }
    static int to(int m)    { return (m >>> 6) & 63; }
    static int promo(int m) { return (m >>> 12) & 15; }

    // ---- state -------------------------------------------------------------
    final int[]  sq  = new int[64];
    final long[] bb  = new long[13];       // one mask per piece code
    final long[] occ = new long[2];        // all pieces of one side
    int side;                 // WHITE / BLACK to move
    int castle;               // bits: 1=W O-O  2=W O-O-O  4=B O-O  8=B O-O-O
    int ep = -1;              // en-passant target (only if legally capturable), or -1
    int halfmove;             // half-moves since last pawn move / capture
    int sincePass;            // plies since the last irreversible or null move
    long hash;
    long pawnHash;            // pawns and kings only
    int psq;                  // packed middlegame/endgame material+square score, white minus black
    final int[] kingSq = new int[2];

    // ---- undo stacks (grow on demand, so game length is unlimited) ----------
    private int[]  uMove = new int[512], uCaptured = new int[512], uCastle = new int[512],
                   uEp = new int[512], uHalf = new int[512], uSince = new int[512], uPsq = new int[512];
    private long[] uHash = new long[512], uPawn = new long[512];
    private int sp = 0;

    // ---- Zobrist keys ------------------------------------------------------
    static final long[][] Z   = new long[13][64];
    static final long[]   ZC  = new long[16];
    static final long[]   ZEP = new long[8];
    static final long     ZSIDE;
    static {
        Random r = new Random(0x9E3779B97F4A7C15L);
        for (int p = 1; p < 13; p++)
            for (int s = 0; s < 64; s++) Z[p][s] = r.nextLong();
        for (int i = 0; i < 16; i++) ZC[i]  = r.nextLong();
        for (int f = 0; f < 8;  f++) ZEP[f] = r.nextLong();
        ZSIDE = r.nextLong();
    }

    /** Which castle-rights bits survive when a move touches this square. */
    private static final int[] CASTLE_MASK = new int[64];
    static {
        Arrays.fill(CASTLE_MASK, 15);
        CASTLE_MASK[60] = 15 & ~3;   // e1: white loses both
        CASTLE_MASK[63] = 15 & ~1;   // h1
        CASTLE_MASK[56] = 15 & ~2;   // a1
        CASTLE_MASK[4]  = 15 & ~12;  // e8: black loses both
        CASTLE_MASK[7]  = 15 & ~4;   // h8
        CASTLE_MASK[0]  = 15 & ~8;   // a8
    }

    // ========================================================================
    //  Attack tables
    // ========================================================================

    static final long FILE_A = 0x0101010101010101L, FILE_H = FILE_A << 7;
    static final long ROW_0 = 0xFFL, ROW_1 = ROW_0 << 8, ROW_2 = ROW_0 << 16,
                      ROW_5 = ROW_0 << 40, ROW_6 = ROW_0 << 48, ROW_7 = ROW_0 << 56;

    static final long[] KNIGHT_ATT = new long[64];
    static final long[] KING_ATT   = new long[64];
    /** PAWN_ATT[side][s]: squares a pawn of that side attacks from s. */
    static final long[][] PAWN_ATT = new long[2][64];

    private static final int[][] KNIGHT_OFF = {{2,1},{2,-1},{-2,1},{-2,-1},{1,2},{1,-2},{-1,2},{-1,-2}};
    private static final int[][] KING_OFF   = {{1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1}};
    private static final int[][] ROOK_DIRS  = {{1,0},{-1,0},{0,1},{0,-1}};
    private static final int[][] BISHOP_DIRS= {{1,1},{1,-1},{-1,1},{-1,-1}};

    // Magic multipliers, found once by random search and checked again each
    // time the tables are built (a collision would throw immediately).
    private static final long[] ROOK_MAGIC = {
        0x2080002080400017L, 0x0D00148100400020L, 0x0100130901402000L, 0x8100100021000804L,
        0x9180080180020400L, 0x02800904000A0080L, 0x08800C800E000100L, 0x1200010020420084L,
        0x0301800040022080L, 0x4102002102084080L, 0x0008801000200080L, 0x0204801000800800L,
        0x0C41000500100800L, 0x5402000402000810L, 0x4004001001044208L, 0x4041000100084092L,
        0x0000208000804000L, 0x0120860041002200L, 0x0002020010802040L, 0x0010008008008011L,
        0x5101010004100800L, 0x0002010100040008L, 0x4001008080010200L, 0x0800020000408401L,
        0x0400400080008030L, 0x0000408200210202L, 0x8204900480200081L, 0x8000080080100080L,
        0x010A040080080080L, 0x0009000900240022L, 0xA012688400101102L, 0x20001102000048A4L,
        0x014000402A800880L, 0x1C40200080804002L, 0x0082190041002000L, 0x0A8421000B001000L,
        0x4800802801800402L, 0x002A00188E000410L, 0x0C22422104003048L, 0x000018AC02000041L,
        0x0000248040028000L, 0x40008040010D0028L, 0x0200402200820010L, 0x00A8001000808008L,
        0x80E0040008008080L, 0x0C00040002008080L, 0x004012B018040001L, 0x800282C08C02001DL,
        0x1820400080102480L, 0x0020002040008080L, 0x0540401200208200L, 0x8010048012080080L,
        0x0061001008000500L, 0x8000040002008080L, 0x2010100208010400L, 0x0040010040840200L,
        0x82C0450080001821L, 0x0000102100400881L, 0xC0050020000AD041L, 0x0010000510200901L,
        0x0101000800041023L, 0x1101000400020801L, 0x0080012098100204L, 0x4002004820810402L,
    };
    private static final long[] BISHOP_MAGIC = {
        0x0220011902108204L, 0x1202028802008010L, 0x8010040040480001L, 0x540804A108021000L,
        0x2004030830980810L, 0x20044402404C0180L, 0x0214010CB0041024L, 0x0020410048200404L,
        0x000C1010C2008400L, 0x0085420208020084L, 0x0100288A04002040L, 0x11400C0405880000L,
        0x4120040420084420L, 0x0102010402401000L, 0x0A000A5610100986L, 0x1011102C02080426L,
        0x81C0041010020091L, 0x522004CAF4210210L, 0x8008084042004110L, 0x0108000104110002L,
        0x0008211C02080000L, 0x0442020188040202L, 0x020200110082A008L, 0x24A0200101211006L,
        0x2404201004081040L, 0x00020820C3102400L, 0x9108040002202200L, 0x1020840088012020L,
        0x0001010080104004L, 0x81C0410009900800L, 0x0040A08142080400L, 0x0100803002020201L,
        0x2648040504526010L, 0x0A08014480082802L, 0x0182003201100082L, 0x0A00200802090810L,
        0x40C4040400021010L, 0x0410A39201190101L, 0x0212008400832405L, 0x0005012209410048L,
        0x6008011108009000L, 0x084C088208003040L, 0x00000C0402004C00L, 0x0010092018040100L,
        0x004040100B000C84L, 0x0020040082200203L, 0x102011010621C104L, 0x0014480A00410020L,
        0x4000480404E01200L, 0x000082080104C840L, 0x0440404200900000L, 0x8441200020880040L,
        0x0080014005010A00L, 0x0018218490008801L, 0x0004100401240000L, 0x0003020204010840L,
        0x0000220800880800L, 0x8000842208020808L, 0x4080200104010404L, 0x0101250040842400L,
        0x0000000190820880L, 0x0042182220820482L, 0x2010C0220A220210L, 0x8004480091040904L,
    };

    private static final long[]   ROOK_MASK = new long[64], BISHOP_MASK = new long[64];
    private static final int[]    ROOK_SHIFT = new int[64], BISHOP_SHIFT = new int[64];
    private static final long[][] ROOK_TABLE = new long[64][], BISHOP_TABLE = new long[64][];

    static {
        for (int s = 0; s < 64; s++) {
            KNIGHT_ATT[s] = leaper(s, KNIGHT_OFF);
            KING_ATT[s]   = leaper(s, KING_OFF);
            PAWN_ATT[WHITE][s] = leaper(s, new int[][]{{-1,-1},{-1,1}});
            PAWN_ATT[BLACK][s] = leaper(s, new int[][]{{1,-1},{1,1}});
            buildMagic(s, ROOK_DIRS,   ROOK_MAGIC[s],   ROOK_MASK,   ROOK_SHIFT,   ROOK_TABLE);
            buildMagic(s, BISHOP_DIRS, BISHOP_MAGIC[s], BISHOP_MASK, BISHOP_SHIFT, BISHOP_TABLE);
        }
    }

    private static long leaper(int s, int[][] offs) {
        long a = 0;
        for (int[] o : offs) {
            int r = (s >> 3) + o[0], c = (s & 7) + o[1];
            if (r >= 0 && r < 8 && c >= 0 && c < 8) a |= 1L << (r * 8 + c);
        }
        return a;
    }

    private static long slowSlide(int s, long blockers, int[][] dirs) {
        long a = 0;
        for (int[] d : dirs) {
            int r = (s >> 3) + d[0], c = (s & 7) + d[1];
            while (r >= 0 && r < 8 && c >= 0 && c < 8) {
                long b = 1L << (r * 8 + c);
                a |= b;
                if ((blockers & b) != 0) break;
                r += d[0]; c += d[1];
            }
        }
        return a;
    }

    private static void buildMagic(int s, int[][] dirs, long magic, long[] masks, int[] shifts, long[][] tables) {
        long mask = 0;
        for (int[] d : dirs) {
            int r = (s >> 3) + d[0], c = (s & 7) + d[1];
            while (r + d[0] >= 0 && r + d[0] < 8 && c + d[1] >= 0 && c + d[1] < 8) {
                mask |= 1L << (r * 8 + c);
                r += d[0]; c += d[1];
            }
        }
        int bits = Long.bitCount(mask);
        long[] table = new long[1 << bits];
        long sub = 0;
        do {
            int i = (int) ((sub * magic) >>> (64 - bits));
            long a = slowSlide(s, sub, dirs);
            if (table[i] != 0 && table[i] != a) throw new IllegalStateException("bad magic at " + s);
            table[i] = a;
            sub = (sub - mask) & mask;
        } while (sub != 0);
        masks[s] = mask; shifts[s] = 64 - bits; tables[s] = table;
    }

    static long rookAttacks(int s, long all) {
        return ROOK_TABLE[s][(int) (((all & ROOK_MASK[s]) * ROOK_MAGIC[s]) >>> ROOK_SHIFT[s])];
    }

    static long bishopAttacks(int s, long all) {
        return BISHOP_TABLE[s][(int) (((all & BISHOP_MASK[s]) * BISHOP_MAGIC[s]) >>> BISHOP_SHIFT[s])];
    }

    // ========================================================================
    //  Setup
    // ========================================================================

    static SearchBoard startpos() {
        return fromFEN("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1");
    }

    /**
     * Parse a FEN. Throws IllegalArgumentException when the position cannot be
     * played (wrong size, missing king, side to move could capture a king ...).
     * Castling rights without a king and rook at home are dropped, and so is an
     * en-passant square nobody can use.
     */
    static SearchBoard fromFEN(String fen) {
        SearchBoard b = new SearchBoard();
        String[] parts = fen.trim().split("\\s+");
        String[] rows = parts[0].split("/", -1);
        if (rows.length != 8) throw new IllegalArgumentException("FEN needs 8 rows");
        for (int r = 0; r < 8; r++) {
            int c = 0;
            for (char ch : rows[r].toCharArray()) {
                if (ch >= '1' && ch <= '8') { c += ch - '0'; continue; }
                int code = ".PNBRQKpnbrqk".indexOf(ch);
                if (code <= 0) throw new IllegalArgumentException("bad FEN piece: " + ch);
                if (c > 7) throw new IllegalArgumentException("FEN row too long: " + rows[r]);
                b.sq[r * 8 + c++] = code;
            }
            if (c != 8) throw new IllegalArgumentException("FEN row is not 8 wide: " + rows[r]);
        }
        b.side = (parts.length > 1 && parts[1].equals("b")) ? BLACK : WHITE;
        String c = parts.length > 2 ? parts[2] : "-";
        b.castle = (c.indexOf('K') >= 0 ? 1 : 0) | (c.indexOf('Q') >= 0 ? 2 : 0)
                 | (c.indexOf('k') >= 0 ? 4 : 0) | (c.indexOf('q') >= 0 ? 8 : 0);
        int epSq = (parts.length > 3 && parts[3].matches("[a-h][36]")) ? algToSq(parts[3]) : -1;
        b.halfmove = 0;
        if (parts.length > 4 && parts[4].matches("\\d{1,4}")) b.halfmove = Integer.parseInt(parts[4]);
        b.finishSetup(epSq);
        String problem = b.problem();
        if (problem != null) throw new IllegalArgumentException(problem);
        return b;
    }

    /** Derive everything else once sq[], side, castle and halfmove are filled in. */
    void finishSetup(int epSquare) {
        Arrays.fill(bb, 0);
        occ[0] = occ[1] = 0;
        psq = 0;
        kingSq[WHITE] = kingSq[BLACK] = 0;
        for (int s = 0; s < 64; s++) {
            int p = sq[s];
            if (p == EMPTY) continue;
            bb[p] |= 1L << s;
            occ[p >= BP ? BLACK : WHITE] |= 1L << s;
            psq += Eval.PSQ[p][s];
            if (p == WK) kingSq[WHITE] = s;
            if (p == BK) kingSq[BLACK] = s;
        }
        if (sq[60] != WK) castle &= ~3;
        if (sq[63] != WR) castle &= ~1;
        if (sq[56] != WR) castle &= ~2;
        if (sq[4]  != BK) castle &= ~12;
        if (sq[7]  != BR) castle &= ~4;
        if (sq[0]  != BR) castle &= ~8;
        ep = (epSquare >= 0 && epIsReal(epSquare)) ? epSquare : -1;
        sincePass = 0;
        sp = 0;
        hash = computeHash();
        pawnHash = computePawnHash();
    }

    /** Null if the position is playable, otherwise the reason it is not. */
    String problem() {
        if (Long.bitCount(bb[WK]) != 1 || Long.bitCount(bb[BK]) != 1) return "each side needs exactly one king";
        if (((bb[WP] | bb[BP]) & (ROW_0 | ROW_7)) != 0) return "pawn on the first or last rank";
        if (Long.bitCount(occ[0]) > 16 || Long.bitCount(occ[1]) > 16) return "too many pieces";
        if (inCheck(side ^ 1)) return "the side not to move is in check";
        return null;
    }

    /** FEN of the current position (full-move number is not tracked: always 1). */
    String toFEN() {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < 8; r++) {
            int gap = 0;
            for (int c = 0; c < 8; c++) {
                int p = sq[r * 8 + c];
                if (p == EMPTY) { gap++; continue; }
                if (gap > 0) { sb.append(gap); gap = 0; }
                sb.append(".PNBRQKpnbrqk".charAt(p));
            }
            if (gap > 0) sb.append(gap);
            if (r < 7) sb.append('/');
        }
        sb.append(side == WHITE ? " w " : " b ");
        if (castle == 0) sb.append('-');
        for (int i = 0; i < 4; i++) if ((castle & (1 << i)) != 0) sb.append("KQkq".charAt(i));
        sb.append(' ').append(ep < 0 ? "-" : sqToAlg(ep)).append(' ').append(halfmove).append(" 1");
        return sb.toString();
    }

    /** Independent copy of the position AND its history (one per search thread). */
    SearchBoard copy() {
        SearchBoard b = new SearchBoard();
        System.arraycopy(sq, 0, b.sq, 0, 64);
        System.arraycopy(bb, 0, b.bb, 0, 13);
        b.occ[0] = occ[0]; b.occ[1] = occ[1];
        b.kingSq[0] = kingSq[0]; b.kingSq[1] = kingSq[1];
        b.side = side; b.castle = castle; b.ep = ep; b.halfmove = halfmove; b.sincePass = sincePass;
        b.hash = hash; b.pawnHash = pawnHash; b.psq = psq; b.sp = sp;
        b.uMove = uMove.clone(); b.uCaptured = uCaptured.clone(); b.uCastle = uCastle.clone();
        b.uEp = uEp.clone(); b.uHalf = uHalf.clone(); b.uSince = uSince.clone(); b.uPsq = uPsq.clone();
        b.uHash = uHash.clone(); b.uPawn = uPawn.clone();
        return b;
    }

    static int algToSq(String a) {
        int col = a.charAt(0) - 'a', row = 8 - (a.charAt(1) - '0');
        if (col < 0 || col > 7 || row < 0 || row > 7) throw new IllegalArgumentException("bad square: " + a);
        return row * 8 + col;
    }

    static String sqToAlg(int s) {
        return "" + (char) ('a' + (s & 7)) + (8 - (s >> 3));
    }

    long computeHash() {
        long h = 0;
        for (int i = 0; i < 64; i++) if (sq[i] != EMPTY) h ^= Z[sq[i]][i];
        if (side == BLACK) h ^= ZSIDE;
        h ^= ZC[castle];
        if (ep != -1) h ^= ZEP[ep & 7];
        return h;
    }

    long computePawnHash() {
        long h = 0;
        for (int i = 0; i < 64; i++) {
            int p = sq[i];
            if (p == WP || p == BP || p == WK || p == BK) h ^= Z[p][i];
        }
        return h;
    }

    static boolean isWhite(int piece) { return piece >= WP && piece <= WK; }

    /** Number of moves made since setup, and the move made at a given index. */
    int plies()          { return sp; }
    int moveAt(int i)    { return uMove[i]; }

    // ========================================================================
    //  Make / unmake
    // ========================================================================

    private void put(int p, int s) {
        long b = 1L << s;
        sq[s] = p; bb[p] |= b; occ[p >= BP ? 1 : 0] |= b;
        hash ^= Z[p][s];
        psq += Eval.PSQ[p][s];
        if (p == WP || p == BP || p == WK || p == BK) pawnHash ^= Z[p][s];
    }

    private void take(int p, int s) {
        long b = 1L << s;
        sq[s] = EMPTY; bb[p] ^= b; occ[p >= BP ? 1 : 0] ^= b;
        hash ^= Z[p][s];
        psq -= Eval.PSQ[p][s];
        if (p == WP || p == BP || p == WK || p == BK) pawnHash ^= Z[p][s];
    }

    private void save(int m) {
        if (sp == uMove.length) {
            int n = sp * 2;
            uMove = Arrays.copyOf(uMove, n); uCaptured = Arrays.copyOf(uCaptured, n);
            uCastle = Arrays.copyOf(uCastle, n); uEp = Arrays.copyOf(uEp, n);
            uHalf = Arrays.copyOf(uHalf, n); uSince = Arrays.copyOf(uSince, n);
            uPsq = Arrays.copyOf(uPsq, n); uHash = Arrays.copyOf(uHash, n); uPawn = Arrays.copyOf(uPawn, n);
        }
        uMove[sp] = m; uCastle[sp] = castle; uEp[sp] = ep; uHalf[sp] = halfmove;
        uSince[sp] = sincePass; uPsq[sp] = psq; uHash[sp] = hash; uPawn[sp] = pawnHash;
    }

    void make(int m) {
        save(m);
        int f = m & 63, t = (m >>> 6) & 63, us = side;
        int piece = sq[f], captured = EMPTY;

        if (ep != -1) { hash ^= ZEP[ep & 7]; ep = -1; }
        halfmove++; sincePass++;
        take(piece, f);

        if ((m & F_CASTLE) != 0) {
            int rFrom = t > f ? f + 3 : f - 4, rTo = t > f ? f + 1 : f - 1;
            int rook = sq[rFrom];
            put(piece, t);
            take(rook, rFrom);
            put(rook, rTo);
            kingSq[us] = t;
        } else {
            int capSq = (m & F_EP) != 0 ? t + (us == WHITE ? 8 : -8) : t;
            captured = sq[capSq];
            if (captured != EMPTY) { take(captured, capSq); halfmove = 0; sincePass = 0; }
            int pr = (m >>> 12) & 15;
            put(pr != 0 ? pr : piece, t);
            if (piece == WP || piece == BP) { halfmove = 0; sincePass = 0; }
            else if (piece == WK || piece == BK) kingSq[us] = t;
        }

        uCaptured[sp++] = captured;
        int nc = castle & CASTLE_MASK[f] & CASTLE_MASK[t];
        if (nc != castle) { hash ^= ZC[castle] ^ ZC[nc]; castle = nc; }
        side = us ^ 1;
        hash ^= ZSIDE;
        if ((m & F_DPP) != 0) {
            int mid = (f + t) >> 1;
            if ((PAWN_ATT[us][mid] & bb[us == WHITE ? BP : WP]) != 0 && epIsReal(mid)) {
                ep = mid;
                hash ^= ZEP[mid & 7];
            }
        }
    }

    void unmake() {
        int m = uMove[--sp];
        side ^= 1;
        int us = side, f = m & 63, t = (m >>> 6) & 63;
        int piece = sq[t];
        take(piece, t);
        if (((m >>> 12) & 15) != 0) piece = us == WHITE ? WP : BP;
        put(piece, f);
        if (piece == WK || piece == BK) kingSq[us] = f;
        if ((m & F_CASTLE) != 0) {
            int rFrom = t > f ? f + 3 : f - 4, rTo = t > f ? f + 1 : f - 1;
            int rook = sq[rTo];
            take(rook, rTo);
            put(rook, rFrom);
        } else if (uCaptured[sp] != EMPTY) {
            put(uCaptured[sp], (m & F_EP) != 0 ? t + (us == WHITE ? 8 : -8) : t);
        }
        castle = uCastle[sp]; ep = uEp[sp]; halfmove = uHalf[sp]; sincePass = uSince[sp];
        psq = uPsq[sp]; hash = uHash[sp]; pawnHash = uPawn[sp];
    }

    void makeNull() {
        save(0);
        uCaptured[sp++] = EMPTY;
        if (ep != -1) { hash ^= ZEP[ep & 7]; ep = -1; }
        side ^= 1;
        hash ^= ZSIDE;
        halfmove++;
        sincePass = 0;               // repetitions never reach back across a null move
    }

    void unmakeNull() {
        sp--;
        side ^= 1;
        castle = uCastle[sp]; ep = uEp[sp]; halfmove = uHalf[sp]; sincePass = uSince[sp];
        hash = uHash[sp];
    }

    /** Can the side to move legally capture en passant on this square? */
    private boolean epIsReal(int target) {
        int us = side, them = us ^ 1;
        if (sq[target] != EMPTY || (target >> 3) != (us == WHITE ? 2 : 5)) return false;
        int victim = target + (us == WHITE ? 8 : -8);
        if (sq[victim] != (us == WHITE ? BP : WP)) return false;
        long from = PAWN_ATT[them][target] & bb[us == WHITE ? WP : BP];
        int k = kingSq[us];
        while (from != 0) {
            long f = from & -from;
            from ^= f;
            long all = (occ[0] | occ[1] | (1L << target)) & ~f & ~(1L << victim);
            long rq = them == WHITE ? bb[WR] | bb[WQ] : bb[BR] | bb[BQ];
            long bq = them == WHITE ? bb[WB] | bb[WQ] : bb[BB] | bb[BQ];
            if ((rookAttacks(k, all) & rq) == 0 && (bishopAttacks(k, all) & bq) == 0
                    && (KNIGHT_ATT[k] & bb[them == WHITE ? WN : BN]) == 0) return true;
        }
        return false;
    }

    // ========================================================================
    //  Draw detection
    // ========================================================================

    /**
     * How often the current position occurred before, counting only positions
     * reachable without an irreversible move. If the earlier one lies within the
     * last `searchPlies` plies (inside the search tree) it counts as a draw at once.
     */
    boolean isDrawnByRepetition(int searchPlies) {
        int seen = 0;
        for (int back = 4; back <= sincePass && back <= sp; back += 2)
            if (uHash[sp - back] == hash && (back < searchPlies || ++seen == 2)) return true;
        return false;
    }

    /** Occurrences of the current position so far, including this one. */
    int occurrences() {
        int n = 1;
        for (int back = 4; back <= sincePass && back <= sp; back += 2)
            if (uHash[sp - back] == hash) n++;
        return n;
    }

    private static final long LIGHT = 0xAA55AA55AA55AA55L;

    /** Same rule as Game.isInsufficientMaterial(). */
    boolean insufficientMaterial() {
        if ((bb[WP] | bb[BP] | bb[WR] | bb[BR] | bb[WQ] | bb[BQ]) != 0) return false;
        long knights = bb[WN] | bb[BN], bishops = bb[WB] | bb[BB];
        int nk = Long.bitCount(knights), nb = Long.bitCount(bishops);
        if (nk + nb <= 1) return true;
        if (nk == 0) return (bishops & LIGHT) == 0 || (bishops & ~LIGHT) == 0;
        return nk == 2 && nb == 0 && (bb[WN] == 0 || bb[BN] == 0);
    }

    // ========================================================================
    //  Attack detection
    // ========================================================================

    boolean isSquareAttacked(int s, int by) {
        int o = by == WHITE ? 0 : 6;
        if ((PAWN_ATT[by ^ 1][s] & bb[WP + o]) != 0) return true;
        if ((KNIGHT_ATT[s] & bb[WN + o]) != 0) return true;
        if ((KING_ATT[s] & bb[WK + o]) != 0) return true;
        long all = occ[0] | occ[1];
        return (rookAttacks(s, all) & (bb[WR + o] | bb[WQ + o])) != 0
            || (bishopAttacks(s, all) & (bb[WB + o] | bb[WQ + o])) != 0;
    }

    boolean inCheck(int s) { return isSquareAttacked(kingSq[s], s ^ 1); }

    /** Every piece of either colour attacking s, given these blockers. */
    long attackersTo(int s, long all) {
        return (PAWN_ATT[BLACK][s] & bb[WP]) | (PAWN_ATT[WHITE][s] & bb[BP])
             | (KNIGHT_ATT[s] & (bb[WN] | bb[BN]))
             | (KING_ATT[s] & (bb[WK] | bb[BK]))
             | (rookAttacks(s, all) & (bb[WR] | bb[BR] | bb[WQ] | bb[BQ]))
             | (bishopAttacks(s, all) & (bb[WB] | bb[BB] | bb[WQ] | bb[BQ]));
    }

    static final int[] SEE_VAL = {0, 100, 320, 330, 500, 950, 20_000, 100, 320, 330, 500, 950, 20_000};

    /** Static exchange evaluation: does this move win at least `threshold` material? */
    boolean seeAtLeast(int m, int threshold) {
        if ((m & F_CASTLE) != 0) return threshold <= 0;
        int f = m & 63, t = (m >>> 6) & 63, pr = (m >>> 12) & 15;
        int piece = sq[f];
        boolean isEp = (m & F_EP) != 0;
        int bal = (isEp ? 100 : SEE_VAL[sq[t]]) - threshold;
        if (pr != 0) { bal += SEE_VAL[pr] - 100; piece = pr; }
        if (bal < 0) return false;
        bal -= SEE_VAL[piece];
        if (bal >= 0) return true;

        long all = (occ[0] | occ[1]) & ~(1L << f) | (1L << t);
        if (isEp) all &= ~(1L << (t + (side == WHITE ? 8 : -8)));
        long attackers = attackersTo(t, all) & all;
        long rq = bb[WR] | bb[BR] | bb[WQ] | bb[BQ], bq = bb[WB] | bb[BB] | bb[WQ] | bb[BQ];
        int stm = side ^ 1;
        while (true) {
            long mine = attackers & occ[stm];
            if (mine == 0) break;
            int p = stm == WHITE ? WP : BP;
            while ((mine & bb[p]) == 0) p++;                 // least valuable attacker
            long b = mine & bb[p];
            b &= -b;
            all ^= b;
            int kind = p > 6 ? p - 6 : p;
            if (kind == WP || kind == WB || kind == WQ) attackers |= bishopAttacks(t, all) & bq;
            if (kind == WR || kind == WQ)               attackers |= rookAttacks(t, all) & rq;
            attackers &= all;
            stm ^= 1;
            bal = -bal - 1 - SEE_VAL[p];
            if (bal >= 0) {
                // the king may not capture into another attack
                if (kind == WK && (attackers & occ[stm]) != 0) stm ^= 1;
                break;
            }
        }
        return stm != side;
    }

    // ========================================================================
    //  Move generation (pseudo-legal; caller filters with make + inCheck)
    //  Castling legality (not through / out of check) IS checked here.
    // ========================================================================

    /** All pseudo-legal moves for the side to move. Returns count. */
    int genMoves(int[] buf) { return genQuiets(buf, genCaptures(buf)); }

    private static int promos(int[] buf, int n, int base, int o) {
        buf[n++] = base | ((WQ + o) << 12); buf[n++] = base | ((WR + o) << 12);
        buf[n++] = base | ((WB + o) << 12); buf[n++] = base | ((WN + o) << 12);
        return n;
    }

    private static int emit(int[] buf, int n, int f, long targets) {
        while (targets != 0) {
            buf[n++] = f | (Long.numberOfTrailingZeros(targets) << 6);
            targets &= targets - 1;
        }
        return n;
    }

    /** Captures, en passant and ALL promotions (including quiet ones). */
    int genCaptures(int[] buf) {
        int n = 0, us = side, o = us == WHITE ? 0 : 6;
        long enemy = occ[us ^ 1], all = occ[0] | occ[1];
        long lastRow = us == WHITE ? ROW_0 : ROW_7;
        int fwd = us == WHITE ? -8 : 8;

        for (long p = bb[WP + o]; p != 0; p &= p - 1) {
            int f = Long.numberOfTrailingZeros(p);
            for (long a = PAWN_ATT[us][f] & enemy; a != 0; a &= a - 1) {
                int t = Long.numberOfTrailingZeros(a);
                if (((1L << t) & lastRow) != 0) n = promos(buf, n, f | (t << 6), o);
                else buf[n++] = f | (t << 6);
            }
            if (ep != -1 && (PAWN_ATT[us][f] & (1L << ep)) != 0) buf[n++] = f | (ep << 6) | F_EP;
            int t = f + fwd;
            if (((1L << t) & lastRow & ~all) != 0) n = promos(buf, n, f | (t << 6), o);
        }
        return genPieces(buf, n, o, all, enemy);
    }

    /** Quiet (non-capture, non-promotion) moves, appended starting at index n. */
    int genQuiets(int[] buf, int n) {
        int us = side, o = us == WHITE ? 0 : 6;
        long all = occ[0] | occ[1], empty = ~all;

        long pawns = bb[WP + o], one, two;
        if (us == WHITE) { one = (pawns >>> 8) & empty; two = ((one & ROW_5) >>> 8) & empty; one &= ~ROW_0; }
        else             { one = (pawns << 8) & empty;  two = ((one & ROW_2) << 8) & empty;  one &= ~ROW_7; }
        int back = us == WHITE ? 8 : -8;
        for (; one != 0; one &= one - 1) { int t = Long.numberOfTrailingZeros(one); buf[n++] = (t + back) | (t << 6); }
        for (; two != 0; two &= two - 1) { int t = Long.numberOfTrailingZeros(two); buf[n++] = (t + 2 * back) | (t << 6) | F_DPP; }

        n = genPieces(buf, n, o, all, empty);

        int k = us == WHITE ? 60 : 4, them = us ^ 1;
        int rights = us == WHITE ? castle : castle >> 2;
        if ((rights & 3) != 0 && !isSquareAttacked(k, them)) {
            if ((rights & 1) != 0 && (all & (3L << (k + 1))) == 0
                    && !isSquareAttacked(k + 1, them) && !isSquareAttacked(k + 2, them))
                buf[n++] = k | ((k + 2) << 6) | F_CASTLE;
            if ((rights & 2) != 0 && (all & (7L << (k - 3))) == 0
                    && !isSquareAttacked(k - 1, them) && !isSquareAttacked(k - 2, them))
                buf[n++] = k | ((k - 2) << 6) | F_CASTLE;
        }
        return n;
    }

    private int genPieces(int[] buf, int n, int o, long all, long targets) {
        for (long p = bb[WN + o]; p != 0; p &= p - 1) {
            int f = Long.numberOfTrailingZeros(p);
            n = emit(buf, n, f, KNIGHT_ATT[f] & targets);
        }
        for (long p = bb[WB + o] | bb[WQ + o]; p != 0; p &= p - 1) {
            int f = Long.numberOfTrailingZeros(p);
            n = emit(buf, n, f, bishopAttacks(f, all) & targets);
        }
        for (long p = bb[WR + o] | bb[WQ + o]; p != 0; p &= p - 1) {
            int f = Long.numberOfTrailingZeros(p);
            n = emit(buf, n, f, rookAttacks(f, all) & targets);
        }
        int k = kingSq[o == 0 ? 0 : 1];
        return emit(buf, n, k, KING_ATT[k] & targets);
    }

    /** Is this move (from a hash table, killer slot ...) pseudo-legal right now? */
    boolean isPseudoLegal(int m) {
        if (m == 0) return false;
        int f = m & 63, t = (m >>> 6) & 63, pr = (m >>> 12) & 15, us = side, o = us == WHITE ? 0 : 6;
        int p = sq[f];
        if (p == EMPTY || (p >= BP ? 1 : 0) != us) return false;
        long tb = 1L << t, all = occ[0] | occ[1];
        if ((occ[us] & tb) != 0) return false;
        int kind = p - o;
        if ((m & F_CASTLE) != 0) {
            if (kind != WK) return false;
            int[] tmp = new int[128];
            int n = genQuiets(tmp, 0);
            for (int i = n - 1; i >= 0 && i >= n - 2; i--) if (tmp[i] == m) return true;
            return false;
        }
        if (kind == WP) {
            boolean last = t < 8 || t >= 56;
            if (last != (pr != 0)) return false;
            if (pr != 0 && (pr < WN + o || pr > WQ + o)) return false;
            if ((m & F_EP) != 0) return t == ep && (PAWN_ATT[us][f] & tb) != 0;
            int fwd = us == WHITE ? -8 : 8;
            if ((m & F_DPP) != 0)
                return (f >> 3) == (us == WHITE ? 6 : 1) && t == f + 2 * fwd
                    && sq[f + fwd] == EMPTY && sq[t] == EMPTY;
            if (sq[t] == EMPTY) return t == f + fwd;
            return (PAWN_ATT[us][f] & tb) != 0;
        }
        if ((m >>> 12) != 0) return false;
        switch (kind) {
            case WN: return (KNIGHT_ATT[f] & tb) != 0;
            case WB: return (bishopAttacks(f, all) & tb) != 0;
            case WR: return (rookAttacks(f, all) & tb) != 0;
            case WQ: return ((bishopAttacks(f, all) | rookAttacks(f, all)) & tb) != 0;
            default: return (KING_ATT[f] & tb) != 0;
        }
    }

    /** Fully legal moves only (for the UI, tests and the search root). */
    int genLegal(int[] buf) {
        int[] tmp = new int[256];
        int n = genMoves(tmp), out = 0;
        for (int i = 0; i < n; i++) {
            make(tmp[i]);
            if (!inCheck(side ^ 1)) buf[out++] = tmp[i];
            unmake();
        }
        return out;
    }

    // ========================================================================
    //  Perft (validation)
    // ========================================================================

    long perft(int depth) {
        if (depth == 0) return 1;
        int[] buf = new int[256];
        int n = genMoves(buf);
        long total = 0;
        for (int i = 0; i < n; i++) {
            make(buf[i]);
            if (!inCheck(side ^ 1)) total += perft(depth - 1);
            unmake();
        }
        return total;
    }

    /** Perft that also rebuilds every incremental field from scratch and compares. */
    long perftAudit(int depth) {
        audit();
        if (depth == 0) return 1;
        int[] buf = new int[256];
        int n = genMoves(buf);
        for (int i = 0; i < n; i++)
            if (!isPseudoLegal(buf[i])) throw new IllegalStateException("isPseudoLegal rejects " + moveToString(buf[i]));
        long total = 0;
        for (int i = 0; i < n; i++) {
            make(buf[i]);
            if (!inCheck(side ^ 1)) total += perftAudit(depth - 1);
            unmake();
            audit();
        }
        return total;
    }

    private void audit() {
        if (hash != computeHash()) throw new IllegalStateException("hash mismatch");
        if (pawnHash != computePawnHash()) throw new IllegalStateException("pawn hash mismatch");
        int score = 0;
        long[] masks = new long[13];
        for (int s = 0; s < 64; s++) {
            if (sq[s] == EMPTY) continue;
            score += Eval.PSQ[sq[s]][s];
            masks[sq[s]] |= 1L << s;
        }
        if (score != psq) throw new IllegalStateException("score mismatch");
        long w = 0, b = 0;
        for (int p = 1; p < 13; p++) {
            if (masks[p] != bb[p]) throw new IllegalStateException("bitboard mismatch");
            if (p < BP) w |= masks[p]; else b |= masks[p];
        }
        if (w != occ[0] || b != occ[1]) throw new IllegalStateException("occupancy mismatch");
        if (sq[kingSq[0]] != WK || sq[kingSq[1]] != BK) throw new IllegalStateException("king square mismatch");
    }

    String moveToString(int m) {
        String s = sqToAlg(m & 63) + sqToAlg((m >>> 6) & 63);
        int pr = (m >>> 12) & 15;
        return pr == 0 ? s : s + ".pnbrqkpnbrqk".charAt(pr);
    }

    /** Find the legal move written in coordinate form (e2e4, e7e8q, e1g1); 0 if none. */
    int parseMove(String mv) {
        int[] buf = new int[256];
        int n = genLegal(buf);
        for (int i = 0; i < n; i++) if (moveToString(buf[i]).equalsIgnoreCase(mv)) return buf[i];
        return 0;
    }
}
