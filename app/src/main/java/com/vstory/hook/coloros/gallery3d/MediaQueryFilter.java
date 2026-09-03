package com.vstory.hook.coloros.gallery3d;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.database.CursorWrapper;
import android.net.Uri;
import android.provider.MediaStore;

import java.io.File;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface;

/**
 * 查询层过滤（v1.1）：让相册"打开即隐藏"含 .nomedia 目录的已入库旧记录。
 * <p>
 * 原理：不删文件、不删 MediaStore 记录，只在【相册进程读取媒体库】时，把
 *       "位于含 .nomedia 目录（或其子目录）" 的行从返回 Cursor 中剔除。
 *       → 相册展示层看不到它们，磁盘文件与系统记录完好，移走 .nomedia 即恢复。
 * <p>
 * v1.1 优化"一闪而过"：相册首帧常用【不带 _data 的轻量查询】（如 proj=[_id]）先渲染，
 * 旧版只能过滤带 _data 的查询 → 首帧先闪出再消失。新版：
 *   - 模块启动后异步【预索引】：查一次媒体库 (_id,_data)，把 .nomedia 目录条目的
 *     _id 记入内存集合 sHiddenIds；
 *   - 查询过滤分两模式：
 *       MODE_DATA：投影含 _data → 按路径判断（命中行顺手把 _id 喂进集合，实时增量）；
 *       MODE_ID：投影无 _data 但含 _id，且索引非空 → 按 sHiddenIds 判断。
 *   → 第一帧的 [_id] 查询也能被过滤，不再闪。
 * <p>
 * ⚠️ 安全：
 *   - 只处理 content://media/...（媒体库）uri，其它 provider 查询原样放行；
 *   - 只做"展示层隐藏"，绝不调用 delete/update，零破坏。
 */
public class MediaQueryFilter {

    public static final String TAG = "GalleryNomediaGuard";

    /** dir 绝对路径 -> 该目录下（含自身）是否存在 .nomedia（缓存，防每次 stat） */
    private static final Map<String, Boolean> sDirHasNoMedia = new ConcurrentHashMap<>();

    /** 已知"位于 .nomedia 目录"的媒体 _id（预索引 + 实时增量），线程安全 */
    private static final Set<Long> sHiddenIds = ConcurrentHashMap.newKeySet();

    /** 预索引是否已跑过（进程内只建一次） */
    private static volatile boolean sIndexBuilt;

    /** 预索引线程标记：我们自己发起的查询要直接 proceed，避免递归过滤 */
    private static final ThreadLocal<Boolean> sIndexing = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private MediaQueryFilter() {}

    // ===== uri / 列判断 =====

    /** 是否媒体库查询（只过滤 content://media/...，其它放行） */
    static boolean isMediaUri(Uri uri) {
        if (uri == null) return false;
        String s = uri.toString();
        return s.startsWith("content://media/");
    }

    /** projection 是否包含指定列（大小写不敏感） */
    private static boolean hasColumn(String[] projection, String column) {
        if (projection == null) return false;
        for (String c : projection) {
            if (c != null && c.equalsIgnoreCase(column)) return true;
        }
        return false;
    }

    static boolean hasDataColumn(String[] projection) { return hasColumn(projection, "_data"); }

    static boolean hasIdColumn(String[] projection) { return hasColumn(projection, "_id"); }

    // ===== 预索引：把 .nomedia 目录条目的 _id 记入内存 =====

