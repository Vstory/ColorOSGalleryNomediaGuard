#!/usr/bin/env python3
"""结构断言：R8 之后入口类与框架回调仍在，且仍是「能干活」的形状。

③ / ③b 是 grep 字符串 —— 字符串池里有 "onModuleLoaded" 不等于它是 MainHook 的方法，
也不等于这个方法有方法体。本脚本解析 class_def / method_ids，按
「类 → 方法 → 精确签名 → 是否有代码」逐条核对，并额外覆盖 ③b 完全没查的 Hooker#intercept
（hook 点真正改返回值的地方，丢了就是「装上、启用、日志全绿、功能无效」）。

用法：python3 scripts/dex-assert.py <apk>
退出码：0 全绿；1 有断言失败。debug / release 都跑（未混淆时这些断言同样成立）。
"""
import struct
import sys
import zipfile

ENTRY = "Lcom/vstory/hook/coloros/gallery3d/MainHook;"
ENTRY_SUPER = "Lio/github/libxposed/api/XposedModule;"
CALLBACKS = [
    "onModuleLoaded(Lio/github/libxposed/api/XposedModuleInterface$ModuleLoadedParam;)V",
    "onPackageReady(Lio/github/libxposed/api/XposedModuleInterface$PackageReadyParam;)V",
    "onHotReloading(Lio/github/libxposed/api/XposedModuleInterface$HotReloadingParam;)Z",
    "onHotReloaded(Lio/github/libxposed/api/XposedModuleInterface$HotReloadedParam;)V",
]
HOOKER = "Lio/github/libxposed/api/XposedInterface$Hooker;"
INTERCEPT = "intercept(Lio/github/libxposed/api/XposedInterface$Chain;)Ljava/lang/Object;"


def uleb(b, o):
    r = s = 0
    while True:
        x = b[o]
        o += 1
        r |= (x & 0x7F) << s
        if not x & 0x80:
            return r, o
        s += 7


class Dex:
    def __init__(self, b):
        self.b = b
        self.n_str, self.o_str = struct.unpack_from("<II", b, 0x38)
        self.n_type, self.o_type = struct.unpack_from("<II", b, 0x40)
        self.n_proto, self.o_proto = struct.unpack_from("<II", b, 0x48)
        self.n_method, self.o_method = struct.unpack_from("<II", b, 0x58)
        self.n_class, self.o_class = struct.unpack_from("<II", b, 0x60)

    def string(self, i):
        o = struct.unpack_from("<I", self.b, self.o_str + 4 * i)[0]
        n, o = uleb(self.b, o)
        return self.b[o:o + n].decode("utf-8", "replace")

    def type(self, i):
        if i == 0xFFFFFFFF:
            return None
        return self.string(struct.unpack_from("<I", self.b, self.o_type + 4 * i)[0])

    def proto(self, i):
        _, ret, par = struct.unpack_from("<III", self.b, self.o_proto + 12 * i)
        args = []
        if par:
            n = struct.unpack_from("<I", self.b, par)[0]
            args = [self.type(struct.unpack_from("<H", self.b, par + 4 + 2 * k)[0]) for k in range(n)]
        return self.type(ret), args

    def method(self, i):
        c, p, n = struct.unpack_from("<HHI", self.b, self.o_method + 8 * i)
        return self.string(n), self.proto(p), self.type(c)

    def type_list(self, off):
        if not off:
            return []
        n = struct.unpack_from("<I", self.b, off)[0]
        return [self.type(struct.unpack_from("<H", self.b, off + 4 + 2 * k)[0]) for k in range(n)]

    def classes(self):
        for i in range(self.n_class):
            cls, acc, sup, ifc, _src, _ann, cdata, _sv = struct.unpack_from("<IIIIIIII", self.b, self.o_class + 32 * i)
            yield self.type(cls), self.type(sup), self.type_list(ifc), cdata

    def methods_of(self, cdata):
        """direct 与 virtual 两段的 method_idx_diff 各自从 0 起算，不能连着累加。"""
        if not cdata:
            return []
        o = cdata
        sf, o = uleb(self.b, o)
        inf, o = uleb(self.b, o)
        dm, o = uleb(self.b, o)
        vm, o = uleb(self.b, o)
        for _ in range(sf + inf):
            _, o = uleb(self.b, o)
            _, o = uleb(self.b, o)
        out = []
        for cnt in (dm, vm):
            idx = 0
            for _ in range(cnt):
                d, o = uleb(self.b, o)
                _acc, o = uleb(self.b, o)
                code, o = uleb(self.b, o)
                idx += d
                out.append((idx, code))
        return out


