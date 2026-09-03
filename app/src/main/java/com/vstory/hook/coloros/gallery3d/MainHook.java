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














public class MainHook extends XposedModule implements HookLogger {

    public static final String TAG = "GalleryNomediaGuard";

    private ClassLoader mAppClassLoader;

    private static int sHookOk;
    private static int sHookFail;
    private static StringBuilder sHookDetail;

    public MainHook() { super(); }


    private static volatile MainHook sInstance;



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

        MediaQueryFilter.sAppClassLoader = cl;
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




    static void info(String tag, String msg) {
        MainHook i = sInstance;
        if (i != null) {
            i.log(INFO, tag, msg);
        } else {
            android.util.Log.i(tag, msg);
        }
    }



    private void installHooks(ClassLoader cl) {
        sHookDetail = new StringBuilder();
        sHookOk = sHookFail = 0;


        hookNoArgVoid(cl,
            "com.oplus.gallery.framework.abilities.mediadbsync.MediaDBSyncDM",
            "j", "entry(j=startNomediaCheckTask)", new BlockHooker("MediaDBSyncDM.j"));


        hookNoArgVoid(cl,
            "com.oplus.aiunit.vision.gyq",
            "run", "task(gyq.run)", new BlockHooker("gyq.run"));



        hookNomediaCheck(cl);


        hookContentResolverQuery(cl);



        hookActivityResume(cl);





        hookGalleryProviderQuery(cl);

        log(INFO, TAG, "installHooks done: " + sHookOk + " OK / " + sHookFail + " FAIL / \n" + sHookDetail);
        sHookOk = sHookFail = 0;
        sHookDetail.setLength(0);
    }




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






    private void hookActivityResume(ClassLoader cl) {
        try {
            Class<?> cls = cl.loadClass("android.app.Activity");
            Method m = cls.getDeclaredMethod("onResume");
            hook(m).intercept(new ResumeHooker());
            sHookOk++;
            sHookDetail.append("[OK] android.app.Activity#onResume (主动刷新)\n");
        } catch (Throwable e) {
            sHookFail++;
            sHookDetail.append("[FAIL] android.app.Activity#onResume: ").append(e).append("\n");
            Debug.d(TAG, "hook fail: Activity.onResume", e);
        }
    }










    private void hookGalleryProviderQuery(ClassLoader cl) {
        String clsName = "com.oplus.gallery.foundation.database.provider.GalleryProvider";
        hookQueryProbe(cl, clsName, "query",
            new Class<?>[] { Uri.class, String[].class, String.class, String[].class, String.class },
            "GalleryProvider#query(Uri,String[],String,String[],String)");
        hookQueryProbe(cl, clsName, "query",
            new Class<?>[] { Uri.class, String[].class, String.class, String[].class,
                String.class, CancellationSignal.class },
            "GalleryProvider#query(Uri,String[],String,String[],String,CancellationSignal)");
        hookQueryProbe(cl, clsName, "query",
            new Class<?>[] { Uri.class, String[].class, Bundle.class, CancellationSignal.class },
            "GalleryProvider#query(Uri,String[],Bundle,CancellationSignal)");
    }


    private void hookQueryProbe(ClassLoader cl, String clsName, String methodName,
                                Class<?>[] paramTypes, String desc) {
        try {
            Class<?> cls = cl.loadClass(clsName);
            Method m = cls.getDeclaredMethod(methodName, paramTypes);
            hook(m).intercept(new GalleryQueryHooker(desc));
            sHookOk++;
            sHookDetail.append("[OK] ").append(desc).append(" (v1.4 filter+probe)\n");
        } catch (Throwable e) {
            sHookFail++;
            sHookDetail.append("[FAIL] ").append(desc).append(" (v1.4 filter+probe): ").append(e).append("\n");
        }
    }







    private void startHiddenIdIndexer(ClassLoader cl) {
        Thread t = new Thread(() -> {
            Object app = null;
            for (int i = 0; i < 100 && app == null; i++) {
                try {



                    ClassLoader bootish = MediaQueryFilter.class.getClassLoader();
                    if (bootish == null) bootish = cl;
                    Class<?> at = Class.forName("android.app.ActivityThread", false, bootish);
                    java.lang.reflect.Method m = at.getMethod("currentApplication");
                    app = m.invoke(null);
                } catch (Throwable ignored) {

                }
                if (app == null) {
                    try { Thread.sleep(50); } catch (InterruptedException e) { return; }
                }
            }
            if (app instanceof android.content.Context) {
                MediaQueryFilter.sAppContext = (android.content.Context) app;
                MediaQueryFilter.buildHiddenIdIndex((android.content.Context) app);
                MediaQueryFilter.startNomediaWatcher((android.content.Context) app);


                MediaQueryFilter.purgeLocalMediaForHiddenDirs((android.content.Context) app);
            } else {

                if (BuildConfig.DEBUG) {
                    Debug.d(TAG, "ID-INDEX: 未拿到 Application, 跳过预索引(仅靠实时增量)");
                }

            }
        }, "nomedia-id-indexer");
        t.setDaemon(true);
        t.start();
    }



