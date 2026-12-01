package com.vstory.hook.coloros.gallery3d.target;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.enums.MatchType;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * 按形状定位宿主方法（S2）：只给「包 + 参数/返回类型 + static（可再加体内字符串）」，不给名字。
 *
 * <p>两件事 DexKit 不替调用方做：so 必须自己 {@code System.loadLibrary("dexkit")}（源码里没有任何
 * loadLibrary，不先加载则 nativeInit 直接 UnsatisfiedLinkError）；以及 so 得能被找到 —— LSPosed 把
 * {@code 模块.apk!/lib/<abi>} 放进模块 classloader 的 librarySearchPath，但按 {@code Process.is64Bit()}
 * 只取一侧 ABI，故 APK 必须同时打 arm64-v8a 与 armeabi-v7a，否则 32 位进程一侧永远是空的。
 *
 * <p>实测 16.50.46：dexNum=17，memory 模式建 bridge 冷 239ms / 热 ~80ms，apk 路径模式慢 2~3 倍但同样可用，
 * 故 memory 失败即回退 apk 路径。
 */
public final class DexFinder {

    public interface Log {
        void log(String msg);
    }

    /** 进程内只建一次；null 表示本进程 DexKit 用不了（已记原因，不再重试）。 */
    private static DexKitBridge sBridge;
    private static boolean sTried;

    private DexFinder() {}

    private static synchronized DexKitBridge bridge(ClassLoader cl, Log log) {
        if (sBridge != null || sTried) {
            return sBridge;
        }
        sTried = true;
        long t0 = System.currentTimeMillis();
        try {
            System.loadLibrary("dexkit");
        } catch (Throwable e) {
            log.log("dexkit: loadLibrary FAILED: " + e);
            return null;
        }
        for (boolean memory : new boolean[]{true, false}) {
            try {
                sBridge = DexKitBridge.create(cl, memory);
                log.log("dexkit: ready memory=" + memory + " dexNum=" + sBridge.getDexNum()
                        + " " + (System.currentTimeMillis() - t0) + "ms");
                return sBridge;
            } catch (Throwable e) {
                log.log("dexkit: create(memory=" + memory + ") FAILED: " + e);
            }
        }
        return null;
    }

    /**
     * 命中唯一才返回；0 个或多义都返回 null 并打清单（宁可让上层记 FAIL，也不 hook 到错误代码）。
     *
     * <p>三版实测该形状在全 dex 里都只有一个（14.70.3 {@code n46#a} / 16.50.46 {@code xpq#a} /
     * 17.24.84 {@code p9u#a}，均 {@code com.oplus.aiunit.vision} 包下 public static），故 0/多义
     * 只可能是大改版，此时列候选交人工，不做二次猜测。
     */
    public static Method findByShape(ClassLoader cl, HookTargets.Target t, Log log) {
        DexKitBridge b = bridge(cl, log);
        if (b == null || t.dexPackages == null) {
            return null;
        }
        try {
            MethodDataList hits = query(b, t);
            if (hits.size() != 1) {
                log.log("dex: " + t.name + " shape hit " + hits.size() + " candidate(s)" + brief(hits));
                return null;
            }
            MethodData md = hits.get(0);
            log.log("dex: " + t.name + " ← " + md.getDeclaredClassName() + "#" + md.getMethodName()
                    + " " + md.getDescriptor());
            return md.getMethodInstance(cl);
        } catch (Throwable e) {
            log.log("dex: " + t.name + " query FAILED: " + e);
            return null;
        }
    }

    private static MethodDataList query(DexKitBridge b, HookTargets.Target t) {
        MethodMatcher mm = MethodMatcher.create()
                .paramTypes(t.params)
                .returnType(t.ret);
        if (t.mustBeStatic) {
            mm.modifiers(Modifier.STATIC, MatchType.Contains);
        }
        if (t.usingStrings != null) {
            mm.usingStrings(t.usingStrings);   // 缺省 Contains、区分大小写
        }
        return b.findMethod(FindMethod.create().searchPackages(t.dexPackages).matcher(mm));
    }

    private static String brief(MethodDataList list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(list.size(), 8); i++) {
            MethodData d = list.get(i);
            sb.append(" | ").append(d.getDeclaredClassName()).append('#').append(d.getMethodName());
        }
        return sb.toString();
    }
}
