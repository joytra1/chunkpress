package dev.smartchunk.core;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/** Dependency-free test + benchmark runner: java -cp ... dev.smartchunk.core.SelfTest <lz4-vector-dir> */
public final class SelfTest {
    static int passed, failed;
    static Path tmpRoot;
    static final List<String> LOG = new ArrayList<>();
    static final WorldOptimizer.Log QUIET = new WorldOptimizer.Log() {
        public void info(String s) { LOG.add(s); } public void warn(String s) { LOG.add("WARN " + s); } };

    static void check(boolean ok, String what) {
        if (ok) passed++; else { failed++; System.out.println("  FAIL: " + what); }
    }

    public static void main(String[] args) throws Exception {
        Path vec = Paths.get(args[0]);
        tmpRoot = Files.createTempDirectory("sco-test");
        try {
            testLz4Vectors(vec);
            testRegionRoundTrip();
            testLz4Region(vec);
            testMalformedAndForeignChunks();
            testBadRegions();
            testWorldLevel();
            testWorldBusyAndCancel();
            testCancelDuringVerifyAndProgress();
            testSkipHeuristic();
            testBackupFolderReady();
            testOptimizerConfigDefaults();
            benchmark();
        } finally {
            deleteTree(tmpRoot);
        }
        System.out.printf("%n%d checks passed, %d failed%n", passed, failed);
        if (failed > 0) System.exit(1);
    }

