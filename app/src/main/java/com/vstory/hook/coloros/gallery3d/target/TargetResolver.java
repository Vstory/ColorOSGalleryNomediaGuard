package com.vstory.hook.coloros.gallery3d.target;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 把 {@link HookTargets.Target} 解析成真实 {@link Method}。
 *
 * <p>宁可返回 null 也不猜：命中多个候选时视为失败（同名撞义在相册里真实发生过 —— 17.24.84 的
 * {@code gyq} 与 16.50.46 的同名类毫无关系），让调用方记录 FAIL 而不是 hook 到错误代码。
 */
public final class TargetResolver {

    private TargetResolver() {}

    public interface Reporter {
        void ok(String target, Method method, String note);

        void fail(String target, String reason);

        /** 过程信息（dex 候选清单、回退原因），不参与 OK/FAIL 计数。 */
        default void note(String msg) {}
    }

    public static Method resolve(ClassLoader cl, HookTargets.Target t, Reporter r) {
        if (t.dexPackages != null) {
            Method byDex = DexFinder.findByShape(cl, t, r::note);
            if (byDex != null) {
                r.ok(t.name, byDex, byDex.getDeclaringClass().getName());
                return byDex;
            }
            r.note("[dex-MISS] " + t.name + " 形状未唯一命中，回退名字候选");
        }
        StringBuilder tried = new StringBuilder();
        for (String cn : t.classes) {
            Class<?> cls;
            try {
                cls = cl.loadClass(cn);
            } catch (Throwable e) {
                tried.append(cn).append("(no class) ");
                continue;
            }
            List<Method> hits = find(cls, t);
            if (hits.size() == 1) {
                r.ok(t.name, hits.get(0), cls.getName());
                return hits.get(0);
            }
            if (hits.size() > 1) {
                r.fail(t.name, "ambiguous in " + cn + " : " + hits);
                return null;
            }
            tried.append(cn).append("(no match) ");
        }
        r.fail(t.name, "not found; " + tried);
        return null;
    }

    private static List<Method> find(Class<?> cls, HookTargets.Target t) {
        List<Method> hits = new ArrayList<>();
        if (t.methods != null) {
            for (String mn : t.methods) {
                try {
                    Method m = cls.getDeclaredMethod(mn, t.params);
                    if (matches(m, t)) {
                        hits.add(m);
                    }
                } catch (Throwable ignored) {
                    // 该候选名在本版本不存在，属正常
                }
            }
            return hits;
        }
        for (Method m : cls.getDeclaredMethods()) {
            if (matches(m, t)) {
                hits.add(m);
            }
        }
        return hits;
    }

    private static boolean matches(Method m, HookTargets.Target t) {
        return m.getReturnType() == t.ret
                && Arrays.equals(m.getParameterTypes(), t.params)
                && Modifier.isStatic(m.getModifiers()) == t.mustBeStatic;
    }
}
