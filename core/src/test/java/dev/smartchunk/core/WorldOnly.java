package dev.smartchunk.core;
public final class WorldOnly {
    public static void main(String[] a) throws Exception {
        SelfTest.tmpRoot = java.nio.file.Files.createTempDirectory("sco-w");
        long t0 = System.currentTimeMillis();
        SelfTest.testWorldLevel();
        System.out.println("world-level done in " + (System.currentTimeMillis() - t0) / 1000 + "s; passed=" + SelfTest.passed + " failed=" + SelfTest.failed);
        SelfTest.testWorldBusyAndCancel();
        System.out.println("busy/cancel done; passed=" + SelfTest.passed + " failed=" + SelfTest.failed);
    }
}
