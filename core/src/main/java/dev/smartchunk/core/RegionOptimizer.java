package dev.smartchunk.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;

/**
 * Rewrites one Anvil region file (.mca) into a smaller, fully vanilla-compatible one.
 *
 * <p>What it does (and only this):
 * <ul>
 *   <li>re-encodes zlib/LZ4/uncompressed chunks as maximally-compressed zlib (Zopfli) when that saves at least one 4 KiB sector;</li>
 *   <li>packs sectors contiguously, removing free-space gaps and trailing slack;</li>
 *   <li>copies every other chunk (external .mcc stubs, unknown compression, malformed chunks) byte-for-byte.</li>
 * </ul>
 * The decompressed chunk bytes are never parsed or altered. Output goes to a temporary file; {@link #verify}
 * independently re-reads both files and compares every chunk before anything may replace the original.
 */
public final class RegionOptimizer {
    public static final int SECTOR = 4096;
    private static final int HEADER_SECTORS = 2;

    public enum Status { OPTIMIZED, NO_GAIN, SKIPPED_EMPTY, SKIPPED_INVALID, CANCELLED }

    public static final class Result {
        public Status status;
        public long bytesBefore, bytesAfter;
        public int chunks, recompressed, copiedVerbatim, malformed;
        public String message = "";
        public long savedBytes() { return bytesBefore - bytesAfter; }
    }

    private RegionOptimizer() {}

    static int sectorsFor(int bodyLen) { return (4 + bodyLen + SECTOR - 1) / SECTOR; }

    /** Builds an optimized copy of {@code src} at {@code dst} (created/overwritten). Never modifies {@code src}. */
    public static Result prepare(Path src, Path dst, int zopfliIterations, long minSavedBytes,
                                 ExecutorService pool, BooleanSupplier cancelled) throws IOException {
        return prepare(src, dst, zopfliIterations, minSavedBytes, pool, cancelled, null);
    }

    /** Called after each chunk with this region's running totals. */
    interface ChunkProgress { void update(long doneBytes, int chunks, long savedBytes); }

    static Result prepare(Path src, Path dst, int zopfliIterations, long minSavedBytes,
                          ExecutorService pool, BooleanSupplier cancelled, ChunkProgress progress) throws IOException {
        Result res = new Result();
        try (FileChannel in = FileChannel.open(src, StandardOpenOption.READ)) {
            long size = in.size();
            res.bytesBefore = size;
            if (size == 0) { res.status = Status.SKIPPED_EMPTY; return res; }
            if (size < HEADER_SECTORS * SECTOR) return invalid(res, "file shorter than region header");
            ByteBuffer hdr = ByteBuffer.allocate(HEADER_SECTORS * SECTOR);
            readFully(in, hdr, 0);
            long fileSectors = (size + SECTOR - 1) / SECTOR;

            List<int[]> entries = new ArrayList<>(); // {slot, sectorOffset, sectorCount}
            for (int i = 0; i < 1024; i++) {
                int v = hdr.getInt(i * 4);
                if (v == 0) continue;
                int off = v >>> 8, cnt = v & 0xFF;
                if (off < HEADER_SECTORS || cnt == 0 || off + (long) cnt > fileSectors) return invalid(res, "chunk " + i + " has an out-of-range sector location");
                entries.add(new int[]{i, off, cnt});
            }
            if (entries.isEmpty()) { res.status = Status.SKIPPED_EMPTY; res.message = "no chunks"; return res; }
            entries.sort((a, b) -> Integer.compare(a[1], b[1]));
            for (int i = 1; i < entries.size(); i++)
                if (entries.get(i - 1)[1] + entries.get(i - 1)[2] > entries.get(i)[1]) return invalid(res, "overlapping chunk sectors");

            int[] newLoc = new int[1024];
            int nextSector = HEADER_SECTORS;
            long doneBytes = 0;
            int batch = pool == null ? 1 : 128; // several per worker, so few sit idle at the end of a batch
            try (FileChannel out = FileChannel.open(dst, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE, StandardOpenOption.READ)) {
                out.position((long) HEADER_SECTORS * SECTOR);
                for (int base = 0; base < entries.size(); base += batch) {
                    int end = Math.min(entries.size(), base + batch);
                    List<Future<byte[]>> futures = new ArrayList<>();
                    List<byte[]> records = new ArrayList<>();
                    for (int k = base; k < end; k++) {
                        int[] e = entries.get(k);
                        byte[] rec = readChunkRecord(in, e[1], e[2]);
                        records.add(rec);
                        if (pool != null) futures.add(pool.submit(() -> plan(rec, e[2], zopfliIterations)));
                    }
                    for (int k = base; k < end; k++) {
                        if (cancelled != null && cancelled.getAsBoolean()) { out.close(); Files.deleteIfExists(dst); res.status = Status.CANCELLED; return res; }
                        int[] e = entries.get(k);
                        byte[] planned;
                        try {
                            planned = pool == null ? plan(records.get(k - base), e[2], zopfliIterations) : futures.get(k - base).get();
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw new IOException("interrupted", ie);
                        } catch (ExecutionException ee) {
                            throw new IOException("chunk planning failed", ee.getCause());
                        }
                        // planned[0]: 0 = verbatim body, 1 = recompressed, 2 = malformed (raw sectors)
                        byte kind = planned[0];
                        int payloadLen = planned.length - 1;
                        int sectors = kind == 2 ? payloadLen / SECTOR : sectorsFor(payloadLen);
                        ByteBuffer wb = ByteBuffer.allocate(sectors * SECTOR);
                        if (kind == 2) wb.put(planned, 1, payloadLen);
                        else { wb.putInt(payloadLen); wb.put(planned, 1, payloadLen); }
                        wb.clear(); // write the whole sector-padded buffer (zero padding included)
                        while (wb.hasRemaining()) out.write(wb);
                        newLoc[e[0]] = (nextSector << 8) | sectors;
                        nextSector += sectors;
                        res.chunks++;
                        if (kind == 1) res.recompressed++; else if (kind == 0) res.copiedVerbatim++; else res.malformed++;
                        doneBytes += (long) e[2] * SECTOR;
                        if (progress != null) progress.update(doneBytes, res.chunks, doneBytes - (long) (nextSector - HEADER_SECTORS) * SECTOR);
                    }
                }
                ByteBuffer nh = ByteBuffer.allocate(HEADER_SECTORS * SECTOR);
                for (int i = 0; i < 1024; i++) nh.putInt(newLoc[i]);
                for (int i = 0; i < 1024; i++) nh.putInt(hdr.getInt(4096 + i * 4)); // timestamps preserved exactly
                nh.flip();
                out.position(0);
                while (nh.hasRemaining()) out.write(nh);
                out.force(true);
                res.bytesAfter = out.size();
            }
        }
        if (res.bytesAfter + minSavedBytes > res.bytesBefore) {
            Files.deleteIfExists(dst);
            res.status = Status.NO_GAIN;
        } else {
            res.status = Status.OPTIMIZED;
        }
        return res;
    }

