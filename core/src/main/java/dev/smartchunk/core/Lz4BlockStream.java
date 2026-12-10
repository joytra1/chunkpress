package dev.smartchunk.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * Strict decoder for the "LZ4Block" stream container used by Minecraft (compression type 4).
 * Any irregularity (bad magic, bad checksum, truncation, trailing bytes) raises IOException so the
 * caller leaves the chunk untouched.
 */
final class Lz4BlockStream {
    private static final byte[] MAGIC = {'L', 'Z', '4', 'B', 'l', 'o', 'c', 'k'};
    private static final int HEADER = 21, SEED = 0x9747b28c;

    private Lz4BlockStream() {}

    static byte[] decode(byte[] src, int off, int len, int maxOut) throws IOException {
        int p = off, end = off + len;
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, len * 3));
        while (true) {
            if (end - p < HEADER) throw new IOException("truncated LZ4 header");
            for (int i = 0; i < 8; i++) if (src[p + i] != MAGIC[i]) throw new IOException("bad LZ4 magic");
            int method = src[p + 8] & 0xF0;
            int clen = le32(src, p + 9), olen = le32(src, p + 13), check = le32(src, p + 17);
            p += HEADER;
            if (clen < 0 || olen < 0 || olen > (1 << 26) || end - p < clen) throw new IOException("bad LZ4 block sizes");
            if (olen == 0) {
                if (clen != 0) throw new IOException("bad LZ4 end block");
                break;
            }
            if (out.size() + (long) olen > maxOut) throw new IOException("LZ4 output too large");
            byte[] block = new byte[olen];
            if (method == 0x10) {
                if (clen != olen) throw new IOException("bad raw block");
                System.arraycopy(src, p, block, 0, olen);
            } else if (method == 0x20) {
                decompressBlock(src, p, p + clen, block);
            } else {
                throw new IOException("unknown LZ4 block method");
            }
            if ((Xxh32.hash(block, 0, olen, SEED) & 0x0FFFFFFF) != check) throw new IOException("LZ4 checksum mismatch");
            out.write(block, 0, olen);
            p += clen;
        }
        if (p != end) throw new IOException("trailing bytes after LZ4 stream");
        return out.toByteArray();
    }

    private static void decompressBlock(byte[] s, int sp, int sEnd, byte[] d) throws IOException {
        int dp = 0, dEnd = d.length;
        try {
            while (true) {
                int token = s[sp++] & 0xFF;
                int lit = token >>> 4;
                if (lit == 15) { int b; do { b = s[sp++] & 0xFF; lit += b; } while (b == 255); }
                if (lit < 0 || lit > sEnd - sp || lit > dEnd - dp) throw new IOException("LZ4 literal overrun");
                System.arraycopy(s, sp, d, dp, lit);
                sp += lit; dp += lit;
                if (dp == dEnd) break;
                if (sp + 2 > sEnd) throw new IOException("LZ4 truncated offset");
                int offset = (s[sp] & 0xFF) | (s[sp + 1] & 0xFF) << 8;
                sp += 2;
                int ml = token & 15;
                if (ml == 15) { int b; do { b = s[sp++] & 0xFF; ml += b; } while (b == 255); }
                ml += 4;
                if (offset == 0 || offset > dp || ml < 0 || ml > dEnd - dp) throw new IOException("LZ4 bad match");
                for (int i = 0; i < ml; i++, dp++) d[dp] = d[dp - offset];
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            throw new IOException("LZ4 overrun", e);
        }
        if (sp != sEnd) throw new IOException("LZ4 block has trailing data");
    }

    private static int le32(byte[] b, int p) {
        return (b[p] & 0xFF) | (b[p + 1] & 0xFF) << 8 | (b[p + 2] & 0xFF) << 16 | (b[p + 3] & 0xFF) << 24;
    }
}
