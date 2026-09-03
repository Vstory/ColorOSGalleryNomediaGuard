package com.vstory.hook.coloros.gallery3d;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.database.CursorWrapper;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.provider.MediaStore;

import java.io.File;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface;







































public class MediaQueryFilter {

    public static final String TAG = "GalleryNomediaGuard";


    private static final Set<Long> sHiddenIds = ConcurrentHashMap.newKeySet();






    private static final java.util.concurrent.atomic.AtomicLong sLastNotifyTs = new java.util.concurrent.atomic.AtomicLong(0L);


    static volatile android.content.Context sAppContext;


    static volatile ClassLoader sAppClassLoader;


    private static volatile boolean sIndexBuilt;


    static final ThreadLocal<Boolean> sIndexing = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private MediaQueryFilter() {}




    static boolean isMediaUri(Uri uri) {
        if (uri == null) return false;
        String s = uri.toString();
        return s.startsWith("content://media/");
    }








    static boolean isGalleryLocalMediaUri(Uri uri) {
        if (uri == null) return false;
        String s = uri.toString();

        return s.startsWith("content://com.oplus.gallery.database.provider.gallery/")
            && (s.contains("/local_media_internal")
                || s.contains("/local_media")
                || s.contains("/gallery_media"));
    }


    private static boolean hasColumn(String[] projection, String column) {
        if (projection == null) return false;
        for (String c : projection) {
            if (c != null && c.equalsIgnoreCase(column)) return true;
        }
        return false;
    }

    static boolean hasDataColumn(String[] projection) { return hasColumn(projection, "_data"); }

    static boolean hasIdColumn(String[] projection) { return hasColumn(projection, "_id"); }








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

