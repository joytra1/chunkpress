package dev.smartchunk.core;

/** Minimal XXHash32 (needed to validate Minecraft's LZ4 block-stream checksums). */
final class Xxh32 {
    private static final int P1 = 0x9E3779B1, P2 = 0x85EBCA77, P3 = 0xC2B2AE3D, P4 = 0x27D4EB2F, P5 = 0x165667B1;

    private Xxh32() {}

    static int hash(byte[] b, int off, int len, int seed) {
        int end = off + len, h;
        int p = off;
        if (len >= 16) {
            int v1 = seed + P1 + P2, v2 = seed + P2, v3 = seed, v4 = seed - P1;
            int limit = end - 16;
            do {
                v1 = round(v1, le32(b, p)); p += 4;
                v2 = round(v2, le32(b, p)); p += 4;
                v3 = round(v3, le32(b, p)); p += 4;
                v4 = round(v4, le32(b, p)); p += 4;
            } while (p <= limit);
            h = Integer.rotateLeft(v1, 1) + Integer.rotateLeft(v2, 7) + Integer.rotateLeft(v3, 12) + Integer.rotateLeft(v4, 18);
        } else {
            h = seed + P5;
        }
        h += len;
        while (p + 4 <= end) {
            h += le32(b, p) * P3;
            h = Integer.rotateLeft(h, 17) * P4;
            p += 4;
        }
        while (p < end) {
            h += (b[p] & 0xFF) * P5;
            h = Integer.rotateLeft(h, 11) * P1;
            p++;
        }
        h ^= h >>> 15; h *= P2; h ^= h >>> 13; h *= P3; h ^= h >>> 16;
        return h;
    }

    private static int round(int acc, int in) {
        return Integer.rotateLeft(acc + in * P2, 13) * P1;
    }

    private static int le32(byte[] b, int p) {
        return (b[p] & 0xFF) | (b[p + 1] & 0xFF) << 8 | (b[p + 2] & 0xFF) << 16 | (b[p + 3] & 0xFF) << 24;
    }
}
