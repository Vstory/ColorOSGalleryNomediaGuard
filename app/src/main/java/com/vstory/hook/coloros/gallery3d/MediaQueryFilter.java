package com.vstory.hook.coloros.gallery3d;

import android.database.Cursor;
import android.database.CursorWrapper;
import android.net.Uri;

import java.io.File;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface;

/**
 * 查询层过滤（v1）：让相册"打开即隐藏"含 .nomedia 目录的已入库旧记录。
 * <p>
 * 原理：不删文件、不删 MediaStore 记录，只在【相册进程读取媒体库】时，
 *       把 "_data 路径位于含 .nomedia 目录（或其子目录）" 的行从返回 Cursor 中剔除。
 *       → 相册展示层看不到它们，但磁盘文件与系统记录完好，移走 .nomedia 即恢复。
 * <p>
 * 入口：MainHook.installHooks 里 hook ContentResolver.query（框架类，相册进程执行）。
 *       query 返回的 Cursor 若投影含 _data 列 → 包一层 FilteringCursor 预扫过滤。
 * <p>
 * ⚠️ 安全：
 *   - 只处理 content://media/...（媒体库）uri，其它 provider 查询原样放行；
 *   - 只做"展示层隐藏"，绝不调用 delete/update，零破坏。
 */
public class MediaQueryFilter {

    public static final String TAG = "GalleryNomediaGuard";

    /** dir 绝对路径 -> 该目录下（含自身）是否存在 .nomedia（缓存，防每次 stat） */
    private static final Map<String, Boolean> sDirHasNoMedia = new ConcurrentHashMap<>();

    private MediaQueryFilter() {}

    // ===== uri / 列判断 =====

    /** 是否媒体库查询（只过滤 content://media/...，其它放行） */
    static boolean isMediaUri(Uri uri) {
        if (uri == null) return false;
        String s = uri.toString();
        return s.startsWith("content://media/");
    }

    /** projection 是否包含 _data 列（大小写不敏感） */
    static boolean hasDataColumn(String[] projection) {
        if (projection == null) return false;
        for (String c : projection) {
            if (c != null && c.equalsIgnoreCase("_data")) return true;
        }
        return false;
    }

    // ===== .nomedia 目录判断（带缓存） =====

    /**
     * 判断一个媒体文件路径是否位于"含 .nomedia 的目录（或其子目录）"下。
     * 沿父目录逐级向上查，任何一级存在 .nomedia 即视为隐藏。
     * 目录检查结果缓存，避免每个文件都 stat 多次。
     */
    static boolean isHiddenPath(String path) {
        if (path == null || path.isEmpty()) return false;
        File dir = new File(path).getParentFile();
        while (dir != null) {
            String key = dir.getAbsolutePath();
            Boolean r = sDirHasNoMedia.get(key);
            if (r == null) {
                r = new File(dir, ".nomedia").isFile();
                sDirHasNoMedia.put(key, r);
            }
            if (r) return true;
            dir = dir.getParentFile();
        }
        return false;
    }

    /** 测试/调试用：清空目录缓存（进程重启自然清空，一般无需调用） */
    static void clearCache() {
        sDirHasNoMedia.clear();
    }

    // ===== 过滤 Cursor =====

    /**
     * 过滤 Cursor：预扫描底层 cursor，把隐藏行剔除，对外呈现"干净"的列表。
     * 所有位置类方法基于可见行映射，getXxx 由 CursorWrapper 透传底层（已定位到可见行）。
     */
    static class FilteringCursor extends CursorWrapper {

        private final Cursor mInner;
        private final int mDataCol;
        private final ArrayList<Integer> mVisible = new ArrayList<>();
        private int mPos = -1;          // 逻辑当前位置（-1 = beforeFirst）
        private int mHiddenCount;       // 被过滤掉的行数（调试用）
        private String mHiddenSample;   // 首个被隐藏的路径样例（调试用，仅 debug 打印）

        FilteringCursor(Cursor inner) {
            super(inner);
            mInner = inner;
            mDataCol = inner.getColumnIndex("_data");
            build();
        }

        /** 预扫描：遍历底层 cursor，只保留非隐藏行 */
        private void build() {
            if (mDataCol < 0) {
                // 无 _data 列：无法按路径过滤 → 全部保留
                if (mInner.moveToFirst()) {
                    do { mVisible.add(mInner.getPosition()); } while (mInner.moveToNext());
                }
                return;
            }
            if (mInner.moveToFirst()) {
                do {
                    String data;
                    try { data = mInner.getString(mDataCol); } catch (Throwable t) { data = null; }
                    if (data != null && !data.isEmpty() && isHiddenPath(data)) {
                        mHiddenCount++;
                        if (mHiddenSample == null) mHiddenSample = data;
                    } else {
                        mVisible.add(mInner.getPosition());
                    }
                } while (mInner.moveToNext());
            }
        }

