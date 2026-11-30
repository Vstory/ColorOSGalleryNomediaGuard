package com.vstory.hook.coloros.gallery3d.target;

import android.content.SharedPreferences;
import android.content.pm.PackageInfo;

import com.vstory.hook.coloros.gallery3d.BuildConfig;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

import io.github.libxposed.api.XposedInterface;

/**
 * 解析结果缓存（L3）：把「DexKit 扫一遍 dex」的代价从**每次冷启**压到**每次宿主或模块升级后一次**。
 *
 * <p>缓存值只存 {@code 类名#方法名}，用之前必须按 {@link HookTargets.Target} 的形状重新校验
 * （返回类型 / 参数类型 / static 与否）。因此**形状校验是硬防线**：宿主升级后类名、方法名、形状
 * 任一变，校验就失败并重建，不存在「按旧缓存 hook 到错方法」的路径。
 *
 * <p>版本戳（宿主 versionCode + 宿主 lastUpdateTime + 模块 versionCode + 规则 generation）只是
 * 省掉一次无效加载的优化 —— 拿不到宿主版本时退化为 {@code 0:0}，正确性不受影响。这是刻意的取舍：
 * 取宿主版本要反反射 ActivityThread，拿不到的场景（Application 尚未创建）比拿得到更常见。
 *
 * <p>落点用 libxposed 的 remote preferences（框架托管、跨进程共享），**不碰宿主数据目录**；
 * 框架不支持时退化为纯内存缓存（同进程内热重载有效、跨启动无效），并记一条 INFO 说明。
 */
public final class HookInfo {

    /** 锚点或结构判据改动时 +1：让旧规则命中的缓存整体作废。 */
    public static final int RULES_GENERATION = 1;

    private static final String GROUP = "gallery_nomedia_hookinfo";
    private static final String KEY_STAMP = "stamp";
    private static final String KEY_PREFIX = "t:";

    private final SharedPreferences mPrefs;
    private final String mStamp;
    private final Consumer<String> mLog;
    private final Map<String, String> mEntries = new HashMap<>();
    /** 磁盘上的戳与当前一致才认旧值；首次运行或版本变化时置 false。 */
    private final boolean mTrustDisk;
    private boolean mDirty;

    private HookInfo(SharedPreferences prefs, String stamp, Consumer<String> log) {
        mPrefs = prefs;
        mStamp = stamp;
        mLog = log;
        boolean trust = prefs != null && stamp.equals(prefs.getString(KEY_STAMP, null));
        if (prefs != null && !trust) {
            String saved = prefs.getString(KEY_STAMP, null);
            if (saved != null) {
                log.accept("[cache] 版本戳变化，" + saved + " → " + stamp + "，缓存作废");
            }
        }
        mTrustDisk = trust;
    }

    /**
     * @param hostPackage 宿主包名，只用来取版本戳
     */
    public static HookInfo load(XposedInterface xif, String hostPackage, Consumer<String> log) {
        SharedPreferences prefs = null;
        try {
            prefs = xif.getRemotePreferences(GROUP);
        } catch (Throwable e) {
            log.accept("[cache] 框架不支持 remote preferences（" + e + "），本次退化为进程内缓存");
        }
        return new HookInfo(prefs, stamp(hostPackage), log);
    }

    /** 缓存的落点（{@code 类名#方法名}），未命中给 null。 */
    public String get(String target) {
        String value = mEntries.get(target);
        if (value != null) {
            return value;
        }
        if (!mTrustDisk || mPrefs == null) {
            return null;
        }
        value = mPrefs.getString(KEY_PREFIX + target, null);
        if (value != null) {
            mEntries.put(target, value);
        }
        return value;
    }

    public void put(String target, Method method) {
        String value = method.getDeclaringClass().getName() + "#" + method.getName();
        if (!value.equals(mEntries.put(target, value))) {
            mDirty = true;
        }
    }

    /** 回写磁盘；没有变化就不写（每次冷启都写一遍是没必要的闪存磨损）。 */
    public void save() {
        if (!mDirty || mPrefs == null) {
            return;
        }
        try {
            SharedPreferences.Editor editor = mPrefs.edit().clear();
            for (Map.Entry<String, String> entry : mEntries.entrySet()) {
                editor.putString(KEY_PREFIX + entry.getKey(), entry.getValue());
            }
            editor.putString(KEY_STAMP, mStamp).apply();
        } catch (Throwable e) {
            mLog.accept("[cache] 回写失败（" + e + "），本次仅在内存生效");
        }
    }

    private static String stamp(String hostPackage) {
        return "host=" + hostVersion(hostPackage) + ";module=" + BuildConfig.VERSION_CODE
                + ";rules=" + RULES_GENERATION;
    }

    /**
     * 宿主 {@code versionCode:lastUpdateTime}。
     *
     * <p>只能走反射拿 context：libxposed 的 {@code PackageReadyParam} 只给 ClassLoader，
     * 而 {@code onPackageReady} 早于 Application 创建，{@code currentApplication()} 常为 null，
     * 故再退一步用 {@code getSystemContext()}。两条都拿不到就返回 0:0，由形状校验兜底。
     */
    private static String hostVersion(String hostPackage) {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object thread = activityThread.getMethod("currentActivityThread").invoke(null);
            Object context = activityThread.getMethod("getApplication").invoke(thread);
            if (!(context instanceof android.content.Context)) {
                context = activityThread.getMethod("getSystemContext").invoke(thread);
            }
            if (!(context instanceof android.content.Context)) {
                return "0:0";
            }
            PackageInfo info = ((android.content.Context) context).getPackageManager()
                    .getPackageInfo(hostPackage, 0);
            return info.versionCode + ":" + info.lastUpdateTime;
        } catch (Throwable e) {
            return "0:0";
        }
    }
}