            if (BuildConfig.DEBUG) {
                Debug.d(TAG, "ID-INDEX 预索引完成: 扫描命中隐藏 " + added + " 条, 累计集合 " + sHiddenIds.size());
            }

        } catch (Throwable t) {

            if (BuildConfig.DEBUG) {
                Debug.d(TAG, "ID-INDEX 预索引失败: " + t);
            }

        } finally {
            if (c != null) c.close();
            sIndexing.remove();
        }
    }


    static boolean isHiddenId(long id) {
        return sHiddenIds.contains(id);
    }


    static boolean hasHiddenIdIndex() {
        return !sHiddenIds.isEmpty();
    }











    static boolean isHiddenPath(String path) {
        if (path == null || path.isEmpty()) return false;
        File dir = new File(path).getParentFile();
        while (dir != null) {
            if (new File(dir, ".nomedia").isFile()) return true;
            dir = dir.getParentFile();
        }
        return false;
    }










    private static final Uri GALLERY_LOCAL_MEDIA_URI =
            Uri.parse("content://com.oplus.gallery.database.provider.gallery/local_media");








    static int deleteLocalMediaRowsUnder(Context ctx, String dirPath) {
        if (ctx == null || dirPath == null || dirPath.isEmpty()) return 0;
        try {
            String prefix = dirPath.endsWith("/") ? dirPath : dirPath + "/";

            ContentResolver cr = ctx.getContentResolver();
            int n = cr.delete(GALLERY_LOCAL_MEDIA_URI, "_data LIKE ?", new String[] { prefix + "%" });
            if (n > 0) {
                logMark("LOCALMEDIA-DEL: 删除 " + dirPath + " 下 local_media 行 " + n
                        + " (.nomedia 实时隐藏生效)");
            }
            return n;
        } catch (Throwable t) {
            logMark("LOCALMEDIA-DEL fail: dir=" + dirPath + " e=" + t);
            return 0;
        }
    }









    static void purgeLocalMediaForHiddenDirs(Context ctx) {
        if (ctx == null) return;
        Cursor c = null;
        sIndexing.set(Boolean.TRUE);
        try {
            ContentResolver cr = ctx.getContentResolver();
            c = cr.query(GALLERY_LOCAL_MEDIA_URI, new String[] { "_id", "_data" },
                    null, null, null);
            if (c == null) return;
            java.util.LinkedHashSet<String> dirs = new java.util.LinkedHashSet<>();
            int idCol = c.getColumnIndex("_id");
            int dataCol = c.getColumnIndex("_data");
            if (c.moveToFirst() && idCol >= 0 && dataCol >= 0) {
                do {
                    String data;
                    try { data = c.getString(dataCol); } catch (Throwable t) { data = null; }
                    if (data == null || data.isEmpty()) continue;
                    if (!isHiddenPath(data)) continue;
                    File parent = new File(data).getParentFile();
                    if (parent != null) dirs.add(parent.getAbsolutePath());
                } while (c.moveToNext());
            }
            if (dirs.isEmpty()) {

                if (BuildConfig.DEBUG) {
                    Debug.d(TAG, "LOCALMEDIA-PURGE: 无隐藏目录残留, 跳过");
                }

                return;
            }
            int total = 0;
            for (String dir : dirs) {
                total += deleteLocalMediaRowsUnder(ctx, dir);
            }
            logMark("LOCALMEDIA-PURGE: 清洗 " + dirs.size() + " 个隐藏目录, 共删 " + total + " 行");
        } catch (Throwable t) {
            logMark("LOCALMEDIA-PURGE fail: " + t);
        } finally {
            if (c != null) c.close();
            sIndexing.remove();
        }
    }











    public static void driveGallerySyncForce() {
        android.content.Context ctx = sAppContext;
        if (ctx == null) return;
        long now = System.currentTimeMillis();
        sLastNotifyTs.set(now);
        driveGalleryMediaSync();

        if (BuildConfig.DEBUG) {
            Debug.d(TAG, "SYNC-DRIVE[force]: onResume 驱动相册 MediaSync 对账");
        }

    }


    public static void driveGallerySyncIfNeeded() {
        android.content.Context ctx = sAppContext;
        if (ctx == null) return;
        long now = System.currentTimeMillis();
        long last = sLastNotifyTs.get();
        if (now - last < 3000) return;
        if (!sLastNotifyTs.compareAndSet(last, now)) return;
        driveGalleryMediaSync();

        if (BuildConfig.DEBUG) {
            Debug.d(TAG, "SYNC-DRIVE: 反射驱动相册 MediaSync 对账(.nomedia 变化)");
        }

    }














    private static void driveGalleryMediaSync() {
        ClassLoader cl = sAppClassLoader;
        if (cl == null) return;
        try {
            Class<?> looCls = Class.forName("com.oplus.aiunit.vision.loo", false, cl);

            java.lang.reflect.Method getter = looCls.getDeclaredMethod("f");
            Object inst = getter.invoke(null);
            if (inst == null) return;

            java.lang.reflect.Method onChange = null;
            for (java.lang.reflect.Method m : looCls.getDeclaredMethods()) {
                if ("a".equals(m.getName())
                        && m.getParameterCount() == 3
                        && m.getParameterTypes()[0] == looCls
                        && m.getParameterTypes()[1] == boolean.class
                        && m.getParameterTypes()[2] == android.net.Uri.class) {
                    onChange = m;
                    break;
                }
            }
            if (onChange == null) return;
            onChange.setAccessible(true);

            onChange.invoke(null, inst, Boolean.FALSE,
                    MediaStore.Images.Media.getContentUri("external"));
            onChange.invoke(null, inst, Boolean.FALSE,
                    MediaStore.Video.Media.getContentUri("external"));
        } catch (Throwable t) {

            if (BuildConfig.DEBUG) {
                Debug.d(TAG, "SYNC-DRIVE 反射驱动失败: " + t);
            }

        }
    }


    static void clearCache() { }




    private static volatile java.util.ArrayList<android.os.FileObserver> sWatchers;


    private static final java.util.concurrent.ConcurrentHashMap<String, Long> sLastDirScan =
            new java.util.concurrent.ConcurrentHashMap<>();


    private static final java.util.Set<String> sMediaExts = new java.util.HashSet<>(
            java.util.Arrays.asList(
                "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "mpo",
                "mp4", "m4v", "3gp", "webm", "mov", "avi", "mkv"));













    static void rescanMediaAfterNomediaRemoved(Context ctx, String dirPath) {
        if (ctx == null || dirPath == null || dirPath.isEmpty()) return;
        long now = System.currentTimeMillis();
        String key = "scan:" + dirPath;
        Long last = sLastDirScan.get(key);
        if (last != null && now - last < 1500) return;
        sLastDirScan.put(key, now);
        new Thread(() -> {
            try { Thread.sleep(600); } catch (InterruptedException e) { return; }
            try {
                java.util.ArrayList<String> files = new java.util.ArrayList<>();
                collectMediaFiles(new File(dirPath), files, 0);
                if (files.isEmpty()) {
                    logMark("SCAN-DIR: " + dirPath + " 无可扫媒体文件(仅目录/非媒体)");
                    return;
                }
                final int BATCH = 200;
                for (int i = 0; i < files.size(); i += BATCH) {
                    int end = Math.min(i + BATCH, files.size());
                    String[] batch = files.subList(i, end).toArray(new String[0]);
                    MediaScannerConnection.scanFile(ctx, batch, null, null);
                }
                logMark("SCAN-DIR: .nomedia 已移除, 重扫 " + dirPath + " 下 "
                        + files.size() + " 个媒体文件 → MediaStore 入库");

                driveGallerySyncIfNeeded();
            } catch (Throwable t) {
                logMark("SCAN-DIR fail: " + dirPath + " e=" + t);
            }
        }, "nomedia-rescan").start();
    }


    private static void collectMediaFiles(File dir, java.util.ArrayList<String> out, int depth) {
        if (dir == null || depth > 4 || out.size() >= 1000) return;
        File[] children;
        try { children = dir.listFiles(); } catch (Throwable t) { return; }
        if (children == null) return;
        for (File f : children) {
            try {
                String n = f.getName();
                if (n.startsWith(".")) continue;
                if (f.isDirectory()) {
                    collectMediaFiles(f, out, depth + 1);
                } else {
                    int dot = n.lastIndexOf('.');
                    if (dot >= 0 && sMediaExts.contains(n.substring(dot + 1).toLowerCase())) {
                        out.add(f.getAbsolutePath());
                    }
                }
            } catch (Throwable ignored) {}
        }
    }














    public static void startNomediaWatcher(Context ctx) {
        if (ctx == null) {
            logMark("WATCHER: skip ctx=null");
            return;
        }
        synchronized (MediaQueryFilter.class) {
            if (sWatchers != null) {
                logMark("WATCHER: skip already-started (" + sWatchers.size() + ")");
                return;
            }
            sWatchers = new java.util.ArrayList<>();
        }
        final String[] roots = {
            "/storage/emulated/0/Pictures",
            "/storage/emulated/0/DCIM",
        };
        logMark("WATCHER: start collecting under Pictures/DCIM");

        new Thread(() -> {
            final int mask = android.os.FileObserver.CREATE
                | android.os.FileObserver.DELETE
                | android.os.FileObserver.MOVED_TO
                | android.os.FileObserver.MOVED_FROM
                | android.os.FileObserver.CLOSE_WRITE;
            java.util.ArrayList<android.os.FileObserver> list = new java.util.ArrayList<>();
            int skipped = 0;
            for (String root : roots) {
                File rf = new File(root);
                if (!rf.isDirectory()) { skipped++; continue; }
                java.util.ArrayDeque<File> queue = new java.util.ArrayDeque<>();
                queue.add(rf);
                while (!queue.isEmpty()) {
                    File dir = queue.poll();

                    if (list.size() >= 600) { skipped++; break; }
                    try {

                        final String watchDirAbs = dir.getAbsolutePath();
                        android.os.FileObserver w = new android.os.FileObserver(dir.getAbsolutePath(), mask) {
                            @Override public void onEvent(int event, String path) {
                                if (path != null
                                    && (path.equals(".nomedia") || path.endsWith("/.nomedia"))) {
                                    logMark("WATCHER-EVT: .nomedia changed: " + path
                                            + " in " + watchDirAbs);


                                    boolean created = (event & (android.os.FileObserver.CREATE
                                            | android.os.FileObserver.MOVED_TO)) != 0;



                                    boolean removed = (event & (android.os.FileObserver.DELETE
                                            | android.os.FileObserver.MOVED_FROM)) != 0;
                                    if (created) {
                                        deleteLocalMediaRowsUnder(sAppContext, watchDirAbs);
                                    } else if (removed) {
                                        rescanMediaAfterNomediaRemoved(sAppContext, watchDirAbs);
                                    }
                                    driveGallerySyncIfNeeded();
                                }
                            }
                        };
                        w.startWatching();
                        list.add(w);
                    } catch (Throwable t) {
                        skipped++;

                        if (skipped == 1) logMark("WATCHER: first watch fail: " + t);
                    }

                    File[] children;
                    try { children = dir.listFiles(); } catch (Throwable t) { children = null; }
                    if (children != null) {
                        for (File c : children) {
                            try {
                                if (c.isDirectory() && !c.getName().startsWith(".")) queue.add(c);
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            }
            synchronized (MediaQueryFilter.class) {
                if (list.isEmpty()) {
                    sWatchers = null;
                    logMark("WATCHER: empty, nothing watched (skipped=" + skipped + ")");
                    return;
                }
                sWatchers = list;
            }
            logMark("WATCHER: started " + list.size() + " watches (skipped=" + skipped + ") Pictures/DCIM");
        }, "nomedia-watcher").start();
    }


    private static void logMark(String s) {
        Debug.d(TAG, s);
    }










    static class FilteringCursor extends CursorWrapper {

        static final int MODE_DATA = 1;
        static final int MODE_ID = 2;

        private final Cursor mInner;
        private final int mMode;
        private final boolean mFeedIdIndex;
        private final int mDataCol;
        private final int mIdCol;
        private final ArrayList<Integer> mVisible = new ArrayList<>();
        private int mPos = -1;
        private int mHiddenCount;
        private String mHiddenSample;

        FilteringCursor(Cursor inner, int mode) {
            this(inner, mode, true);
        }

        FilteringCursor(Cursor inner, int mode, boolean feedIdIndex) {
            super(inner);
            mInner = inner;
            mMode = mode;
            mFeedIdIndex = feedIdIndex;
            mDataCol = inner.getColumnIndex("_data");
            mIdCol = inner.getColumnIndex("_id");
            build();
        }


        private void build() {
            if (mMode == MODE_DATA && mDataCol < 0) {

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



                if (mFeedIdIndex && mIdCol >= 0) {
                    try { sHiddenIds.add(mInner.getLong(mIdCol)); } catch (Throwable ignored) {}
                }
                return true;
            } else {
                long id;
                try { id = mInner.getLong(mIdCol); } catch (Throwable t) { return false; }
                if (!isHiddenId(id)) return false;
                if (mHiddenSample == null) mHiddenSample = String.valueOf(id);
                return true;
            }
        }

        int hiddenCount() { return mHiddenCount; }
        String hiddenSample() { return mHiddenSample; }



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











    public static class QueryHooker implements XposedInterface.Hooker {

        private static int sQueryCount;
        private static int sDataFiltered;
        private static int sIdFiltered;
        private static int sOtherUriCount;

        @Override public Object intercept(XposedInterface.Chain chain) throws Throwable {

            if (Boolean.TRUE.equals(sIndexing.get())) return chain.proceed();

            Object o0 = chain.getArg(0);
            if (!(o0 instanceof Uri)) return chain.proceed();
            Uri uri = (Uri) o0;
            if (!isMediaUri(uri)) {


                if (uri.toString().startsWith("content://")) {

                    if (BuildConfig.DEBUG) {
                        sOtherUriCount++;
                        if (sOtherUriCount <= 60 || sOtherUriCount % 200 == 0) {
                            Object o1 = chain.getArg(1);
                            String[] projection = (o1 instanceof String[]) ? (String[]) o1 : null;
                            Debug.d(TAG, "QUERY-FILTER[OTHER-URI] #" + sOtherUriCount
                                + " uri=" + uri + " proj=" + shortProjection(projection)
                                + " sel=" + chain.getArg(2));
                        }
                    }

                }
                return chain.proceed();
            }

            sQueryCount++;
            Object o1 = chain.getArg(1);
            String[] projection = (o1 instanceof String[]) ? (String[]) o1 : null;
            boolean hasData = hasDataColumn(projection);
            boolean hasId = hasIdColumn(projection);

            if (BuildConfig.DEBUG) {

                if (sQueryCount <= 40 || sQueryCount % 100 == 0) {
                    Debug.d(TAG, "QUERY-FILTER[probe] #" + sQueryCount + " uri=" + uri
                        + " 带_data=" + hasData + " 带_id=" + hasId
                        + " proj=" + shortProjection(projection)
                        + " sel=" + chain.getArg(2));
                }

            }

            Cursor raw = (Cursor) chain.proceed();
            if (raw == null) return null;

            int mode;
            if (hasData) {
                mode = FilteringCursor.MODE_DATA;
            } else if (hasId && hasHiddenIdIndex()) {
                mode = FilteringCursor.MODE_ID;
            } else {

                if (BuildConfig.DEBUG) {

                    Debug.d(TAG, "QUERY-FILTER: uri=" + uri + " 无 _data/_id(或索引空) → 放行");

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

                if (BuildConfig.DEBUG) {
                    Debug.d(TAG, (mode == FilteringCursor.MODE_DATA ? "QUERY-FILTER[生效]" : "QUERY-FILTER[ID生效]")
                        + " uri=" + uri + " 行数 " + before + "→" + after
                        + " 隐藏 " + filtered.hiddenCount() + " 例: " + filtered.hiddenSample()
                        + " (" + cost + "ms)");
                }

            } else if (BuildConfig.DEBUG) {

                Debug.d(TAG, (mode == FilteringCursor.MODE_DATA ? "QUERY-FILTER[无隐藏]" : "QUERY-FILTER[ID无隐藏]")
                    + " uri=" + uri + " 行数=" + before + " (" + cost + "ms)");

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