    private static Result invalid(Result r, String why) { r.status = Status.SKIPPED_INVALID; r.message = why; return r; }

    /** Reads a chunk's sectors. Returns [kind-agnostic] raw bytes: either 4+len bytes (well-formed) or full sectors (malformed, prefixed marker via length). */
    private static byte[] readChunkRecord(FileChannel in, int off, int cnt) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(cnt * SECTOR);
        readFully(in, b, (long) off * SECTOR);
        return b.array();
    }

    /**
     * Decides what to write for one chunk. Returns [kind, payload...]:
     * kind 0 = original body (type byte + data) copied verbatim, 1 = recompressed body, 2 = raw sectors (malformed chunk).
     */
    static byte[] plan(byte[] sectorsData, int cnt, int zopfliIterations) {
        ByteBuffer bb = ByteBuffer.wrap(sectorsData);
        int len = bb.getInt(0);
        if (len < 1 || len > sectorsData.length - 4) return tag(2, sectorsData, 0, sectorsData.length);
        int type = sectorsData[4] & 0xFF;
        int origNeeded = sectorsFor(len);
        byte[] verbatim = tag(0, sectorsData, 4, len);
        if (origNeeded <= 1 || !ChunkCodec.canDecode(type)) return verbatim; // nothing to gain, or not ours to touch
        try {
            byte[] raw = ChunkCodec.decode(type, sectorsData, 5, len - 1);
            byte[] z = ChunkCodec.deflate9(raw);
            // shortcut: Zopfli runs only if shaving 20% off the best size so far could free another sector; raise it if wins are missed.
            int best = Math.min(len, 1 + z.length), lastUsed = 4 + best - (sectorsFor(best) - 1) * SECTOR;
            if (zopfliIterations > 0 && sectorsFor(best) > 1 && lastUsed <= best * 0.20) z = ChunkCodec.compressBest(raw, zopfliIterations);
            if (sectorsFor(1 + z.length) >= origNeeded) return verbatim;
            // self-check before it can ever be used
            if (!Arrays.equals(ChunkCodec.inflateStrict(z, 0, z.length), raw)) return verbatim;
            byte[] r = new byte[2 + z.length];
            r[0] = 1; r[1] = ChunkCodec.ZLIB;
            System.arraycopy(z, 0, r, 2, z.length);
            return r;
        } catch (IOException | RuntimeException ex) {
            return verbatim; // undecodable => untouched
        }
    }

    private static byte[] tag(int kind, byte[] src, int off, int len) {
        byte[] r = new byte[len + 1];
        r[0] = (byte) kind;
        System.arraycopy(src, off, r, 1, len);
        return r;
    }

    /**
     * Independent verification of {@code optimized} against {@code original}. Throws IOException on ANY difference
     * in chunk content, chunk presence, timestamps or layout.
     */
    public static void verify(Path original, Path optimized) throws IOException { verify(original, optimized, null); }

    /** Thrown when verification is abandoned because the caller asked to stop; nothing has been replaced. */
    public static final class Cancelled extends IOException { Cancelled() { super("cancelled"); } }

    public static void verify(Path original, Path optimized, BooleanSupplier cancelled) throws IOException {
        try (FileChannel a = FileChannel.open(original, StandardOpenOption.READ);
             FileChannel b = FileChannel.open(optimized, StandardOpenOption.READ)) {
            long sa = a.size(), sb = b.size();
            if (sb % SECTOR != 0 || sb < HEADER_SECTORS * SECTOR) throw new IOException("optimized file is not sector aligned");
            ByteBuffer ha = ByteBuffer.allocate(8192), hb = ByteBuffer.allocate(8192);
            readFully(a, ha, 0); readFully(b, hb, 0);
            for (int i = 0; i < 1024; i++)
                if (ha.getInt(4096 + i * 4) != hb.getInt(4096 + i * 4)) throw new IOException("timestamp mismatch at slot " + i);
            long aSectors = (sa + SECTOR - 1) / SECTOR, bSectors = sb / SECTOR;
            int expectNext = HEADER_SECTORS;
            List<int[]> layout = new ArrayList<>();
            for (int i = 0; i < 1024; i++) {
                int va = ha.getInt(i * 4), vb = hb.getInt(i * 4);
                if ((va == 0) != (vb == 0)) throw new IOException("chunk presence mismatch at slot " + i);
                if (vb != 0) layout.add(new int[]{i, vb >>> 8, vb & 0xFF});
            }
            layout.sort((x, y) -> Integer.compare(x[1], y[1]));
            for (int[] l : layout) {
                if (l[1] != expectNext || l[2] == 0) throw new IOException("optimized layout not contiguous");
                expectNext += l[2];
            }
            if (expectNext != bSectors) throw new IOException("optimized file has unexpected size");
            for (int i = 0; i < 1024; i++) {
                int va = ha.getInt(i * 4), vb = hb.getInt(i * 4);
                if (va == 0) continue;
                if (cancelled != null && cancelled.getAsBoolean()) throw new Cancelled();
                int oa = va >>> 8, ca = va & 0xFF, ob = vb >>> 8, cb = vb & 0xFF;
                if (oa < HEADER_SECTORS || oa + (long) ca > aSectors) throw new IOException("original changed during optimization");
                byte[] ra = readChunkRecord(a, oa, ca), rb = readChunkRecord(b, ob, cb);
                compareChunk(i, ra, rb);
            }
        }
    }

    private static void compareChunk(int slot, byte[] ra, byte[] rb) throws IOException {
        int la = ByteBuffer.wrap(ra).getInt(0), lb = ByteBuffer.wrap(rb).getInt(0);
        boolean badA = la < 1 || la > ra.length - 4, badB = lb < 1 || lb > rb.length - 4;
        if (badA || badB) {
            if (!(badA && badB) || !Arrays.equals(ra, rb)) throw new IOException("malformed chunk not preserved at slot " + slot);
            return;
        }
        if (la == lb && Arrays.equals(ra, 4, 4 + la, rb, 4, 4 + lb)) return; // identical bytes decode identically
        int ta = ra[4] & 0xFF, tb = rb[4] & 0xFF;
        if (ChunkCodec.canDecode(ta) && ChunkCodec.canDecode(tb)) {
            byte[] da, db;
            try {
                da = ChunkCodec.decode(ta, ra, 5, la - 1);
            } catch (IOException e) {
                // original undecodable: new one must be a byte-identical copy
                if (la != lb || !Arrays.equals(ra, 0, 4 + la, rb, 0, 4 + lb)) throw new IOException("undecodable chunk not preserved at slot " + slot);
                return;
            }
            db = ChunkCodec.decode(tb, rb, 5, lb - 1);
            if (!Arrays.equals(da, db)) throw new IOException("decoded chunk data differs at slot " + slot);
        } else {
            if (la != lb || !Arrays.equals(ra, 0, 4 + la, rb, 0, 4 + lb)) throw new IOException("verbatim chunk differs at slot " + slot);
        }
    }

    private static void readFully(FileChannel ch, ByteBuffer buf, long pos) throws IOException {
        while (buf.hasRemaining()) {
            int n = ch.read(buf, pos);
            if (n < 0) throw new IOException("unexpected end of file");
            pos += n;
        }
    }
}