    /**
     * 预扫描一次外部媒体库（image+video），把 .nomedia 目录下条目的 _id 记入 sHiddenIds。
     * 应在本模块进程早期（onPackageReady 后）由后台线程调用一次。
     * 查询走系统 MediaProvider，相册进程有读权限；用 sIndexing 防递归。
     */
    public static void buildHiddenIdIndex(Context ctx) {
        if (sIndexBuilt) return;
        sIndexBuilt = true;
        sIndexing.set(Boolean.TRUE);
        Cursor c = null;
        try {
            ContentResolver cr = ctx.getContentResolver();
            c = cr.query(
                    MediaStore.Files.getContentUri("external"),
                    new String[] { "_id", "_data" },
                    MediaStore.Files.FileColumns.MEDIA_TYPE + " IN (?,?)",
                    new String[] {
                        String.valueOf(MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE),
                        String.valueOf(MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO)
                    },
                    null);
            int added = 0;
            if (c != null && c.moveToFirst()) {
                int idCol = c.getColumnIndex("_id");
                int dataCol = c.getColumnIndex("_data");
                if (idCol >= 0 && dataCol >= 0) {
                    do {
                        String data;
                        try { data = c.getString(dataCol); } catch (Throwable t) { data = null; }
                        if (data != null && !data.isEmpty() && isHiddenPath(data)) {
                            sHiddenIds.add(c.getLong(idCol));
                            added++;
                        }
                    } while (c.moveToNext());
                }
            }
            // #ifdef DEBUG
            if (BuildConfig.DEBUG) {
                Debug.d(TAG, "ID-INDEX 预索引完成: 扫描命中隐藏 " + added + " 条, 累计集合 " + sHiddenIds.size());
            }
            // #endif
        } catch (Throwable t) {
            // #ifdef DEBUG
            if (BuildConfig.DEBUG) {
                Debug.d(TAG, "ID-INDEX 预索引失败: " + t);
            }
            // #endif
        } finally {
            if (c != null) c.close();
            sIndexing.remove();
        }
    }

    /** 隐藏 _id 是否已知（供 ID 模式过滤） */
    static boolean isHiddenId(long id) {
        return sHiddenIds.contains(id);
    }

