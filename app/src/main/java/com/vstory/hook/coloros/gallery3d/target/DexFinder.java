package com.vstory.hook.coloros.gallery3d.target;

import org.luckypray.dexkit.DexKitBridge;

/**
 * DexKit 接入层（S2）。P1 阶段只有探针，不参与定位。
 *
 * <p>两件事 DexKit 不替调用方做：so 必须自己 {@code System.loadLibrary("dexkit")}（源码里没有任何
 * loadLibrary，不先加载则 nativeInit 直接 UnsatisfiedLinkError）；以及 so 得能被找到 —— LSPosed 把
 * {@code 模块.apk!/lib/<abi>} 放进模块 classloader 的 librarySearchPath，但按 {@code Process.is64Bit()}
 * 只取一侧 ABI，故 APK 必须同时打 arm64-v8a 与 armeabi-v7a，否则 32 位进程一侧永远是空的。
 */
public final class DexFinder {

    public interface Reporter {
        void log(String msg);
    }

    private DexFinder() {}

    /** 后台跑：dex 扫描是秒级开销，同步做会把相册启动拖慢。 */
    public static void probeAsync(ClassLoader cl, Reporter r) {
        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            try {
                System.loadLibrary("dexkit");
                r.log("dexkit: so loaded in " + (System.currentTimeMillis() - t0) + "ms");
            } catch (Throwable e) {
                r.log("dexkit: loadLibrary FAILED: " + e);
                return;
            }
            measure(cl, true, r);
            measure(cl, false, r);
        }, "dexkit-probe").start();
    }

    private static void measure(ClassLoader cl, boolean useMemoryDexFile, Reporter r) {
        long t0 = System.currentTimeMillis();
        try (DexKitBridge bridge = DexKitBridge.create(cl, useMemoryDexFile)) {
            r.log("dexkit: create(memory=" + useMemoryDexFile + ") OK dexNum=" + bridge.getDexNum()
                    + " " + (System.currentTimeMillis() - t0) + "ms");
        } catch (Throwable e) {
            r.log("dexkit: create(memory=" + useMemoryDexFile + ") FAILED: " + e);
        }
    }
}