    @Override
    public void logD(String tag, String msg) {
        log(DEBUG, tag, msg);
    }

    @Override
    public void logD(String tag, String msg, Throwable tr) {
        log(DEBUG, tag, msg, tr);
    }



    private void restoreModuleState() {
        sInstance = this;
        Debug.sLogger = this;
    }



















    static class ResumeHooker implements XposedInterface.Hooker {
        @Override public Object intercept(XposedInterface.Chain chain) throws Throwable {
            Object result = chain.proceed();
            try {
                MediaQueryFilter.driveGallerySyncForce();
            } catch (Throwable ignored) {

            }
            return result;
        }
    }






    static class GalleryQueryHooker implements XposedInterface.Hooker {
        private final String name;
        private int count;
        private static int sFiltered;
        GalleryQueryHooker(String name) { this.name = name; }

        @Override public Object intercept(XposedInterface.Chain chain) throws Throwable {

            if (Boolean.TRUE.equals(MediaQueryFilter.sIndexing.get())) return chain.proceed();


            Object o0 = chain.getArg(0);
            boolean isLocalMedia = o0 instanceof Uri
                && MediaQueryFilter.isGalleryLocalMediaUri((Uri) o0);
            Object o1 = chain.getArg(1);
            String[] projection = (o1 instanceof String[]) ? (String[]) o1 : null;
            boolean hasData = MediaQueryFilter.hasDataColumn(projection);

            Object result = chain.proceed();



            if (isLocalMedia && hasData && result instanceof android.database.Cursor) {
                android.database.Cursor raw = (android.database.Cursor) result;
                long t0 = System.currentTimeMillis();
                int before = raw.getCount();
                MediaQueryFilter.FilteringCursor filtered =
                    new MediaQueryFilter.FilteringCursor(raw, MediaQueryFilter.FilteringCursor.MODE_DATA, false);
                int after = filtered.getCount();
                long cost = System.currentTimeMillis() - t0;

                if (BuildConfig.DEBUG) {
                    if (filtered.hiddenCount() > 0) {
                        sFiltered++;
                        Debug.d(TAG, "GPQ-FILTER[生效] #" + (++count) + " " + name
                            + " uri=" + o0 + " 行数 " + before + "→" + after
                            + " 隐藏 " + filtered.hiddenCount() + " 例: " + filtered.hiddenSample()
                            + " (" + cost + "ms)");
                    } else if (count <= 60 || count % 200 == 0) {
                        Debug.d(TAG, "GPQ-FILTER[无隐藏] #" + (++count) + " " + name
                            + " uri=" + o0 + " 行数=" + before + " (" + cost + "ms)");
                    }
                }

                return filtered;
            }



            if (BuildConfig.DEBUG) {
                count++;
                if (count <= 60 || count % 200 == 0) {
                    try {
                        String proj = "";
                        if (o1 instanceof String[]) {
                            String[] arr = (String[]) o1;
                            StringBuilder sb = new StringBuilder("[");
                            int max = Math.min(arr.length, 12);
                            for (int i = 0; i < max; i++) {
                                if (i > 0) sb.append(",");
                                sb.append(arr[i]);
                            }
                            if (arr.length > max) sb.append(",...").append(arr.length);
                            proj = sb.append("]").toString();
                        }
                        String rows = "?";
                        if (result instanceof android.database.Cursor) {
                            rows = String.valueOf(((android.database.Cursor) result).getCount());
                        }
                        Debug.d(TAG, "GPQ[probe] #" + count + " " + name
                            + " uri=" + o0 + " proj=" + proj + " rows=" + rows);
                    } catch (Throwable ignored) {}
                }
            }

            return result;
        }
    }







    static class BlockHooker implements XposedInterface.Hooker {
        private final String name;
        private int count;
        BlockHooker(String name) { this.name = name; }

        @Override public Object intercept(XposedInterface.Chain chain) throws Throwable {
            count++;
            if (count == 1) {
                MainHook.info(TAG, "🏁 HOOK-生效[" + name + "] 第1次被调用 → 已短路(.nomedia 保护生效)");
            } else if (count % 50 == 1) {

                if (BuildConfig.DEBUG) {
                    Debug.d(TAG, "HOOK[" + name + "] 已第 " + count + " 次被调用, 持续短路");
                }

            }
            return null;
        }
    }








    static class NomediaCheckHooker implements XposedInterface.Hooker {
        private static final HashSet<String> sSeenDirs = new HashSet<>();
        private static int sCount;

        @Override public Object intercept(XposedInterface.Chain chain) throws Throwable {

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

            return Boolean.FALSE;
        }
    }
}