    /** 有隐藏 id 才值得做 ID 模式过滤（避免空索引时每个查询都包 cursor） */
    static boolean hasHiddenIdIndex() {
        return !sHiddenIds.isEmpty();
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

    // ===== 过滤 Cursor（双模式） =====

    /**
     * 过滤 Cursor：预扫描底层 cursor，把隐藏行剔除，对外呈现"干净"的列表。
     * 所有位置类方法基于可见行映射，getXxx 由 CursorWrapper 透传底层（已定位到可见行）。
     * <p>
     * MODE_DATA = 按 _data 路径判断（命中行顺手把 _id 喂入 sHiddenIds 增量）；
     * MODE_ID   = 按 _id ∈ sHiddenIds 判断（用于投影无 _data 的首帧轻量查询）。
     */
    static class FilteringCursor extends CursorWrapper {

        static final int MODE_DATA = 1;
        static final int MODE_ID = 2;

        private final Cursor mInner;
        private final int mMode;
        private final int mDataCol;   // MODE_DATA 用（可能 -1）
        private final int mIdCol;     // MODE_ID 用（可能 -1）
        private final ArrayList<Integer> mVisible = new ArrayList<>();
        private int mPos = -1;          // 逻辑当前位置（-1 = beforeFirst）
        private int mHiddenCount;       // 被过滤掉的行数（调试用）
        private String mHiddenSample;   // 首个被隐藏的行样例（调试用，仅 debug 打印）

        FilteringCursor(Cursor inner, int mode) {
            super(inner);
            mInner = inner;
            mMode = mode;
            mDataCol = inner.getColumnIndex("_data");
            mIdCol = inner.getColumnIndex("_id");
            build();
        }

        /** 预扫描：遍历底层 cursor，只保留非隐藏行 */
        private void build() {
            if (mMode == MODE_DATA && mDataCol < 0) {
                // 期望按路径但无 _data 列：无法判断 → 全部保留
                keepAll();
                return;
            }
            if (mMode == MODE_ID && mIdCol < 0) {
                keepAll();
                return;
            }
            if (!mInner.moveToFirst()) return;
            do {
                if (isRowHidden()) {
                    mHiddenCount++;
                } else {
                    mVisible.add(mInner.getPosition());
                }
            } while (mInner.moveToNext());
        }

        private void keepAll() {
            if (mInner.moveToFirst()) {
                do { mVisible.add(mInner.getPosition()); } while (mInner.moveToNext());
            }
        }

        private boolean isRowHidden() {
            if (mMode == MODE_DATA) {
                String data;
                try { data = mInner.getString(mDataCol); } catch (Throwable t) { data = null; }
                if (data == null || data.isEmpty() || !isHiddenPath(data)) return false;
                if (mHiddenSample == null) mHiddenSample = data;
                // 顺手把 _id 喂进集合（实时增量，让后续无 _data 查询也能过滤）
                if (mIdCol >= 0) {
                    try { sHiddenIds.add(mInner.getLong(mIdCol)); } catch (Throwable ignored) {}
                }
                return true;
            } else { // MODE_ID
                long id;
                try { id = mInner.getLong(mIdCol); } catch (Throwable t) { return false; }
                if (!isHiddenId(id)) return false;
                if (mHiddenSample == null) mHiddenSample = String.valueOf(id);
                return true;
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
     *   - 非媒体 uri / 预索引自身查询 → 直接 proceed（原样）
     *   - 媒体 uri 且投影含 _data → MODE_DATA 路径过滤（命中顺手喂 _id）
     *   - 媒体 uri 投影无 _data 但含 _id 且索引非空 → MODE_ID 过滤（覆盖首帧轻量查询）
     *   - 其余 → 原样放行（无可判列）
     * 功能（过滤）release/debug 都生效；路径/统计日志仅 debug（if BuildConfig.DEBUG）。
     */
    public static class QueryHooker implements XposedInterface.Hooker {

        private static int sQueryCount;
        private static int sDataFiltered;
        private static int sIdFiltered;

        @Override public Object intercept(XposedInterface.Chain chain) throws Throwable {
            // 预索引线程自己的查询：直接放行，避免递归
            if (Boolean.TRUE.equals(sIndexing.get())) return chain.proceed();

            Object o0 = chain.getArg(0);
            if (!(o0 instanceof Uri)) return chain.proceed();
            Uri uri = (Uri) o0;
            if (!isMediaUri(uri)) return chain.proceed();   // 非媒体库查询，原样放行

            sQueryCount++;
            Object o1 = chain.getArg(1);
            String[] projection = (o1 instanceof String[]) ? (String[]) o1 : null;
            boolean hasData = hasDataColumn(projection);
            boolean hasId = hasIdColumn(projection);

            if (BuildConfig.DEBUG) {
                // #ifdef DEBUG
                if (sQueryCount <= 40 || sQueryCount % 100 == 0) {
                    Debug.d(TAG, "QUERY-FILTER[probe] #" + sQueryCount + " uri=" + uri
                        + " 带_data=" + hasData + " 带_id=" + hasId
                        + " proj=" + shortProjection(projection)
                        + " sel=" + chain.getArg(2));
                }
                // #endif
            }

            Cursor raw = (Cursor) chain.proceed();
            if (raw == null) return null;

            int mode;
            if (hasData) {
                mode = FilteringCursor.MODE_DATA;
            } else if (hasId && hasHiddenIdIndex()) {
                mode = FilteringCursor.MODE_ID;   // 首帧轻量查询：按 _id 索引过滤
            } else {
                // 无 _data 也无 _id（或索引尚未建立）→ 无法按行过滤，原样放行
                if (BuildConfig.DEBUG) {
                    // #ifdef DEBUG
                    Debug.d(TAG, "QUERY-FILTER: uri=" + uri + " 无 _data/_id(或索引空) → 放行");
                    // #endif
                }
                return raw;
            }

            long t0 = System.currentTimeMillis();
            int before = raw.getCount();
            FilteringCursor filtered = new FilteringCursor(raw, mode);
            int after = filtered.getCount();
            long cost = System.currentTimeMillis() - t0;

            if (filtered.hiddenCount() > 0) {
                if (mode == FilteringCursor.MODE_DATA) sDataFiltered++; else sIdFiltered++;
                // #ifdef DEBUG
                if (BuildConfig.DEBUG) {
                    Debug.d(TAG, (mode == FilteringCursor.MODE_DATA ? "QUERY-FILTER[生效]" : "QUERY-FILTER[ID生效]")
                        + " uri=" + uri + " 行数 " + before + "→" + after
                        + " 隐藏 " + filtered.hiddenCount() + " 例: " + filtered.hiddenSample()
                        + " (" + cost + "ms)");
                }
                // #endif
            } else if (BuildConfig.DEBUG) {
                // #ifdef DEBUG
                Debug.d(TAG, (mode == FilteringCursor.MODE_DATA ? "QUERY-FILTER[无隐藏]" : "QUERY-FILTER[ID无隐藏]")
                    + " uri=" + uri + " 行数=" + before + " (" + cost + "ms)");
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