    // ---------------------------------------------------------------- LZ4
    static void testLz4Vectors(Path vec) throws Exception {
        System.out.println("[LZ4 decoder vs independent reference implementation]");
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(vec, "*.lz4")) {
            for (Path p : ds) {
                String n = p.getFileName().toString().replace(".lz4", "");
                byte[] enc = Files.readAllBytes(p), raw = Files.readAllBytes(vec.resolve(n + ".raw"));
                check(Arrays.equals(ChunkCodec.decode(ChunkCodec.LZ4, enc, 0, enc.length), raw), "lz4 vector " + n);
                // corruption must be detected, never silently decoded
                byte[] bad = enc.clone(); bad[bad.length / 2] ^= 0x5A;
                boolean threw = false;
                try { byte[] r = ChunkCodec.decode(ChunkCodec.LZ4, bad, 0, bad.length); threw = !Arrays.equals(r, raw); } catch (IOException e) { threw = true; }
                check(threw, "lz4 corruption detected " + n);
                boolean trunc = false;
                try { ChunkCodec.decode(ChunkCodec.LZ4, enc, 0, enc.length - 3); } catch (IOException e) { trunc = true; }
                check(trunc, "lz4 truncation detected " + n);
            }
        }
    }

    // ---------------------------------------------------------------- Regions
    static void testRegionRoundTrip() throws Exception {
        System.out.println("[Fragmented zlib region: optimize + verify + vanilla-style read]");
        Path dir = Files.createDirectories(tmpRoot.resolve("rt"));
        Path src = dir.resolve("r.0.0.mca");
        Map<Integer, byte[]> raws = new HashMap<>();
        RegionBuilder rb = new RegionBuilder(new Random(1));
        for (int slot = 0; slot < 1024; slot += 40) {
            byte[] raw = SyntheticChunk.build(slot % 32, slot / 32, slot);
            raws.put(slot, raw);
            rb.add(slot, 2, vanillaZlib(raw), 1_700_000_000 + slot);
        }
        rb.write(src, true);
        Path dst = dir.resolve("out.mca");
        RegionOptimizer.Result r = RegionOptimizer.prepare(src, dst, 5, 0, null, null);
        check(r.status == RegionOptimizer.Status.OPTIMIZED, "status optimized, got " + r.status);
        check(r.bytesAfter < r.bytesBefore, "smaller");
        RegionOptimizer.verify(src, dst);
        for (Map.Entry<Integer, byte[]> e : raws.entrySet()) check(Arrays.equals(vanillaRead(dst, e.getKey()), e.getValue()), "chunk " + e.getKey() + " readable & identical");
        check(Files.size(dst) % 4096 == 0, "sector aligned");
        // timestamps
        ByteBuffer a = ByteBuffer.wrap(Files.readAllBytes(src)), b = ByteBuffer.wrap(Files.readAllBytes(dst));
        boolean ts = true; for (int i = 0; i < 1024; i++) ts &= a.getInt(4096 + 4 * i) == b.getInt(4096 + 4 * i);
        check(ts, "timestamps preserved");
        System.out.printf("  %d chunks: %s -> %s (-%.2f%%)%n", r.chunks, WorldOptimizer.human(r.bytesBefore), WorldOptimizer.human(r.bytesAfter), 100.0 * r.savedBytes() / r.bytesBefore);
        // Idempotence: optimizing the output again must not grow or break it
        Path dst2 = dir.resolve("out2.mca");
        RegionOptimizer.Result r2 = RegionOptimizer.prepare(dst, dst2, 5, 0, null, null);
        check(r2.status == RegionOptimizer.Status.NO_GAIN || r2.bytesAfter <= r2.bytesBefore, "second pass never grows");
        // parallel path gives a valid, equivalent result
        ExecutorService pool = Executors.newFixedThreadPool(4);
        Path dst3 = dir.resolve("out3.mca");
        RegionOptimizer.Result r3 = RegionOptimizer.prepare(src, dst3, 5, 0, pool, null);
        pool.shutdown();
        RegionOptimizer.verify(src, dst3);
        check(r3.bytesAfter == r.bytesAfter, "parallel result identical in size");
    }

    static void testLz4Region(Path vec) throws Exception {
        System.out.println("[Region with LZ4 chunks (type 4)]");
        Path dir = Files.createDirectories(tmpRoot.resolve("lz4"));
        Path src = dir.resolve("r.1.-1.mca");
        RegionBuilder rb = new RegionBuilder(new Random(2));
        Map<Integer, byte[]> raws = new HashMap<>();
        for (int i = 0; i < 6; i++) {
            byte[] raw = Files.readAllBytes(vec.resolve("chunk" + i + ".raw")), enc = Files.readAllBytes(vec.resolve("chunk" + i + ".lz4"));
            raws.put(i * 7, raw);
            rb.add(i * 7, 4, enc, 5000 + i);
        }
        rb.write(src, false);
        Path dst = dir.resolve("o.mca");
        RegionOptimizer.Result r = RegionOptimizer.prepare(src, dst, 5, 0, null, null);
        check(r.status == RegionOptimizer.Status.OPTIMIZED && r.recompressed > 0, "lz4 chunks recompressed (" + r.recompressed + ")");
        RegionOptimizer.verify(src, dst);
        for (Map.Entry<Integer, byte[]> e : raws.entrySet()) check(Arrays.equals(vanillaRead(dst, e.getKey()), e.getValue()), "lz4->zlib chunk " + e.getKey());
        System.out.printf("  %s -> %s (-%.1f%%)%n", WorldOptimizer.human(r.bytesBefore), WorldOptimizer.human(r.bytesAfter), 100.0 * r.savedBytes() / r.bytesBefore);
    }

    static void testMalformedAndForeignChunks() throws Exception {
        System.out.println("[External stubs, unknown compression, corrupt zlib, bad length: preserved byte-for-byte]");
        Path dir = Files.createDirectories(tmpRoot.resolve("foreign"));
        Path src = dir.resolve("r.0.0.mca");
        RegionBuilder rb = new RegionBuilder(new Random(3));
        byte[] good = SyntheticChunk.build(1, 1, 9);
        rb.add(0, 2, vanillaZlib(good), 111);
        rb.add(1, 130, new byte[0], 222);                                   // external (.mcc) stub: 2|0x80
        byte[] custom = new byte[6000]; new Random(9).nextBytes(custom);
        rb.add(2, 127, custom, 333);                                        // unknown/custom compression
        byte[] z = vanillaZlib(SyntheticChunk.build(2, 2, 5)); byte[] corrupt = Arrays.copyOf(z, z.length); corrupt[corrupt.length / 2] ^= 0x77;
        rb.add(3, 2, corrupt, 444);                                         // corrupt zlib stream
        byte[] trailing = Arrays.copyOf(z, z.length + 50);                  // zlib + garbage after stream
        rb.add(4, 2, trailing, 555);
        rb.addRawSectors(5, new byte[]{0x7F, 0x7F, 0x7F, 0x7F, 1, 2, 3}, 2, 666); // malformed length field
        rb.write(src, true);
        Path dst = dir.resolve("o.mca");
        RegionOptimizer.Result r = RegionOptimizer.prepare(src, dst, 3, 0, null, null);
        check(r.status != RegionOptimizer.Status.SKIPPED_INVALID, "region processed, status " + r.status);
        if (Files.exists(dst)) {
            RegionOptimizer.verify(src, dst);
            for (int slot : new int[]{1, 2, 3, 4}) check(Arrays.equals(chunkBody(src, slot), chunkBody(dst, slot)), "slot " + slot + " body byte-identical");
            check(Arrays.equals(rawSectors(src, 5), rawSectors(dst, 5)), "malformed chunk sectors identical");
            check(Arrays.equals(vanillaRead(dst, 0), good), "good chunk still correct");
        }
    }

    static void testBadRegions() throws Exception {
        System.out.println("[Invalid region files are refused, never rewritten]");
        Path dir = Files.createDirectories(tmpRoot.resolve("bad"));
        Path empty = dir.resolve("empty.mca"); Files.write(empty, new byte[0]);
        check(RegionOptimizer.prepare(empty, dir.resolve("e.o"), 1, 0, null, null).status == RegionOptimizer.Status.SKIPPED_EMPTY, "empty file");
        Path tiny = dir.resolve("tiny.mca"); Files.write(tiny, new byte[100]);
        check(RegionOptimizer.prepare(tiny, dir.resolve("t.o"), 1, 0, null, null).status == RegionOptimizer.Status.SKIPPED_INVALID, "tiny file");
        // overlapping sectors
        ByteBuffer b = ByteBuffer.allocate(8192 + 4096 * 3);
        b.putInt(0, (2 << 8) | 2); b.putInt(4, (3 << 8) | 1);
        Path ov = dir.resolve("overlap.mca"); Files.write(ov, b.array());
        check(RegionOptimizer.prepare(ov, dir.resolve("o.o"), 1, 0, null, null).status == RegionOptimizer.Status.SKIPPED_INVALID, "overlapping sectors");
        // pointer beyond EOF
        ByteBuffer c = ByteBuffer.allocate(8192 + 4096); c.putInt(0, (2 << 8) | 5);
        Path eof = dir.resolve("eof.mca"); Files.write(eof, c.array());
        check(RegionOptimizer.prepare(eof, dir.resolve("p.o"), 1, 0, null, null).status == RegionOptimizer.Status.SKIPPED_INVALID, "beyond EOF");
        // no dst written for refused files
        check(!Files.exists(dir.resolve("o.o")) && !Files.exists(dir.resolve("p.o")), "no output for refused files");
    }

    // ---------------------------------------------------------------- World
    static void testWorldLevel() throws Exception {
        System.out.println("[World-level: backup, state, untouched files, idempotence]");
        Path w = makeWorld("w1");
        Path legacyBackup = w.resolve("chunk-optimizer-backup/old-run/region/r.0.0.mca");
        Files.createDirectories(legacyBackup.getParent());
        Files.copy(w.resolve("region/r.0.0.mca"), legacyBackup);
        check(WorldOptimizer.discover(w).contains(legacyBackup),
            "old folder name is treated as ordinary world content, not as a backup folder");
        Map<String, byte[]> before = snapshot(w);
        WorldOptimizer.Summary dry = WorldOptimizer.run(w, cfg(), false, QUIET, null);
        check(dry.optimized > 0 && dry.savedBytes() > 0, "analyze finds savings");
        check(snapshot(w).keySet().equals(before.keySet()), "analyze leaves no extra files");
        for (Map.Entry<String, byte[]> e : snapshot(w).entrySet()) check(Arrays.equals(e.getValue(), before.get(e.getKey())), "analyze did not modify " + e.getKey());

        OptimizerConfig c = cfg();
        WorldOptimizer.Summary s = WorldOptimizer.run(w, c, true, QUIET, null);
        check(s.failed == 0 && s.optimized > 0, "optimize ok (" + s.optimized + " regions, failed " + s.failed + ")");
        Map<String, byte[]> after = snapshot(w);
        check(Arrays.equals(after.get("level.dat"), before.get("level.dat")), "level.dat untouched");
        check(Arrays.equals(after.get("playerdata/p.dat"), before.get("playerdata/p.dat")), "playerdata untouched");
        boolean allIdentical = true, anySmaller = false;
        for (String rel : before.keySet()) {
            if (!rel.endsWith(".mca")) continue;
            Path o = w.resolve(WorldOptimizer.BACKUP_DIR);
            // find backup copy
            Path bk = findBackup(w, rel);
            check(bk != null && Arrays.equals(Files.readAllBytes(bk), before.get(rel)), "backup of " + rel + " equals original");
            for (int slot = 0; slot < 1024; slot++) {
                byte[] x = vanillaReadOrNull(bk, slot), y = vanillaReadOrNull(w.resolve(rel), slot);
                if (!Objects.deepEquals(x, y)) allIdentical = false;
            }
            if (after.get(rel).length < before.get(rel).length) anySmaller = true;
        }
        check(allIdentical, "every chunk of every region identical to the original after optimization");
        check(anySmaller, "files actually got smaller");
        long b0 = before.entrySet().stream().filter(e -> e.getKey().endsWith(".mca")).mapToLong(e -> e.getValue().length).sum();
        long b1 = after.entrySet().stream().filter(e -> e.getKey().endsWith(".mca")).mapToLong(e -> e.getValue().length).sum();
        System.out.printf("  world .mca total: %s -> %s (-%.2f%%)%n", WorldOptimizer.human(b0), WorldOptimizer.human(b1), 100.0 * (b0 - b1) / b0);
        check(!after.keySet().stream().anyMatch(k -> k.endsWith(WorldOptimizer.TMP_SUFFIX)), "no temp files left behind");

        WorldOptimizer.Summary again = WorldOptimizer.run(w, c, true, QUIET, null);
        check(again.optimized == 0 && again.upToDate > 0, "second run skips unchanged regions (upToDate=" + again.upToDate + ")");

        // a region that changed again: only the newest backup is kept
        String rel = "region/r.0.0.mca";
        Path root = w.resolve(WorldOptimizer.BACKUP_DIR), oldRun = root.resolve("20000101-000000");
        try (var runs = Files.list(root)) { Files.move(runs.findFirst().get(), oldRun); }
        Files.write(w.resolve(rel), before.get(rel));
        Files.setLastModifiedTime(w.resolve(rel), java.nio.file.attribute.FileTime.fromMillis(1_800_000_000_000L));
        check(WorldOptimizer.run(w, c, true, QUIET, null).optimized == 1, "changed region is optimized again");
        check(!Files.exists(oldRun.resolve(rel)) && Arrays.equals(Files.readAllBytes(findBackup(w, rel)), before.get(rel)), "only the newest backup of a region is kept");
        check(Files.exists(oldRun.resolve("poi/r.0.0.mca")), "backups of other regions are kept");
        c.zopfliIterations++;
        check(WorldOptimizer.run(w, c, true, QUIET, null).upToDate == 0, "changing the compression setting re-examines every region");

        long freed = WorldOptimizer.purgeBackups(w);
        check(freed > 0 && !Files.exists(w.resolve(WorldOptimizer.BACKUP_DIR))
                && Files.exists(legacyBackup), "purge removes only the recognized backup folder");
    }

    static void testWorldBusyAndCancel() throws Exception {
        System.out.println("[World in use / cancellation / crash leftovers]");
        Path w = makeWorld("w2");
        Map<String, byte[]> before = snapshot(w);
        try (WorldLock held = WorldLock.tryAcquire(w)) {   // simulates a running game holding session.lock
            check(held != null, "test could take lock");
            WorldOptimizer.Summary s = WorldOptimizer.run(w, cfg(), true, QUIET, null);
            check(s.worldBusy && s.optimized == 0, "refuses to touch a world that is open");
            check(!Files.exists(w.resolve(WorldOptimizer.BACKUP_DIR)), "does not create backup folder while world is in use");
        }
        for (Map.Entry<String, byte[]> e : snapshot(w).entrySet())
            if (e.getKey().endsWith(".mca")) check(Arrays.equals(e.getValue(), before.get(e.getKey())), "busy world: " + e.getKey() + " unchanged");
        WorldOptimizer.Summary c = WorldOptimizer.run(w, cfg(), true, QUIET, () -> true);
        check(c.stoppedEarly && c.optimized == 0, "cancel before start does nothing");
        // stale temp from a crashed run is cleaned and never mistaken for data
        Path stale = w.resolve("region/r.0.0.mca" + WorldOptimizer.TMP_SUFFIX); Files.write(stale, new byte[]{1, 2, 3});
        WorldOptimizer.run(w, cfg(), true, QUIET, null);
        check(!Files.exists(stale), "stale temp removed");
    }

    static void testCancelDuringVerifyAndProgress() throws Exception {
        System.out.println("[Cancel mid-run (leave screen closed): originals intact, no temp files; progress reported]");
        // verify() honours the cancel flag
        Path w0 = makeWorld("w3");
        Path src = w0.resolve("region/r.0.0.mca"), tmp = w0.resolve("region/x.tmp");
        RegionOptimizer.prepare(src, tmp, 0, 0, null, null);
        boolean threw = false;
        try { RegionOptimizer.verify(src, tmp, () -> true); } catch (RegionOptimizer.Cancelled e) { threw = true; }
        check(threw, "verify throws Cancelled when asked to stop");
        // cancel at assorted points of a real run: every file is either original or a verified-identical rewrite
        for (int k : new int[]{1, 4, 9, 20, 60}) {
            Path w = makeWorld("w4-" + k);
            Map<String, byte[]> before = snapshot(w);
            int[] polls = {0};
            WorldOptimizer.Summary s = WorldOptimizer.run(w, cfg(), true, QUIET, () -> ++polls[0] > k);
            Map<String, byte[]> after = snapshot(w);
            check(after.keySet().stream().noneMatch(n -> n.endsWith(WorldOptimizer.TMP_SUFFIX)), "cancel@" + k + ": no temp files left");
            long shrunk = 0;
            for (String n : before.keySet()) shrunk += before.get(n).length - after.get(n).length;
            check(s.savedBytes() == shrunk, "cancel@" + k + ": reported saving matches the files on disk");
            boolean ok = true;
            for (Map.Entry<String, byte[]> e : before.entrySet()) {
                if (!e.getKey().endsWith(".mca")) continue;
                Path f = w.resolve(e.getKey());
                if (Arrays.equals(e.getValue(), after.get(e.getKey()))) continue;
                try { // changed => must be a verified-identical rewrite of the original
                    Path orig = Files.createTempFile(tmpRoot, "orig", ".mca"); Files.write(orig, e.getValue());
                    RegionOptimizer.verify(orig, f);
                } catch (IOException ex) { ok = false; }
            }
            check(ok, "cancel@" + k + ": every region file is original or chunk-identical (stoppedEarly=" + s.stoppedEarly + ")");
        }
        // progress callback: monotonic, ends at total, chunk count and saved bytes populated
        Path w = makeWorld("w5");
        long[] last = {-1, 0}; boolean[] mono = {true}; int[] updates = {0};
        WorldOptimizer.Summary s = WorldOptimizer.run(w, cfg(), true, QUIET, null, (done, total, rd, rt, ch, sv) -> {
            if (done < last[0]) mono[0] = false;
            last[0] = done; last[1] = total; updates[0]++;
        });
        check(mono[0] && last[0] == last[1] && last[1] > 0, "progress is monotonic and finishes at total");
        check(updates[0] > s.chunks, "progress moves with every chunk, not just every region");
        // cancelling part-way through a region stops at the next chunk
        int[] polls = {0};
        RegionOptimizer.Result r = RegionOptimizer.prepare(src, tmp, 0, 0, null, () -> ++polls[0] > 3);
        check(r.status == RegionOptimizer.Status.CANCELLED && r.chunks == 3 && !Files.exists(tmp), "cancel takes effect at the next chunk");
        check(s.chunks > 0, "chunk count reported (" + s.chunks + ")");
    }

    static void testSkipHeuristic() throws Exception {
        System.out.println("[Chunk planning: incompressible chunks kept verbatim, weak zlib recompressed]");
        byte[] raw = new byte[5000]; new Random(7).nextBytes(raw); // incompressible => 2 sectors, last one mostly used
        byte[] z = vanillaZlib(raw);
        int len = 1 + z.length;
        ByteBuffer bb = ByteBuffer.allocate(((4 + len) + 4095) / 4096 * 4096);
        bb.putInt(len); bb.put((byte) 2); bb.put(z);
        byte[] planned = RegionOptimizer.plan(bb.array(), bb.capacity() / 4096, 0);
        check(planned[0] == 0, "incompressible zlib chunk kept verbatim");
        check(planned.length - 1 == len, "verbatim body is byte-for-byte the original");

        // stored (level 0) zlib with a nearly full last sector: poorly compressed input must not be skipped
        java.util.zip.Deflater d = new java.util.zip.Deflater(0); d.setInput(new byte[8000]); d.finish();
        byte[] buf = new byte[9000]; int n = d.deflate(buf); d.end();
        ByteBuffer weak = ByteBuffer.allocate(8192); weak.putInt(1 + n); weak.put((byte) 2); weak.put(buf, 0, n);
        check(RegionOptimizer.plan(weak.array(), 2, 0)[0] == 1, "poorly compressed zlib chunk is recompressed");
    }

    static void testBackupFolderReady() throws Exception {
        System.out.println("[Backup folder readiness]");
        Path w = Files.createDirectories(tmpRoot.resolve("backup-ready"));
        Files.write(w.resolve("session.lock"), new byte[]{1});
        OptimizerConfig c = cfg();
        WorldOptimizer.run(w, c, true, QUIET, null);
        check(Files.isDirectory(w.resolve(WorldOptimizer.BACKUP_DIR)), "backup folder is created when an enabled run starts");

        Path noBackupWorld = Files.createDirectories(tmpRoot.resolve("backup-disabled"));
        Files.write(noBackupWorld.resolve("session.lock"), new byte[]{1});
        c.backup = false;
        WorldOptimizer.run(noBackupWorld, c, true, QUIET, null);
        check(!Files.exists(noBackupWorld.resolve(WorldOptimizer.BACKUP_DIR)), "backup-disabled run does not create backup folder");
    }

    static void testOptimizerConfigDefaults() throws Exception {
        System.out.println("[Compression defaults and config migration]");
        Path freshConfig = tmpRoot.resolve("fresh-config/smart-chunk-optimizer.properties");
        OptimizerConfig fresh = OptimizerConfig.load(freshConfig);
        check(fresh.enabled && fresh.backup && fresh.zopfliIterations == 5,
            "new config keeps optimization and backups enabled with Zopfli compression");

        Path oldConfig = tmpRoot.resolve("old-config/smart-chunk-optimizer.properties");
        Files.createDirectories(oldConfig.getParent());
        Files.writeString(oldConfig,
            "# 0 = plain Deflater level 9; higher = smaller files, more CPU (5 is fast; 15+ is slower for a few % more).\n"
                + "enabled=false\nbackup=false\nzopfliIterations=0\n",
            StandardCharsets.UTF_8);
        OptimizerConfig migrated = OptimizerConfig.load(oldConfig);
        check(!migrated.enabled && !migrated.backup && migrated.zopfliIterations == 5,
            "legacy default migrates to Zopfli without changing safety settings");
        Files.writeString(oldConfig, Files.readString(oldConfig).replace("zopfliIterations=5", "zopfliIterations=0"));
        check(OptimizerConfig.load(oldConfig).zopfliIterations == 0, "choosing 0 after migration is respected");

        int auto = Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
        check(fresh.threads == 0 && fresh.workers() == auto && OptimizerConfig.load(freshConfig).threads == 0, "new config uses auto threads");
        Path oldThreads = tmpRoot.resolve("old-threads.properties");
        Files.writeString(oldThreads, "enabled=true\nthreads=2\nminSavedBytes=4096\n");
        check(OptimizerConfig.load(oldThreads).threads == 0 && OptimizerConfig.load(oldThreads).threads == 0, "old default of 2 threads migrates to auto");
        OptimizerConfig.set(oldThreads, "threads", 2);
        check(OptimizerConfig.load(oldThreads).workers() == 2, "choosing 2 threads after migration is respected");
        OptimizerConfig.set(oldThreads, "threads", "auto");
        check(OptimizerConfig.load(oldThreads).workers() == auto, "auto can be chosen again");
        Files.writeString(oldThreads, "threads=8\n");
        check(OptimizerConfig.load(oldThreads).threads == 8, "a customised thread count is kept");

        // settings screen: one key changes, everything else survives; a missing file is created first
        OptimizerConfig.set(oldConfig, "threads", 8);
        OptimizerConfig.set(oldConfig, "backup", true);
        OptimizerConfig edited = OptimizerConfig.load(oldConfig);
        check(edited.threads == 8 && edited.backup && !edited.enabled && edited.zopfliIterations == 0 && Files.readString(oldConfig).startsWith("#"),
            "changing settings keeps the other settings and comments");
        Path missing = tmpRoot.resolve("no-config/smart-chunk-optimizer.properties");
        OptimizerConfig.set(missing, "enabled", false);
        check(!OptimizerConfig.load(missing).enabled && OptimizerConfig.load(missing).backup, "changing a setting creates a missing config");
    }

    // ---------------------------------------------------------------- Benchmark
    static void benchmark() throws Exception {
        System.out.println("[Benchmark on synthetic chunks - NOT real world data; see README]");
        List<byte[]> raws = new ArrayList<>();
        for (int i = 0; i < 12; i++) raws.add(SyntheticChunk.build(i, i * 3, i));
        long rawBytes = 0, vanilla = 0, d9 = 0, z15 = 0;
        List<byte[]> vz = new ArrayList<>(), zz = new ArrayList<>();
        long tz = 0;
        for (byte[] r : raws) {
            rawBytes += r.length;
            byte[] v = vanillaZlib(r); vanilla += v.length; vz.add(v);
            d9 += ChunkCodec.deflate9(r).length;
            long t0 = System.nanoTime();
            byte[] z = ChunkCodec.compressBest(r, 15); tz += System.nanoTime() - t0; z15 += z.length; zz.add(z);
        }
        System.out.printf("  raw %s | vanilla zlib(default) %s | deflate-9 %s (%.1f%% smaller) | zopfli-15 %s (%.1f%% smaller)%n",
            WorldOptimizer.human(rawBytes), WorldOptimizer.human(vanilla), WorldOptimizer.human(d9), 100.0 * (vanilla - d9) / vanilla, WorldOptimizer.human(z15), 100.0 * (vanilla - z15) / vanilla);
        System.out.printf("  zopfli speed: %.2f MB/s of raw chunk data (single thread)%n", rawBytes / 1e6 / (tz / 1e9));
        // decode speed: what the game pays when loading a chunk
        double tv = timeInflate(vz), tzo = timeInflate(zz);
        System.out.printf("  inflate time per chunk: vanilla-written %.3f ms, optimized %.3f ms (ratio %.2fx)%n", tv, tzo, tzo / tv);
    }

    static double timeInflate(List<byte[]> data) throws IOException {
        for (int w = 0; w < 3; w++) for (byte[] d : data) ChunkCodec.inflateStrict(d, 0, d.length);
        long best = Long.MAX_VALUE;
        for (int rep = 0; rep < 7; rep++) {
            long t0 = System.nanoTime();
            for (byte[] d : data) ChunkCodec.inflateStrict(d, 0, d.length);
            best = Math.min(best, System.nanoTime() - t0);
        }
        return best / 1e6 / data.size();
    }

    // ---------------------------------------------------------------- helpers
    static OptimizerConfig cfg() { OptimizerConfig c = new OptimizerConfig(); c.enabled = true; c.zopfliIterations = 3; c.minSavedBytes = 1; return c; }

    static Path makeWorld(String name) throws Exception {
        Path w = Files.createDirectories(tmpRoot.resolve(name));
        Files.write(w.resolve("level.dat"), "level-data-bytes".getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(w.resolve("playerdata")); Files.write(w.resolve("playerdata/p.dat"), new byte[]{9, 8, 7});
        Files.write(w.resolve("session.lock"), new byte[]{(byte) 0xE2, (byte) 0x98, (byte) 0x83});
        Random rnd = new Random(name.hashCode());
        for (String dim : new String[]{"", "DIM-1/", "DIM1/"}) {
            for (String kind : new String[]{"region", "entities", "poi"}) {
                Path d = Files.createDirectories(w.resolve(dim + kind));
                RegionBuilder rb = new RegionBuilder(rnd);
                int n = kind.equals("region") ? 14 : 5;
                for (int i = 0; i < n; i++) {
                    int slot = rnd.nextInt(1024);
                    byte[] raw = SyntheticChunk.build(slot & 31, slot >> 5, rnd.nextInt());
                    rb.add(slot, 2, vanillaZlib(raw), 1_700_000_000 + i);
                }
                rb.write(d.resolve("r.0.0.mca"), true);
            }
        }
        return w;
    }

    static Map<String, byte[]> snapshot(Path w) throws IOException {
        Map<String, byte[]> m = new TreeMap<>();
        try (var s = Files.walk(w)) {
            for (Path p : (Iterable<Path>) s::iterator) if (Files.isRegularFile(p)) m.put(w.relativize(p).toString().replace('\\', '/'), Files.readAllBytes(p));
        }
        m.keySet().removeIf(k -> k.startsWith(WorldOptimizer.BACKUP_DIR + "/")
            || k.equals(WorldOptimizer.STATE_FILE));
        return m;
    }

    static Path findBackup(Path w, String rel) throws IOException {
        Path root = w.resolve(WorldOptimizer.BACKUP_DIR);
        if (!Files.isDirectory(root)) return null;
        try (var s = Files.list(root)) { for (Path run : (Iterable<Path>) s::iterator) { Path c = run.resolve(rel); if (Files.exists(c)) return c; } }
        return null;
    }

    static byte[] vanillaZlib(byte[] raw) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (DeflaterOutputStream d = new DeflaterOutputStream(o, new Deflater(Deflater.DEFAULT_COMPRESSION))) { d.write(raw); }
        return o.toByteArray();
    }

    /** Reads a chunk the way vanilla does (header -> sector -> InflaterInputStream); independent of the optimizer. */
    static byte[] vanillaRead(Path f, int slot) throws IOException {
        byte[] r = vanillaReadOrNull(f, slot);
        if (r == null) throw new IOException("no chunk " + slot);
        return r;
    }

    static byte[] vanillaReadOrNull(Path f, int slot) throws IOException {
        try (FileChannel ch = FileChannel.open(f, StandardOpenOption.READ)) {
            ByteBuffer h = ByteBuffer.allocate(4); ch.read(h, slot * 4L); int v = h.getInt(0);
            if (v == 0) return null;
            ByteBuffer rec = ByteBuffer.allocate((v & 0xFF) * 4096);
            ch.read(rec, (long) (v >>> 8) * 4096);
            int len = rec.getInt(0), type = rec.get(4) & 0xFF;
            if (len < 1 || len > rec.capacity() - 4 || type > 4 || type < 1) return null;
            if (type == 2) {
                try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(rec.array(), 5, len - 1))) { return in.readAllBytes(); }
            }
            return ChunkCodec.decode(type, rec.array(), 5, len - 1);
        }
    }

    static byte[] chunkBody(Path f, int slot) throws IOException {
        try (FileChannel ch = FileChannel.open(f, StandardOpenOption.READ)) {
            ByteBuffer h = ByteBuffer.allocate(4); ch.read(h, slot * 4L); int v = h.getInt(0);
            ByteBuffer rec = ByteBuffer.allocate((v & 0xFF) * 4096); ch.read(rec, (long) (v >>> 8) * 4096);
            return Arrays.copyOfRange(rec.array(), 4, 4 + rec.getInt(0));
        }
    }

    static byte[] rawSectors(Path f, int slot) throws IOException {
        try (FileChannel ch = FileChannel.open(f, StandardOpenOption.READ)) {
            ByteBuffer h = ByteBuffer.allocate(4); ch.read(h, slot * 4L); int v = h.getInt(0);
            ByteBuffer rec = ByteBuffer.allocate((v & 0xFF) * 4096); ch.read(rec, (long) (v >>> 8) * 4096);
            return rec.array();
        }
    }

    static void deleteTree(Path p) throws IOException {
        try (var s = Files.walk(p)) { s.sorted(Comparator.reverseOrder()).forEach(x -> { try { Files.delete(x); } catch (IOException ignored) { } }); }
    }

    /** Builds a region file with deliberate fragmentation (random order, gaps, slack sectors) like a long-lived world. */
    static final class RegionBuilder {
        final Random rnd;
        final List<Object[]> items = new ArrayList<>(); // slot, type, data, ts, rawFlag, sectors
        RegionBuilder(Random r) { rnd = r; }
        void add(int slot, int type, byte[] data, int ts) { items.add(new Object[]{slot, type, data, ts, false, 0}); }
        void addRawSectors(int slot, byte[] rawStart, int sectors, int ts) { items.add(new Object[]{slot, 0, rawStart, ts, true, sectors}); }
        void write(Path out, boolean fragment) throws IOException {
            List<Object[]> order = new ArrayList<>(items);
            if (fragment) Collections.shuffle(order, rnd);
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            ByteBuffer hdr = ByteBuffer.allocate(8192);
            int next = 2;
            for (Object[] it : order) {
                if (fragment && rnd.nextInt(4) == 0) { int gap = 1 + rnd.nextInt(4); body.write(new byte[gap * 4096]); next += gap; }
                byte[] data = (byte[]) it[2];
                byte[] rec;
                int sectors;
                if ((Boolean) it[4]) { sectors = (Integer) it[5]; rec = new byte[sectors * 4096]; System.arraycopy(data, 0, rec, 0, data.length); }
                else {
                    int need = (5 + data.length + 4095) / 4096;
                    sectors = need + (fragment && rnd.nextInt(5) == 0 ? 1 : 0); // sometimes leave a slack sector like real files
                    ByteBuffer bb = ByteBuffer.allocate(sectors * 4096);
                    bb.putInt(1 + data.length); bb.put((byte) (int) (Integer) it[1]); bb.put(data);
                    rec = bb.array();
                }
                body.write(rec);
                hdr.putInt((Integer) it[0] * 4, (next << 8) | sectors);
                hdr.putInt(4096 + (Integer) it[0] * 4, (Integer) it[3]);
                next += sectors;
            }
            if (fragment) body.write(new byte[3 * 4096]); // trailing slack
            try (OutputStream o = Files.newOutputStream(out)) { o.write(hdr.array()); body.writeTo(o); }
        }
    }

    /** Generates plausible Anvil chunk NBT (sections w/ palettes + packed longs, light arrays, heightmaps, biomes). */
    static final class SyntheticChunk {
        static byte[] build(int cx, int cz, int seed) {
            Random rnd = new Random(seed * 31L + cx * 7L + cz);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            DataOutputStream o = new DataOutputStream(bo);
            try {
                o.writeByte(10); o.writeUTF("");
                tagInt(o, "DataVersion", 4000); tagInt(o, "xPos", cx); tagInt(o, "zPos", cz); tagInt(o, "yPos", -4);
                tagStr(o, "Status", "minecraft:full"); tagLong(o, "LastUpdate", 123456789L + seed); tagLong(o, "InhabitedTime", rnd.nextInt(100000));
                int[] height = new int[256];
                double base = 64 + 12 * Math.sin(cx * 0.3) + 9 * Math.cos(cz * 0.25);
                for (int i = 0; i < 256; i++) height[i] = (int) (base + 4 * Math.sin((i & 15) * 0.4 + cx) + 3 * Math.cos((i >> 4) * 0.5 + cz) + rnd.nextInt(2));
                o.writeByte(9); o.writeUTF("sections"); o.writeByte(10); o.writeInt(24);
                String[] pal = {"minecraft:air", "minecraft:stone", "minecraft:dirt", "minecraft:grass_block", "minecraft:water", "minecraft:deepslate",
                    "minecraft:coal_ore", "minecraft:iron_ore", "minecraft:gravel", "minecraft:sand", "minecraft:oak_log", "minecraft:oak_leaves"};
                for (int sy = -4; sy < 20; sy++) {
                    tagByte(o, "Y", sy);
                    o.writeByte(10); o.writeUTF("block_states");
                    o.writeByte(9); o.writeUTF("palette"); o.writeByte(10); o.writeInt(pal.length);
                    for (String p : pal) { tagStr(o, "Name", p); o.writeByte(0); }
                    long[] packed = new long[256]; // 4096 * 4 bits / 64
                    for (int i = 0; i < 4096; i++) {
                        int x = i & 15, z = (i >> 4) & 15, y = i >> 8, wy = sy * 16 + y, h = height[z * 16 + x], id;
                        if (wy > h) id = wy < 62 ? 4 : 0;
                        else if (wy == h) id = wy < 63 ? 9 : 3;
                        else if (wy > h - 4) id = 2;
                        else if (wy < 0) id = rnd.nextInt(40) == 0 ? 7 : 5;
                        else id = rnd.nextInt(60) == 0 ? 6 : (rnd.nextInt(200) == 0 ? 8 : 1);
                        if (wy > h && wy < h + 6 && x > 5 && x < 9 && z > 5 && z < 9 && cx % 3 == 0) id = rnd.nextBoolean() ? 10 : 11;
                        packed[i >> 4] |= (long) id << ((i & 15) * 4);
                    }
                    tagLongArray(o, "data", packed);
                    o.writeByte(0);
                    o.writeByte(10); o.writeUTF("biomes"); o.writeByte(9); o.writeUTF("palette"); o.writeByte(8); o.writeInt(1); o.writeUTF("minecraft:plains"); o.writeByte(0);
                    byte[] bl = new byte[2048], sl = new byte[2048];
                    for (int i = 0; i < 2048; i++) { sl[i] = (byte) (sy * 16 > height[(i * 2) & 255] ? 0xFF : (rnd.nextInt(8) == 0 ? rnd.nextInt(256) : 0)); bl[i] = (byte) (rnd.nextInt(30) == 0 ? rnd.nextInt(256) : 0); }
                    tagByteArray(o, "BlockLight", bl); tagByteArray(o, "SkyLight", sl);
                    o.writeByte(0);
                }
                o.writeByte(10); o.writeUTF("Heightmaps");
                for (String n : new String[]{"MOTION_BLOCKING", "WORLD_SURFACE", "OCEAN_FLOOR"}) {
                    long[] hm = new long[37]; for (int i = 0; i < 256; i++) hm[i / 7] |= (long) (height[i] + 64) << ((i % 7) * 9);
                    tagLongArray(o, n, hm);
                }
                o.writeByte(0);
                o.writeByte(9); o.writeUTF("block_entities"); o.writeByte(10); o.writeInt(rnd.nextInt(4));
                // (count may be nonzero with no payload - this is only compressibility test data, not parsed by the optimizer)
                o.writeByte(0);
            } catch (IOException e) { throw new UncheckedIOException(e); }
            return bo.toByteArray();
        }
        static void tagInt(DataOutputStream o, String n, int v) throws IOException { o.writeByte(3); o.writeUTF(n); o.writeInt(v); }
        static void tagLong(DataOutputStream o, String n, long v) throws IOException { o.writeByte(4); o.writeUTF(n); o.writeLong(v); }
        static void tagByte(DataOutputStream o, String n, int v) throws IOException { o.writeByte(1); o.writeUTF(n); o.writeByte(v); }
        static void tagStr(DataOutputStream o, String n, String v) throws IOException { o.writeByte(8); o.writeUTF(n); o.writeUTF(v); }
        static void tagLongArray(DataOutputStream o, String n, long[] v) throws IOException { o.writeByte(12); o.writeUTF(n); o.writeInt(v.length); for (long l : v) o.writeLong(l); }
        static void tagByteArray(DataOutputStream o, String n, byte[] v) throws IOException { o.writeByte(7); o.writeUTF(n); o.writeInt(v.length); o.write(v); }
    }
}
