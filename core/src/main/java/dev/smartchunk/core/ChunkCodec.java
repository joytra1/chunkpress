package dev.smartchunk.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import ru.eustas.zopfli.Options;
import ru.eustas.zopfli.Zopfli;

/**
 * Chunk payload compression. Only formats that vanilla writes/reads are handled:
 * 2 = zlib, 3 = none, 4 = LZ4 (1.20.5+). Everything else is left byte-for-byte untouched by callers.
 */
public final class ChunkCodec {
    public static final int ZLIB = 2, NONE = 3, LZ4 = 4;
    /** Sanity cap on a single decompressed chunk (vanilla chunks are well under 16 MiB). */
    public static final int MAX_RAW = 128 << 20;

    private ChunkCodec() {}

    public static boolean canDecode(int type) {
        return type == ZLIB || type == NONE || type == LZ4;
    }

    /** Decodes a chunk payload. Throws if anything is irregular (incl. trailing bytes). */
    public static byte[] decode(int type, byte[] d, int off, int len) throws IOException {
        switch (type) {
            case NONE: {
                byte[] r = new byte[len];
                System.arraycopy(d, off, r, 0, len);
                return r;
            }
            case LZ4:
                return Lz4BlockStream.decode(d, off, len, MAX_RAW);
            case ZLIB:
                return inflateStrict(d, off, len);
            default:
                throw new IOException("unsupported compression type " + type);
        }
    }

    /** Strict zlib inflate: stream must terminate cleanly and consume every input byte. */
    public static byte[] inflateStrict(byte[] d, int off, int len) throws IOException {
        Inflater inf = new Inflater();
        try {
            inf.setInput(d, off, len);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, len * 4));
            byte[] buf = new byte[1 << 16];
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) throw new IOException("truncated or dictionary-based zlib stream");
                out.write(buf, 0, n);
                if (out.size() > MAX_RAW) throw new IOException("zlib output too large");
            }
            if (inf.getRemaining() != 0) throw new IOException("trailing bytes after zlib stream");
            return out.toByteArray();
        } catch (DataFormatException e) {
            throw new IOException("corrupt zlib data", e);
        } finally {
            inf.end();
        }
    }

    /** Smallest zlib encoding we can produce: Zopfli, falling back to Deflater level 9 if Zopfli is larger/fails. */
    public static byte[] compressBest(byte[] raw, int zopfliIterations) {
        byte[] best = deflate9(raw);
        if (zopfliIterations > 0) {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream(best.length);
                new Zopfli(Math.max(1 << 16, Math.min(raw.length, 4 << 20))).compress(new Options(Options.OutputFormat.ZLIB, Options.BlockSplitting.FIRST, zopfliIterations), raw, out);
                byte[] z = out.toByteArray();
                if (z.length < best.length) best = z;
            } catch (IOException | RuntimeException e) {
                // keep deflate9 result
            }
        }
        return best;
    }

    static byte[] deflate9(byte[] raw) {
        Deflater def = new Deflater(Deflater.BEST_COMPRESSION);
        try {
            def.setInput(raw);
            def.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length / 3 + 64);
            byte[] buf = new byte[1 << 16];
            while (!def.finished()) out.write(buf, 0, def.deflate(buf));
            return out.toByteArray();
        } finally {
            def.end();
        }
    }
}
