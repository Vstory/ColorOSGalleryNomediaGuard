package com.vstory.hook.coloros.gallery3d;

import static android.util.Log.DEBUG;
import static android.util.Log.INFO;

import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * ColorOS Gallery Nomedia Guard —— 入口（java_init.list 声明）。
 * <p>
 * 目标：让 ColorOS 相册（com.coloros.gallery3d）遵循 Android .nomedia 标准，两重防线：
 * <ol>
 *   <li>破坏链阻断（原有）：相册内置 NomediaScanner 会把"保护名单"目录里的 .nomedia
 *       自动改名/删除再重扫 → 本模块短路其入口/任务/判定，使 .nomedia 不被破坏；</li>
 *   <li>查询层过滤（v1.1）：hook ContentResolver.query（相册进程），把"已入库但在含
 *       .nomedia 目录下"的旧记录从返回 Cursor 剔除 → 打开相册即自动隐藏，不删文件不删记录。</li>
 * </ol>
 * 生命周期：onModuleLoaded → onPackageReady → installHooks
 * 热重载：  onHotReloading(返回true) → unhook 旧 handle → installHooks 重装
 */
public class MainHook extends XposedModule implements HookLogger {

    public static final String TAG = "GalleryNomediaGuard";

    private ClassLoader mAppClassLoader;

    private static int sHookOk;
    private static int sHookFail;
    private static StringBuilder sHookDetail;

    public MainHook() { super(); }

    /** 静态实例引用（static 内部类 hooker 通过它调实例 log(INFO) 等） */
    private static volatile MainHook sInstance;