        int hiddenCount() { return mHiddenCount; }
        String hiddenSample() { return mHiddenSample; }

        // ---- 位置类方法（全部基于可见行映射）----

        @Override public int getCount() { return mVisible.size(); }

        @Override public boolean moveToPosition(int position) {
            if (position < 0 || position >= mVisible.size()) {
                mPos = position < 0 ? -1 : mVisible.size();
                return false;
            }
            mInner.moveToPosition(mVisible.get(position));
            mPos = position;
            return true;
        }

        @Override public boolean moveToFirst() { return moveToPosition(0); }

        @Override public boolean moveToLast() { return moveToPosition(mVisible.size() - 1); }

        @Override public boolean moveToNext() { return moveToPosition(mPos + 1); }

        @Override public boolean moveToPrevious() { return moveToPosition(mPos - 1); }

        @Override public boolean move(int offset) { return moveToPosition(mPos + offset); }

        @Override public boolean isFirst() { return mPos == 0 && mVisible.size() > 0; }

        @Override public boolean isLast() { return mPos == mVisible.size() - 1 && mVisible.size() > 0; }

        @Override public boolean isBeforeFirst() { return mVisible.isEmpty() || mPos < 0; }

        @Override public boolean isAfterLast() { return mVisible.isEmpty() || mPos >= mVisible.size(); }

        @Override public int getPosition() { return mPos; }
    }

    // ===== ContentResolver.query 拦截器 =====

    /**
     * ContentResolver.query 拦截器：
     *   - 非媒体 uri → 直接 proceed（原样）
     *   - 媒体 uri 但投影无 _data → proceed + debug 提示（无法按路径过滤）
     *   - 媒体 uri 且投影含 _data → proceed 拿原始 cursor → 包 FilteringCursor 返回
     * 功能（过滤）release/debug 都生效；路径/统计日志仅 debug（if BuildConfig.DEBUG）。
     */
    public static class QueryHooker implements XposedInterface.Hooker {

        private static int sQueryCount;
        private static int sFilteredQueryCount;

        @Override public Object intercept(XposedInterface.Chain chain) throws Throwable {
            Object o0 = chain.getArg(0);
            if (!(o0 instanceof Uri)) return chain.proceed();
            Uri uri = (Uri) o0;
            if (!isMediaUri(uri)) return chain.proceed();   // 非媒体库查询，原样放行

            sQueryCount++;
            Object o1 = chain.getArg(1);
            String[] projection = (o1 instanceof String[]) ? (String[]) o1 : null;
            boolean hasData = hasDataColumn(projection);

            if (BuildConfig.DEBUG) {
                // #ifdef DEBUG
                if (sQueryCount <= 30 || sQueryCount % 100 == 0) {
                    Debug.d(TAG, "QUERY-FILTER[probe] #" + sQueryCount + " uri=" + uri
                        + " 带_data=" + hasData + " proj=" + shortProjection(projection)
                        + " sel=" + chain.getArg(2));
                }
                // #endif
            }

            Cursor raw = (Cursor) chain.proceed();
            if (raw == null) return null;

            if (!hasData) {
                if (BuildConfig.DEBUG) {
                    // #ifdef DEBUG
                    Debug.d(TAG, "QUERY-FILTER: uri=" + uri + " 投影无 _data 列 → 无法按路径过滤, 原样返回");
                    // #endif
                }
                return raw;
            }

            long t0 = System.currentTimeMillis();
            int before = raw.getCount();
            FilteringCursor filtered = new FilteringCursor(raw);
            int after = filtered.getCount();
            long cost = System.currentTimeMillis() - t0;

            if (filtered.hiddenCount() > 0) {
                sFilteredQueryCount++;
                // #ifdef DEBUG
                if (BuildConfig.DEBUG) {
                    Debug.d(TAG, "QUERY-FILTER[生效] uri=" + uri + " 行数 " + before + "→" + after
                        + " 隐藏 " + filtered.hiddenCount() + " 例: " + filtered.hiddenSample()
                        + " (" + cost + "ms)");
                }
                // #endif
            } else if (BuildConfig.DEBUG) {
                // #ifdef DEBUG
                Debug.d(TAG, "QUERY-FILTER[无隐藏] uri=" + uri + " 行数=" + before + " (" + cost + "ms)");
                // #endif
            }
            return filtered;
        }

        private static String shortProjection(String[] proj) {
            if (proj == null) return "null";
            StringBuilder sb = new StringBuilder("[");
            int max = Math.min(proj.length, 8);
            for (int i = 0; i < max; i++) {
                if (i > 0) sb.append(",");
                sb.append(proj[i]);
            }
            if (proj.length > max) sb.append(",...").append(proj.length);
            return sb.append("]").toString();
        }
    }
}
