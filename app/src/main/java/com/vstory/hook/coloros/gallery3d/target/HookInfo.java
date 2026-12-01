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
 * <p><b>落点为什么是宿主的 {@code Android/media/<包名>}</b>：这个目录无需任何权限（本应用自己的
 * app-specific 外部目录，targetSdk≥30 时 FUSE 按包名+uid 放行），而且用户用文件管理器**不需要 root**
 * 就能看到、甚至可以手改；{@code Android/data} 与 {@code Android/obb} 自 Android 11 起是受限路径，
 * 第三方应用连读都不行。路径一律由系统拼（{@code getExternalMediaDirs()}），不写死。
 * 外部存储不可用时兜底回宿主 {@code files/}。
 *
 * <p><b>为什么不用框架的 remote preferences</b>：libxposed 的两条框架通道在注入进程里都是只读 ——
 * {@code getRemotePreferences} 的 javadoc 写明 "read-only in hooked apps"，LSPosed 的
 * {@code LSPosedRemotePreferences#edit()} 直接抛 {@code UnsupportedOperationException("Read only
 * implementation")}；{@code openRemoteFile} 同样以只读打开。官方模式是「模块 App 进程写、hook 进程读」，
 * 而本模块只有 java_init.list 的 hook 入口、没有 App 进程，所以框架通道只能当读用。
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
                log.accept("[cache] stamp changed " + saved + " → " + stamp + ", cache dropped");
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
     * @param hostPackage 宿主包名：既用来定位宿主的 media / files 目录，也用来取版本戳
     */
    public static HookInfo load(String hostPackage, Consumer<String> log) {
        PackageInfo host = hostPackageInfo(hostPackage);
        File dir = null;
        String stamp = "host=0:0;module=" + BuildConfig.VERSION_CODE + ";rules=" + RULES_GENERATION;
        if (host == null) {
            log.accept("[cache] host package info unavailable, not persisted (resolution still usable)");
        } else {
            stamp = "host=" + host.versionCode + ":" + host.lastUpdateTime
                    + ";module=" + BuildConfig.VERSION_CODE + ";rules=" + RULES_GENERATION;
            dir = mediaDir(hostPackage);
            if (dir != null) {
                log.accept("[cache] dir=media:" + dir.getPath());
            } else {
                File fallback = new File(host.applicationInfo.dataDir, "files");
                if (fallback.isDirectory() || fallback.mkdirs()) {
                    dir = fallback;
                    log.accept("[cache] dir=internal:" + dir.getPath());
                } else {
                    log.accept("[cache] neither media nor internal dir usable, not persisted (resolution still usable)");
                }
            }
        }
        return new HookInfo(dir == null ? null : new File(dir, FILE_NAME), stamp, log);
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
                mLog.accept("[cache] rename failed, in-memory only");
            }
        } catch (Throwable e) {
            mLog.accept("[cache] write failed (" + e + "), in-memory only");
        }
    }

    /**
     * 宿主的 {@code Android/media/<包名>}。目录不存在时让系统现建（app-specific 外部目录允许应用自建），
     * 建不出来就当不可用 —— 外部存储没挂载时 {@code getExternalMediaDirs()} 会给空数组。
     */
    private static File mediaDir(String hostPackage) {
        try {
            Context host = hostContext(hostPackage);
            if (host == null) {
                return null;
            }
            File[] dirs = host.getExternalMediaDirs();
            if (dirs == null || dirs.length == 0 || dirs[0] == null) {
                return null;
            }
            File dir = dirs[0];
            return dir.isDirectory() || dir.mkdirs() ? dir : null;
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * 宿主 Context：{@code onPackageReady} 早于 Application 创建，{@code currentApplication()} 常为 null，
     * 退用 {@code getSystemContext()} 包一层 {@code createPackageContext} —— 后者的包名仍是宿主包名，
     * {@code getExternalMediaDirs()} 因而指向宿主的 media 目录。
     */
    private static Context hostContext(String hostPackage) throws Exception {
        Class<?> activityThread = Class.forName("android.app.ActivityThread");
        Object thread = activityThread.getMethod("currentActivityThread").invoke(null);
        Object app = activityThread.getMethod("currentApplication").invoke(null);
        if (app instanceof Context) {
            return (Context) app;
        }
        Context system = systemContext(activityThread, thread);
        return system == null ? null : system.createPackageContext(hostPackage, 0);
    }

    private static Context systemContext(Class<?> activityThread, Object thread) throws Exception {
        Object context = activityThread.getMethod("getSystemContext").invoke(thread);
        return context instanceof Context ? (Context) context : null;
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
            Context context = systemContext(activityThread, thread);
            if (context == null) {
                return null;
            }
            return context.getPackageManager().getPackageInfo(hostPackage, 0);
        } catch (Throwable e) {
            return null;
        }
    }
}