    // ===== 生命周期 =====

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        sInstance = this;
        Debug.sLogger = this;
        log(INFO, TAG, "api102 module loaded");
    }

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam param) {
        ClassLoader cl = param.getClassLoader();
        mAppClassLoader = cl;
        log(INFO, TAG, "[pkg] onPackageReady, classLoader=" + (cl != null ? "non-null" : "NULL!"));
        installHooks(cl);
        startHiddenIdIndexer(cl);
    }

    @Override
    public boolean onHotReloading(XposedModuleInterface.HotReloadingParam param) {
        return true;
    }

    @Override
    public void onHotReloaded(XposedModuleInterface.HotReloadedParam param) {
        // unhook 旧 handle
        ClassLoader cl = null;
        if (param.getOldHookHandles() != null) {
            for (XposedInterface.HookHandle h : param.getOldHookHandles()) {
                try {
                    if (cl == null) cl = h.getExecutable().getDeclaringClass().getClassLoader();
                } catch (Throwable ignored) {}
                try { h.unhook(); } catch (Throwable ignored) {}
            }
        }
        if (cl == null) cl = mAppClassLoader;
        if (cl == null) return;
        installHooks(cl);
        restoreModuleState();
        log(INFO, TAG, "hot reloaded, hooks reinstalled");
    }

    // ===== 静态日志桥（供 static hooker 用）=====

    /** INFO 级框架日志（正式版保留）。hooker 在相册进程调用, 每实例每方法仅首次触发。 */
    static void info(String tag, String msg) {
        MainHook i = sInstance;
        if (i != null) {
            i.log(INFO, tag, msg);
        } else {
            android.util.Log.i(tag, msg); // 极端兜底: 框架实例未就绪也尽量留痕
        }
    }

    // ===== installHooks =====

    private void installHooks(ClassLoader cl) {
        sHookDetail = new StringBuilder();
        sHookOk = sHookFail = 0;

        // ① 主入口：MediaDBSyncDM#j() —— startNomediaCheckTask（不启动 NomediaScanner）
        hookNoArgVoid(cl,
            "com.oplus.gallery.framework.abilities.mediadbsync.MediaDBSyncDM",
            "j", "entry(j=startNomediaCheckTask)", new BlockHooker("MediaDBSyncDM.j"));

        // ② 兜底：NomediaScanner 主任务 Runnable#run()（即使被其它入口触发也空转）
        hookNoArgVoid(cl,
            "com.oplus.aiunit.vision.gyq",
            "run", "task(gyq.run)", new BlockHooker("gyq.run"));

        // ③ 兜底：NomediaScanner 判定 iyq#a(String,String,HashMap,HashMap) —— 恒 false，
        //        让"目录含 .nomedia"判定永不成立 → delete/scan 集合为空 → .nomedia 永不被改名/删除
        hookNomediaCheck(cl);

        // ④ 查询层过滤（v1）：hook ContentResolver.query —— 相册读媒体库时剔除 .nomedia 目录旧记录
        hookContentResolverQuery(cl);

        log(INFO, TAG, "installHooks done: " + sHookOk + " OK / " + sHookFail + " FAIL / \n" + sHookDetail);
        sHookOk = sHookFail = 0;
        sHookDetail.setLength(0);
    }

    // ===== hook 辅助 =====

    /** hook 无参 void 方法：getDeclaredMethod(cls, method) → 拦截直接短路（不 proceed） */
    private void hookNoArgVoid(ClassLoader cl, String clsName, String methodName,
                               String desc, XposedInterface.Hooker hooker) {
        try {
            Class<?> cls = cl.loadClass(clsName);
            Method m = cls.getDeclaredMethod(methodName);
            hook(m).intercept(hooker);
            sHookOk++;
            sHookDetail.append("[OK] ").append(clsName).append("#").append(methodName)
                .append(" (").append(desc).append(")\n");
        } catch (Throwable e) {
            sHookFail++;
            sHookDetail.append("[FAIL] ").append(clsName).append("#").append(methodName)
                .append(" (").append(desc).append("): ").append(e).append("\n");
            Debug.d(TAG, "hook fail: " + clsName + "#" + methodName, e);
        }
    }

    /** hook NomediaScanner 判定方法 a：签名 a(String,String,HashMap,HashMap)Z，恒返 false */
    private void hookNomediaCheck(ClassLoader cl) {
        try {
            Class<?> cls = cl.loadClass("com.oplus.aiunit.vision.iyq");
            Method m = cls.getDeclaredMethod("a", String.class, String.class,
                HashMap.class, HashMap.class);
            hook(m).intercept(new NomediaCheckHooker());
            sHookOk++;
            sHookDetail.append("[OK] com.oplus.aiunit.vision.iyq#a(String,String,HashMap,HashMap) (nomediaCheck)\n");
        } catch (Throwable e) {
            sHookFail++;
            sHookDetail.append("[FAIL] com.oplus.aiunit.vision.iyq#a(...): ").append(e).append("\n");
            Debug.d(TAG, "hook fail: iyq.a", e);
        }
    }

    /**
     * hook ContentResolver.query（框架类，在相册进程执行）三个重载。
     * 过滤逻辑见 MediaQueryFilter.QueryHooker；hook 失败不影响前 3 组（仅记 FAIL）。
     */
    private void hookContentResolverQuery(ClassLoader cl) {
        String clsName = "android.content.ContentResolver";
        hookQueryMethod(cl, clsName, "query",
            new Class<?>[] { Uri.class, String[].class, String.class, String[].class, String.class },
            "query(Uri,String[],String,String[],String)",
            new MediaQueryFilter.QueryHooker());
        hookQueryMethod(cl, clsName, "query",
            new Class<?>[] { Uri.class, String[].class, String.class, String[].class,
                String.class, CancellationSignal.class },
            "query(Uri,String[],String,String[],String,CancellationSignal)",
            new MediaQueryFilter.QueryHooker());
        hookQueryMethod(cl, clsName, "query",
            new Class<?>[] { Uri.class, String[].class, Bundle.class, CancellationSignal.class },
            "query(Uri,String[],Bundle,CancellationSignal)",
            new MediaQueryFilter.QueryHooker());
    }

    /** hook 任意签名方法（泛化 helper），成功记 OK / 失败记 FAIL */
    private void hookQueryMethod(ClassLoader cl, String clsName, String methodName,
                                 Class<?>[] paramTypes, String desc,
                                 XposedInterface.Hooker hooker) {
        try {
            Class<?> cls = cl.loadClass(clsName);
            Method m = cls.getDeclaredMethod(methodName, paramTypes);
            hook(m).intercept(hooker);
            sHookOk++;
            sHookDetail.append("[OK] ").append(clsName).append("#").append(methodName)
                .append(" (").append(desc).append(")\n");
        } catch (Throwable e) {
            sHookFail++;
            sHookDetail.append("[FAIL] ").append(clsName).append("#").append(methodName)
                .append(" (").append(desc).append("): ").append(e).append("\n");
            Debug.d(TAG, "hook fail: " + clsName + "#" + methodName, e);
        }
    }

    // ===== 预索引启动 =====

    /**
     * 后台线程轮询 ActivityThread.currentApplication() 拿到 Application，
     * 交给 MediaQueryFilter.buildHiddenIdIndex 预扫描媒体库，建立"隐藏 _id"索引。
     * 目的：相册首帧若用不带 _data 的轻量查询（[_id]）也能被过滤 → 消除"一闪而过"。
     * 轮询最多 ~5s；拿不到 Application 则跳过（后续带 _data 查询仍会实时增量过滤）。
     */
    private void startHiddenIdIndexer(ClassLoader cl) {
        Thread t = new Thread(() -> {
            Object app = null;
            for (int i = 0; i < 100 && app == null; i++) {
                try {
                    Class<?> at = Class.forName("android.app.ActivityThread", false, cl);
                    java.lang.reflect.Method m = at.getMethod("currentApplication");
                    app = m.invoke(null);
                } catch (Throwable ignored) {
                    // 进程启动早期 framework 未就绪，正常，继续轮询
                }
                if (app == null) {
                    try { Thread.sleep(50); } catch (InterruptedException e) { return; }
                }
            }
            if (app instanceof android.content.Context) {
                MediaQueryFilter.buildHiddenIdIndex((android.content.Context) app);
            } else {
                // #ifdef DEBUG
                if (BuildConfig.DEBUG) {
                    Debug.d(TAG, "ID-INDEX: 未拿到 Application, 跳过预索引(仅靠实时增量)");
                }
                // #endif
            }
        }, "nomedia-id-indexer");
        t.setDaemon(true);
        t.start();
    }

    // ===== HookLogger =====

    @Override
    public void logD(String tag, String msg) {
        log(DEBUG, tag, msg);
    }

    @Override
    public void logD(String tag, String msg, Throwable tr) {
        log(DEBUG, tag, msg, tr);
    }

    // ===== restoreModuleState =====

    private void restoreModuleState() {
        sInstance = this;
        Debug.sLogger = this;
    }

    // ===== Hooker 内部类 =====
    // ⚠️ 本段所有 Debug.d 输出走「debug 渠道」：
    //   - LSPosed 框架日志（DEBUG 级, Debug.sLogger→MainHook.log(DEBUG,...)）
    //   - app 进程 logcat（tag=GalleryNomediaGuard）
    //   debug 构建（BuildConfig.DEBUG=true）才生效; release 构建自动折叠为空, 零副作用。
    // 验证方法: 装 debug 版 → LSPosed 日志过滤 GalleryNomediaGuard →
    //   应看到 ① installHooks done: 6 OK/0 FAIL（4 组 hook 注册成败, ContentResolver×3）
    //          ② 🏁 HOOK-生效[...] 第1次被调用（证明相册真的调用了被 hook 方法）
    //          ③ ID-INDEX 预索引完成（隐藏 _id 集合建立, 消除首帧一闪而过）

    /**
     * 短路 void 方法：不 proceed（方法体变空）。
     * 日志策略（折中）：
     *   第 1 次被调用 → INFO 级（正式版保留, 框架日志可见, 证明 hook 真的生效）
     *   后续每 50 次  → Debug.d（仅 debug 版, 防刷屏）
     */
    static class BlockHooker implements XposedInterface.Hooker {
        private final String name;
        private int count;
        BlockHooker(String name) { this.name = name; }

        @Override public Object intercept(XposedInterface.Chain chain) throws Throwable {
            count++;
            if (count == 1) {
                MainHook.info(TAG, "🏁 HOOK-生效[" + name + "] 第1次被调用 → 已短路(.nomedia 保护生效)");
            } else if (count % 50 == 1) {
                // #ifdef DEBUG
                if (BuildConfig.DEBUG) {
                    Debug.d(TAG, "HOOK[" + name + "] 已第 " + count + " 次被调用, 持续短路");
                }
                // #endif
            }
            return null; // void：不 proceed = 空实现
        }
    }

    /**
     * iyq.a(String root, String dir, HashMap scan, HashMap delete) 恒 false：
     * 让 NomediaScanner 对任何目录都判定"无 .nomedia 需处理"。
     * 日志策略：⚠️ 本方法参数含真实目录路径(root/dir)，属调试信息 →
     *          整个跟踪块用 if (BuildConfig.DEBUG) 包裹（调用点常量折叠），
     *          正式版连路径字符串都不编入 APK，零泄漏。
     */
    static class NomediaCheckHooker implements XposedInterface.Hooker {
        private static final HashSet<String> sSeenDirs = new HashSet<>();
        private static int sCount;

        @Override public Object intercept(XposedInterface.Chain chain) throws Throwable {
            // #ifdef DEBUG
            if (BuildConfig.DEBUG) {
                sCount++;
                Object root = chain.getArg(0);
                Object dir  = chain.getArg(1);
                String key = root + "|" + dir;
                if (sSeenDirs.add(key)) {
                    Debug.d(TAG, "🏁 HOOK-生效[NomediaCheck iyq.a] root=" + root + " dir=" + dir
                        + " → 已强制 false(不处理该目录 .nomedia)");
                } else if (sCount % 100 == 0) {
                    Debug.d(TAG, "NOMEDIA-CHECK 累计第 " + sCount + " 次, 最新 dir=" + dir);
                }
            }
            // #endif
            return Boolean.FALSE;
        }
    }
}