def collect(apk):
    """→ {类描述符: {"super":…, "ifaces":[…], "methods":{签名: code_off}}}"""
    out = {}
    with zipfile.ZipFile(apk) as z:
        names = [n for n in z.namelist() if n.startswith("classes") and n.endswith(".dex")]
        if not names:
            sys.exit("::error::APK 里没有 classes*.dex")
        for name in names:
            d = Dex(z.read(name))
            for cname, sup, ifaces, cdata in d.classes():
                methods = {}
                for mi, code in d.methods_of(cdata):
                    mname, (ret, args), _owner = d.method(mi)
                    methods[f"{mname}({''.join(args)}){ret}"] = code
                out[cname] = {"super": sup, "ifaces": ifaces, "methods": methods}
    return out


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    apk = sys.argv[1]
    classes = collect(apk)
    bad = []
    print(f"════ 结构断言 {apk}（{len(classes)} 个类）")

    entry = classes.get(ENTRY)
    if not entry:
        bad.append(f"入口类 {ENTRY} 不在任何 dex 里 —— 被改名或裁掉，模块不会加载")
    else:
        if entry["super"] != ENTRY_SUPER:
            bad.append(f"入口类父类是 {entry['super']}，期望 {ENTRY_SUPER} —— 框架的 instanceof 检查会不过")
        else:
            print(f"  ✅ 入口类父类 = {ENTRY_SUPER}")
        for sig in CALLBACKS:
            code = entry["methods"].get(sig)
            if sig not in entry["methods"]:
                bad.append(f"入口类缺回调 {sig} —— 框架回调会落空")
            elif not code:
                bad.append(f"回调 {sig} 没有方法体（code_off=0）—— 被裁成空壳")
            else:
                print(f"  ✅ {sig}  code={code}")

    # Hooker#intercept：③b 只查了四个生命周期名，这条查「真正改返回值」的那一段。
    # 按 implements 判定而不是按类名，将来新增 Hooker 内部类不需要改这里。
    hookers = [c for c, v in classes.items() if HOOKER in v["ifaces"]]
    if not hookers:
        bad.append(f"没有任何类 implements {HOOKER} —— hook 装了也不会改到宿主方法")
    for c in sorted(hookers):
        code = classes[c]["methods"].get(INTERCEPT)
        if INTERCEPT not in classes[c]["methods"]:
            bad.append(f"{c} 缺 {INTERCEPT} —— hook 点会触发但改不到返回值")
        elif not code:
            bad.append(f"{c} 的 intercept 没有方法体（code_off=0）")
    if hookers:
        ok = [c for c in sorted(hookers) if classes[c]["methods"].get(INTERCEPT)]
        if ok:  # 一个都没过的情形由 bad 报，这里不印表头免得读成「全过了」
            print(f"  ✅ {len(ok)}/{len(hookers)} 个 Hooker 实现的 intercept 都在且有方法体：")
            for c in ok:
                print(f"     - {c.split('/')[-1].rstrip(';')}  code={classes[c]['methods'][INTERCEPT]}")

    if bad:
        print()
        for b in bad:
            print(f"  ❌ {b}")
        print(f"\n::error::结构断言失败 {len(bad)} 条 —— R8 破坏了入口类/回调/Hooker 的形状")
        return 1
    print("\n  ✅ 结构断言全绿")
    return 0


if __name__ == "__main__":
    sys.exit(main())
