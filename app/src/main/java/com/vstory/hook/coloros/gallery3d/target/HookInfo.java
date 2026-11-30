package com.vstory.hook.coloros.gallery3d.target;

import android.content.Context;
import android.content.pm.PackageInfo;

import com.vstory.hook.coloros.gallery3d.BuildConfig;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.function.Consumer;

/**
 * 解析结果缓存（L3）：把「DexKit 扫一遍 dex」的代价从**每次冷启**压到**每次宿主或模块升级后一次**。
 *
 * <p>缓存值只存 {@code 类名#方法名}，用之前必须按 {@link HookTargets.Target} 的形状重新校验
 * （返回类型 / 参数类型 / static 与否）。因此**形状校验始终是硬防线**：宿主升级后类名、方法名、形状
 * 任一变，校验就失败并重建，不存在「按旧缓存 hook 到错方法」的路径。
 *
 * <p><b>落点为什么是宿主自己的 files 目录</b>：libxposed 的两条框架通道在注入进程里都是只读 ——
 * {@code getRemotePreferences} 的 javadoc 写明 "read-only in hooked apps"，LSPosed 的
 * {@code LSPosedRemotePreferences#edit()} 直接抛 {@code UnsupportedOperationException("Read only
 * implementation")}；{@code openRemoteFile} 同样以只读打开。官方模式是「模块 App 进程写、hook 进程读」，
 * 而本模块只有 java_init.list 的 hook 入口、没有 App 进程，所以框架通道只能当读用；解析结果要跨冷启复用，
 * 只能用注入进程本来就有权限的地方 —— 宿主自己的 {@code files/}（同 uid，不碰宿主 SharedPreferences，
 * 少一个 xml，也不会与宿主的键冲突）。
 *
 * <p>版本戳（宿主 versionCode + 宿主 lastUpdateTime + 模块 versionCode + 规则 generation）只是省掉
 * 一次无效加载的优化：拿不到宿主包信息时戳退化为 {@code 0:0} 并退化为纯内存缓存，正确性不受影响。
 */
public final class HookInfo {

    /** 锚点或结构判据改动时 +1：让旧规则命中的缓存整体作废。 */
    public static final int RULES_GENERATION = 1;

    private static final String FILE_NAME = "gallery_nomedia_hookinfo.properties";
    private static final String KEY_STAMP = "stamp";
    private static final String KEY_PREFIX = "t:";

    private final File mFile;
    private final String mStamp;
    private final Consumer<String> mLog;
    private final Map<String, String> mEntries = new HashMap<>();
    private boolean mDirty;

    private HookInfo(File file, String stamp, Consumer<String> log) {
        mFile = file;
        mStamp = stamp;
        mLog = log;
        if (file == null) {
            return;
        }
        Properties stored = new Properties();
        try (FileInputStream in = new FileInputStream(file)) {
            stored.load(in);
        } catch (Throwable ignored) {
            return; // 首次运行：文件还不存在，属正常
        }
        String saved = stored.getProperty(KEY_STAMP);
        if (!stamp.equals(saved)) {
            if (saved != null) {
                log.accept("[cache] 版本戳变化，" + saved + " → " + stamp + "，缓存作废");
            }
            return;
        }
        for (String key : stored.stringPropertyNames()) {
            if (key.startsWith(KEY_PREFIX)) {
                mEntries.put(key.substring(KEY_PREFIX.length()), stored.getProperty(key));
            }
        }
    }

    /**
     * @param hostPackage 宿主包名：既用来定位宿主 {@code files/}，也用来取版本戳
     */
    public static HookInfo load(String hostPackage, Consumer<String> log) {
        PackageInfo host = hostPackageInfo(hostPackage);
        File file = null;
        String stamp = "host=0:0;module=" + BuildConfig.VERSION_CODE + ";rules=" + RULES_GENERATION;
        if (host == null) {
            log.accept("[cache] 拿不到宿主包信息，本次不落盘（解析结果仍可用）");
        } else {
            stamp = "host=" + host.versionCode + ":" + host.lastUpdateTime
                    + ";module=" + BuildConfig.VERSION_CODE + ";rules=" + RULES_GENERATION;
            File dir = new File(host.applicationInfo.dataDir, "files");
            if (dir.isDirectory() || dir.mkdirs()) {
                file = new File(dir, FILE_NAME);
            } else {
                log.accept("[cache] 宿主 files 目录不可用，本次不落盘（解析结果仍可用）");
            }
        }
        return new HookInfo(file, stamp, log);
    }

    /** 缓存的落点（{@code 类名#方法名}），未命中给 null。 */
    public String get(String target) {
        return mEntries.get(target);
    }

    public void put(String target, Method method) {
        String value = method.getDeclaringClass().getName() + "#" + method.getName();
        if (!value.equals(mEntries.put(target, value))) {
            mDirty = true;
        }
    }

    /** 回写磁盘；没有变化就不写（每次冷启都写一遍是没必要的闪存磨损）。 */
    public void save() {
        if (!mDirty || mFile == null) {
            return;
        }
        Properties out = new Properties();
        out.setProperty(KEY_STAMP, mStamp);
        for (Map.Entry<String, String> entry : mEntries.entrySet()) {
            out.setProperty(KEY_PREFIX + entry.getKey(), entry.getValue());
        }
        // 先写临时文件再 rename：宿主有多个进程各自装 hook，直接覆盖可能留下半截文件
        File tmp = new File(mFile.getPath() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            out.store(fos, null);
            if (!tmp.renameTo(mFile)) {
                mLog.accept("[cache] 回写改名失败，本次仅在内存生效");
            }
        } catch (Throwable e) {
            mLog.accept("[cache] 回写失败（" + e + "），本次仅在内存生效");
        }
    }

    /**
     * 宿主 {@link PackageInfo}（版本戳 + dataDir 一次拿齐）。
     *
     * <p>只能走反射拿 context：libxposed 的 {@code PackageReadyParam} 只给 ClassLoader，而
     * {@code onPackageReady} 早于 Application 创建，{@code currentApplication()} 常为 null，
     * 故用 {@code getSystemContext()} —— 系统 context 的 PackageManager 不受包可见性限制。
     */
    private static PackageInfo hostPackageInfo(String hostPackage) {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object thread = activityThread.getMethod("currentActivityThread").invoke(null);
            Object context = activityThread.getMethod("getSystemContext").invoke(thread);
            if (!(context instanceof Context)) {
                return null;
            }
            return ((Context) context).getPackageManager().getPackageInfo(hostPackage, 0);
        } catch (Throwable e) {
            return null;
        }
    }
}
