package com.vstory.hook.coloros.gallery3d.target;

import java.util.HashMap;

/**
 * 需要跨版本定位的宿主目标：只声明「要找什么形状的东西」，不写死某一版的混淆名。
 *
 * <p>三版（14.70.3 / 16.50.46 / 17.24.84）实测：NomediaScanner 的骨架完全没变，变的只有类名
 * （{@code n46 → xpq → p9u}）与入口方法名（{@code l → j → i}）。因此定位条件以结构为主，两者都由
 * {@link DexFinder} 按「包 + 形状（+ 字符串）」搜出；{@code methods}/{@code classes} 里的名字候选
 * 只在 DexKit 不可用时兜底。
 *
 * <p>16.50.46 复核（本机 base.apk）：{@code xpq} = 单例 {@code b()} + 判定 {@code a(...)Z}；
 * {@code vpq}/{@code wpq} 是它的两个 Runnable，{@code vpq#run} 里才带着
 * "NomediaScanner.startNomediaCheckTask" 字符串。16.50.8 用的 {@code iyq/gyq} 不在此表内 ——
 * 那是更早的混淆名，当前候选只收已验证的形状。
 */
public final class HookTargets {

    /** 类名三版不变，方法名每版变。 */
    public static final String ENTRY_CLASS =
            "com.oplus.gallery.framework.abilities.mediadbsync.MediaDBSyncDM";

    /** 入口类所在包：dex 定位只扫这一个包（aiunit 包里另有同名串，扫全 dex 会多义）。 */
    public static final String ENTRY_PACKAGE =
            "com.oplus.gallery.framework.abilities.mediadbsync";

    /**
     * 入口方法体内必然出现的日志串（三版都是 {@code "startNomediaCheckTask, done count is "}）。
     * 用前缀即可 —— 后缀带计数，属日志文案，不参与定位。
     */
    public static final String ENTRY_LOG_STRING = "startNomediaCheckTask";

    /** 包名三版不变，类名每版变。 */
    public static final String SCANNER_PACKAGE = "com.oplus.aiunit.vision";

    private HookTargets() {}

    /** 一个待定位的方法：名字可以有多组候选，形状必须严丝合缝。 */
    public static final class Target {
        public final String name;
        public final String[] classes;
        /** null 表示在类内按形状唯一匹配（类名也未知时必须这么找）。 */
        public final String[] methods;
        public final Class<?>[] params;
        public final Class<?> ret;
        public final boolean mustBeStatic;
        /** DexKit 按「包 + 形状」搜索的包前缀；null = 不做 dex 定位，只走名字候选。 */
        public final String[] dexPackages;
        /** 方法体内必须含的字符串（DexKit Contains 匹配）；null = 不按字符串筛。 */
        public final String[] usingStrings;

        Target(String name, String[] classes, String[] methods,
               Class<?>[] params, Class<?> ret, boolean mustBeStatic) {
            this(name, classes, methods, params, ret, mustBeStatic, null, null);
        }

        Target(String name, String[] classes, String[] methods, Class<?>[] params,
               Class<?> ret, boolean mustBeStatic, String[] dexPackages) {
            this(name, classes, methods, params, ret, mustBeStatic, dexPackages, null);
        }

        Target(String name, String[] classes, String[] methods, Class<?>[] params, Class<?> ret,
               boolean mustBeStatic, String[] dexPackages, String[] usingStrings) {
            this.name = name;
            this.classes = classes;
            this.methods = methods;
            this.params = params;
            this.ret = ret;
            this.mustBeStatic = mustBeStatic;
            this.dexPackages = dexPackages;
            this.usingStrings = usingStrings;
        }
    }

    /**
     * ① nomedia 任务入口（{@code startNomediaCheckTask}）。
     *
     * <p>三版静态实测（base.apk 全 dex，{@link #ENTRY_PACKAGE} 包内筛「无参 void + 体内含
     * {@link #ENTRY_LOG_STRING}」）：每版都只有一个命中，正是入口 —— 14.70.3 {@code l()} /
     * 16.50.46 {@code j()} / 17.24.84 {@code i()}。方法名每版变，dex 判据为主，{@code methods}
     * 只留作 DexKit 缺席时的兜底。
     *
     * <p>别按「体内调用了 scanner 单例 {@code b()}」定位：16.50.46 的 {@code c()} 也调它，会多义。
     */
    public static Target nomediaEntry() {
        return new Target("nomedia.entry",
                new String[]{ENTRY_CLASS},
                new String[]{"j", "i", "l"},
                new Class<?>[0], void.class, false,
                new String[]{ENTRY_PACKAGE},
                new String[]{ENTRY_LOG_STRING});
    }

    /**
     * ③ NomediaScanner 判定方法（决定哪些 .nomedia 会被改名/删除）。
     * 形状三版一致：{@code public static a(String,String,HashMap,HashMap)Z}，恒 false 即彻底断根。
     *
     * <p>S2 静态实测（三版 base.apk 全 dex 扫描）：该形状每版都只有一个方法，且都在
     * {@link #SCANNER_PACKAGE} 包下 —— 14.70.3 {@code n46#a} / 16.50.46 {@code xpq#a} /
     * 17.24.84 {@code p9u#a}。故 dex 按形状定位即主判据；{@code classes} 只是 DexKit 缺席时的兜底，
     * 且必须写全限定名（S1 写成短名 {@code xpq}，{@code loadClass} 找的是默认包，必然 ClassNotFound，
     * 这就是 16.50.46 上 nomedia.check 一直 FAIL 的直接原因）。
     */
    public static Target nomediaCheck() {
        return new Target("nomedia.check",
                new String[]{SCANNER_PACKAGE + ".n46", SCANNER_PACKAGE + ".xpq", SCANNER_PACKAGE + ".p9u"},
                null,
                new Class<?>[]{String.class, String.class, HashMap.class, HashMap.class},
                boolean.class, true,
                new String[]{SCANNER_PACKAGE});
    }
}
