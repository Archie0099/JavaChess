/** Standard algebraic notation ("Nbd2", "exd6", "O-O", "Qxf7#") for engine moves. */
final class San {
    private San() { }

    static String of(SearchBoard b, int m) {
        int f = m & 63, t = (m >>> 6) & 63, pr = (m >>> 12) & 15, us = b.side;
        int kind = (b.sq[f] - 1) % 6;                               // 0 pawn ... 5 king
        StringBuilder sb = new StringBuilder();
        if ((m & SearchBoard.F_CASTLE) != 0) sb.append(t > f ? "O-O" : "O-O-O");
        else {
            boolean capture = b.sq[t] != SearchBoard.EMPTY || (m & SearchBoard.F_EP) != 0;
            if (kind == 0) { if (capture) sb.append((char) ('a' + (f & 7))); }
            else {
                sb.append("PNBRQK".charAt(kind));
                int[] buf = new int[256];
                int n = b.genLegal(buf);
                boolean rival = false, sameFile = false, sameRow = false;
                for (int i = 0; i < n; i++) {
                    int g = buf[i] & 63;
                    if (((buf[i] >>> 6) & 63) != t || g == f || b.sq[g] != b.sq[f]) continue;
                    rival = true;
                    sameFile |= (g & 7) == (f & 7);
                    sameRow |= (g >> 3) == (f >> 3);
                }
                if (rival) {
                    if (!sameFile || sameRow) sb.append((char) ('a' + (f & 7)));
                    if (sameFile) sb.append(8 - (f >> 3));
                }
            }
            if (capture) sb.append('x');
            sb.append(SearchBoard.sqToAlg(t));
            if (pr != 0) sb.append('=').append(".PNBRQKPNBRQK".charAt(pr));
        }
        b.make(m);
        if (b.inCheck(us ^ 1)) sb.append(b.genLegal(new int[256]) == 0 ? '#' : '+');
        b.unmake();
        return sb.toString();
    }

    /** A whole variation, with move numbers: "12. Nf3 Nc6 13. Bb5". */
    static String line(SearchBoard start, int[] pv, int plyFromStart, int maxMoves) {
        SearchBoard b = start.copy();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pv.length && i < maxMoves; i++) {
            if (!b.isPseudoLegal(pv[i])) break;
            int ply = plyFromStart + i;
            if (b.side == SearchBoard.WHITE) sb.append(ply / 2 + 1).append(". ");
            else if (i == 0) sb.append(ply / 2 + 1).append("... ");
            sb.append(of(b, pv[i])).append(' ');
            b.make(pv[i]);
        }
        return sb.toString().trim();
    }
}
