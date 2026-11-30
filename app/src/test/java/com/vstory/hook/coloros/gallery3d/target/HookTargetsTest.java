package com.vstory.hook.coloros.gallery3d.target;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import org.junit.Test;

/**
 * 只锁「声明」、不碰宿主的离线断言：形状写错一个参数、候选名漏掉包名这类手滑，编译期完全看不出来，
 * 只有装到真机跑 hook 才以 FAIL 暴露（S1 的短名 bug 正是这样漏过去的）。放在 CI 里拦，本地不跑。
 */
public final class HookTargetsTest {

    @Test
    public void nomediaCheckDeclaresStaticBooleanShape() {
        HookTargets.Target t = HookTargets.nomediaCheck();
        assertEquals("nomedia.check", t.name);
        assertEquals(boolean.class, t.ret);
        assertTrue("判定方法三版都是 public static", t.mustBeStatic);
        assertNull("类名未知时不能给方法名候选，必须交给形状唯一匹配", t.methods);
        assertEquals(4, t.params.length);
        assertEquals(String.class, t.params[0]);
        assertEquals(String.class, t.params[1]);
        assertEquals(HashMap.class, t.params[2]);
        assertEquals(HashMap.class, t.params[3]);
    }

    @Test
    public void classCandidatesAreFullyQualified() {
        // 短名会让 loadClass 去默认包找 ⇒ 必然 ClassNotFound，这是 S1 全版本 FAIL 的根因，钉死不放回
        for (String c : HookTargets.nomediaCheck().classes) {
            assertTrue("类名候选必须带包名: " + c, c.indexOf('.') > 0);
            assertTrue("类名候选必须落在 " + HookTargets.SCANNER_PACKAGE + " 包下: " + c,
                    c.startsWith(HookTargets.SCANNER_PACKAGE + "."));
        }
        assertTrue("入口类名必须带包名: " + HookTargets.ENTRY_CLASS,
                HookTargets.ENTRY_CLASS.indexOf('.') > 0);
        assertEquals(HookTargets.ENTRY_CLASS, HookTargets.nomediaEntry().classes[0]);
    }

    @Test
    public void dexPackagesArePlainPackageNames() {
        String[] pkgs = HookTargets.nomediaCheck().dexPackages;
        assertNotNull("nomedia.check 的定位主判据是 dex 形状查询，必须给扫描包", pkgs);
        for (String p : pkgs) {
            assertTrue("包前缀不能是描述符形态: " + p, p.indexOf('/') < 0 && p.indexOf(';') < 0);
            assertTrue("包前缀不能带 L 前缀: " + p, !p.startsWith("L"));
        }
    }

    @Test
    public void nomediaEntryHasNoParamsAndReturnsVoid() {
        HookTargets.Target t = HookTargets.nomediaEntry();
        assertEquals(0, t.params.length);
        assertEquals(void.class, t.ret);
        assertNotNull("入口方法名每版都变，只能靠候选表", t.methods);
        assertTrue(t.methods.length > 0);
    }
}
