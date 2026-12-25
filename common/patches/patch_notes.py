#!/usr/bin/env python3
"""Patch stock Oplus Notes (OppoNote2.apk) and AIWriter (AIWriter.apk) for custom ROMs:
- Strip oplus.permission.OPLUS_COMPONENT_SAFE / oppo.permission.OPPO_COMPONENT_SAFE component gates
- Strip Mind Space (com.oplus.aimemory) query and force NoteListViewModel.isSupportAiAsk() -> false
- Rebuild cleanly via apktool so Soong android_app_import signs & aligns them during ROM build
- For AIWriter: patch missing oplus-fwk.jar APIs (Settings$Secure, OplusSplitScreenManager,
  FlexibleWindowManager.startActivityInTask, OplusWindowManager, OplusZoomWindowManager,
  IOplusSplitScreenObserver, OplusAppSwitchObserver, IActivityManager$Stub,
  ViewExtractSDK, OplusInputMethodManager) and strip MindMap cleanly (fixing OfficeView
  blank pill / missing Tables card)
"""

import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

DUMPS_ROOT = Path("/run/media/sathiya/data/dumps")
NOTES_ROOT = Path("/run/media/sathiya/data/Lunaris-CLO-Revived/vendor/oplus/notes")


def run(cmd):
    print("+", " ".join(str(c) for c in cmd), flush=True)
    subprocess.run(cmd, check=True)


def strip_oplus_component_permissions(manifest_path: Path, strip_aimemory: bool = False):
    text = manifest_path.read_text(encoding="utf-8")
    orig = text
    # Remove component-level Oplus/Oppo safe permissions that block binding on AOSP/CLO custom ROMs
    text = re.sub(r'\s+android:permission="oplus\.permission\.OPLUS_COMPONENT_SAFE"', "", text)
    text = re.sub(r'\s+android:permission="oppo\.permission\.OPPO_COMPONENT_SAFE"', "", text)
    if strip_aimemory:
        text = re.sub(r'\s*<package android:name="com\.oplus\.aimemory"\s*/>\s*\n?', "\n", text)
    if text != orig:
        manifest_path.write_text(text, encoding="utf-8")
        print(f"  patched {manifest_path.name}")


def patch_disable_mindspace(decode_dir: Path):
    patched = 0
    for smali in decode_dir.glob("smali*/com/nearme/note/main/note/NoteListViewModel.smali"):
        text = smali.read_text(encoding="utf-8")
        pattern = re.compile(
            r"(\.method public final isSupportAiAsk\(\)Z\n).*?(\.end method)",
            re.DOTALL,
        )
        replacement = (
            r"\1"
            "    .locals 1\n\n"
            "    const/4 v0, 0x0\n\n"
            "    return v0\n"
            r"\2"
        )
        new_text, count = pattern.subn(replacement, text, count=1)
        if count > 0:
            smali.write_text(new_text, encoding="utf-8")
            patched += count
            print(f"  patched NoteListViewModel.isSupportAiAsk() -> false in {smali.relative_to(decode_dir)}")
    if patched == 0:
        print("  WARNING: NoteListViewModel.isSupportAiAsk() not found!", file=sys.stderr)


def write_aiwriter_stubs(decode_dir: Path):
    base = decode_dir / "smali_classes2" / "com" / "oplus"
    ve = base / "viewextract"
    ve.mkdir(parents=True, exist_ok=True)
    (ve / "ViewExtractSDK$OnExtractViewTreeCallback.smali").write_text(
        ".class public interface abstract Lcom/oplus/viewextract/ViewExtractSDK$OnExtractViewTreeCallback;\n"
        ".super Ljava/lang/Object;\n\n"
        ".method public onError(I)V\n"
        "    .locals 0\n\n"
        "    return-void\n"
        ".end method\n",
        encoding="utf-8",
    )
    (ve / "ViewExtractSDK$OnExtractBitmapCallback.smali").write_text(
        ".class public interface abstract Lcom/oplus/viewextract/ViewExtractSDK$OnExtractBitmapCallback;\n"
        ".super Ljava/lang/Object;\n",
        encoding="utf-8",
    )
    (ve / "ViewExtractSDK$OnExtractBitmapsCallback.smali").write_text(
        ".class public interface abstract Lcom/oplus/viewextract/ViewExtractSDK$OnExtractBitmapsCallback;\n"
        ".super Ljava/lang/Object;\n",
        encoding="utf-8",
    )
    (ve / "ViewExtractSDK.smali").write_text(
        ".class public Lcom/oplus/viewextract/ViewExtractSDK;\n"
        ".super Ljava/lang/Object;\n\n"
        ".method public constructor <init>()V\n    .locals 0\n    invoke-direct {p0}, Ljava/lang/Object;-><init>()V\n    return-void\n.end method\n\n"
        ".method public static getViewUniqueId(Landroid/view/autofill/AutofillId;)I\n    .locals 1\n    const/4 v0, 0x0\n    return v0\n.end method\n\n"
        ".method public static getBitmapBytViewUniqueId(Lcom/oplus/viewextract/ViewExtractSDK$OnExtractBitmapCallback;Ljava/lang/String;Landroid/os/Bundle;ILandroid/os/ParcelFileDescriptor;)V\n    .locals 0\n    return-void\n.end method\n\n"
        ".method public static getBitmapByViewViewUniqueIds(Lcom/oplus/viewextract/ViewExtractSDK$OnExtractBitmapsCallback;Ljava/lang/String;Landroid/os/Bundle;Ljava/util/ArrayList;Ljava/util/ArrayList;)V\n    .locals 0\n    return-void\n.end method\n\n"
        ".method public static requestSpecificViewExtract(Lcom/oplus/viewextract/ViewExtractSDK$OnExtractViewTreeCallback;Landroid/os/Bundle;Ljava/lang/String;)V\n    .locals 1\n    if-eqz p0, :cond_0\n    const/4 v0, -0x1\n    invoke-interface {p0, v0}, Lcom/oplus/viewextract/ViewExtractSDK$OnExtractViewTreeCallback;->onError(I)V\n    :cond_0\n    return-void\n.end method\n\n"
        ".method public static requestViewExtractTree(Lcom/oplus/viewextract/ViewExtractSDK$OnExtractViewTreeCallback;Landroid/os/Bundle;Ljava/lang/String;)V\n    .locals 1\n    if-eqz p0, :cond_0\n    const/4 v0, -0x1\n    invoke-interface {p0, v0}, Lcom/oplus/viewextract/ViewExtractSDK$OnExtractViewTreeCallback;->onError(I)V\n    :cond_0\n    return-void\n.end method\n",
        encoding="utf-8",
    )

    ime = base / "view" / "inputmethod"
    ime.mkdir(parents=True, exist_ok=True)
    (ime / "OplusInputMethodObserver.smali").write_text(
        ".class public Lcom/oplus/view/inputmethod/OplusInputMethodObserver;\n"
        ".super Ljava/lang/Object;\n\n"
        ".method public constructor <init>()V\n    .locals 0\n    invoke-direct {p0}, Ljava/lang/Object;-><init>()V\n    return-void\n.end method\n\n"
        ".method public onVisibilityChanged(Z)V\n    .locals 0\n    return-void\n.end method\n",
        encoding="utf-8",
    )
    (ime / "OplusInputMethodManager.smali").write_text(
        ".class public Lcom/oplus/view/inputmethod/OplusInputMethodManager;\n"
        ".super Ljava/lang/Object;\n\n"
        ".field private static final sInstance:Lcom/oplus/view/inputmethod/OplusInputMethodManager;\n\n"
        ".method static constructor <clinit>()V\n    .locals 1\n    new-instance v0, Lcom/oplus/view/inputmethod/OplusInputMethodManager;\n    invoke-direct {v0}, Lcom/oplus/view/inputmethod/OplusInputMethodManager;-><init>()V\n    sput-object v0, Lcom/oplus/view/inputmethod/OplusInputMethodManager;->sInstance:Lcom/oplus/view/inputmethod/OplusInputMethodManager;\n    return-void\n.end method\n\n"
        ".method public constructor <init>()V\n    .locals 0\n    invoke-direct {p0}, Ljava/lang/Object;-><init>()V\n    return-void\n.end method\n\n"
        ".method public static getInstance()Lcom/oplus/view/inputmethod/OplusInputMethodManager;\n    .locals 1\n    sget-object v0, Lcom/oplus/view/inputmethod/OplusInputMethodManager;->sInstance:Lcom/oplus/view/inputmethod/OplusInputMethodManager;\n    return-object v0\n.end method\n\n"
        ".method public getInputMethodWindowVisibleHeight(Landroid/content/Context;)I\n    .locals 1\n    const/4 v0, 0x0\n    return v0\n.end method\n\n"
        ".method public hideCurrentInputMethod()V\n    .locals 0\n    return-void\n.end method\n\n"
        ".method public registerInputMethodObserver(Lcom/oplus/view/inputmethod/OplusInputMethodObserver;I)Z\n    .locals 0\n    const/4 p1, 0x0\n    return p1\n.end method\n\n"
        ".method public registerInputMethodSynergyService(Landroid/content/ComponentName;Z)V\n    .locals 0\n    return-void\n.end method\n\n"
        ".method public unregisterInputMethodObserver(Lcom/oplus/view/inputmethod/OplusInputMethodObserver;)Z\n    .locals 0\n    const/4 p1, 0x0\n    return p1\n.end method\n",
        encoding="utf-8",
    )


def strip_aiwriter_mindmap(decode_dir: Path):
    import json

    manifest = decode_dir / "AndroidManifest.xml"
    text = manifest.read_text(encoding="utf-8")
    text = re.sub(
        r'\s*<provider[^>]*com\.oplus\.aiwriter\.subkit\.mindmap\.plugin\.PluginProvider[^>]*/>\s*\n?',
        "\n",
        text,
    )
    manifest.write_text(text, encoding="utf-8")

    rule_path = decode_dir / "assets" / "default_config_rule_info.json"
    if rule_path.exists():
        data = json.loads(rule_path.read_text(encoding="utf-8"))
        data["kitRuleInfoArray"] = [e for e in data.get("kitRuleInfoArray", []) if e.get("kitName") != "mindMap"]
        for e in data["kitRuleInfoArray"]:
            if e.get("kitName") == "KitMainPage" and "ext" in e:
                ext = json.loads(e["ext"])
                if "officeArea" in ext:
                    ext["officeArea"] = [k for k in ext["officeArea"] if k != "mindMap"]
                e["ext"] = json.dumps(ext, separators=(",", ":"))
        rule_path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")

    base_path = decode_dir / "assets" / "default_config_base_info.json"
    if base_path.exists():
        data = json.loads(base_path.read_text(encoding="utf-8"))
        data["kitBaseInfoArray"] = [e for e in data.get("kitBaseInfoArray", []) if e.get("kitName") != "mindMap"]
        base_path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")

    office = decode_dir / "smali_classes2" / "com" / "oplus" / "aiwriter" / "subkit" / "mainpage" / "office" / "OfficeView.smali"
    if office.exists():
        ot = office.read_text(encoding="utf-8")
        ot = ot.replace("filled-new-array {p1, p2, v0}, [Lkotlin/Pair;", "filled-new-array {p1, v0}, [Lkotlin/Pair;")
        old_block = (
            "    invoke-virtual {p0}, Landroid/view/View;->getContext()Landroid/content/Context;\n\n"
            "    move-result-object v5\n\n"
            "    invoke-static {v5}, Landroid/view/LayoutInflater;->from(Landroid/content/Context;)Landroid/view/LayoutInflater;\n\n"
            "    move-result-object v5\n\n"
            "    const/4 v6, 0x1\n\n"
            "    invoke-static {v5, p0, v6}, LI1/b;->c(Landroid/view/LayoutInflater;Landroid/view/ViewGroup;Z)LI1/b;\n\n"
            "    move-result-object v5\n\n"
            "    const-string v7, \"inflate(...)\"\n\n"
            "    invoke-static {v5, v7}, Lkotlin/jvm/internal/Intrinsics;->checkNotNullExpressionValue(Ljava/lang/Object;Ljava/lang/String;)V\n\n"
            "    iget-object v7, p0, Lcom/oplus/aiwriter/subkit/mainpage/office/OfficeView;->a:Ljava/util/Map;\n\n"
            "    invoke-interface {v7, v3}, Ljava/util/Map;->get(Ljava/lang/Object;)Ljava/lang/Object;\n\n"
            "    move-result-object v7\n\n"
            "    check-cast v7, [I\n\n"
            "    if-nez v7, :cond_2\n\n"
            "    new-array v7, v0, [I\n\n"
            "    :cond_2\n"
            "    array-length v8, v7\n\n"
            "    const/4 v9, 0x2\n\n"
            "    if-ge v8, v9, :cond_3\n\n"
            "    return-void\n\n"
            "    :cond_3"
        )
        new_block = (
            "    iget-object v7, p0, Lcom/oplus/aiwriter/subkit/mainpage/office/OfficeView;->a:Ljava/util/Map;\n\n"
            "    invoke-interface {v7, v3}, Ljava/util/Map;->get(Ljava/lang/Object;)Ljava/lang/Object;\n\n"
            "    move-result-object v7\n\n"
            "    check-cast v7, [I\n\n"
            "    if-nez v7, :cond_2\n\n"
            "    add-int/lit8 v1, v1, -0x1\n\n"
            "    goto/16 :goto_1\n\n"
            "    :cond_2\n"
            "    array-length v8, v7\n\n"
            "    const/4 v9, 0x2\n\n"
            "    if-ge v8, v9, :cond_3\n\n"
            "    add-int/lit8 v1, v1, -0x1\n\n"
            "    goto/16 :goto_1\n\n"
            "    :cond_3\n"
            "    invoke-virtual {p0}, Landroid/view/View;->getContext()Landroid/content/Context;\n\n"
            "    move-result-object v5\n\n"
            "    invoke-static {v5}, Landroid/view/LayoutInflater;->from(Landroid/content/Context;)Landroid/view/LayoutInflater;\n\n"
            "    move-result-object v5\n\n"
            "    const/4 v6, 0x1\n\n"
            "    invoke-static {v5, p0, v6}, LI1/b;->c(Landroid/view/LayoutInflater;Landroid/view/ViewGroup;Z)LI1/b;\n\n"
            "    move-result-object v5\n\n"
            "    const-string v8, \"inflate(...)\"\n\n"
            "    invoke-static {v5, v8}, Lkotlin/jvm/internal/Intrinsics;->checkNotNullExpressionValue(Ljava/lang/Object;Ljava/lang/String;)V"
        )
        ot = ot.replace(old_block, new_block, 1)
        office.write_text(ot, encoding="utf-8")


def patch_aiwriter_fwk(decode_dir: Path):
    s2 = decode_dir / "smali_classes2" / "com" / "oplus" / "aiwriter"

    z_file = s2 / "utils" / "Z.smali"
    if z_file.exists():
        t = z_file.read_text(encoding="utf-8")
        t = t.replace(
            "invoke-static {p0, v1, v0}, Lcom/oplus/wrapper/provider/Settings$Secure;->getStringForUser(Landroid/content/ContentResolver;Ljava/lang/String;I)Ljava/lang/String;",
            "invoke-static {p0, v1}, Landroid/provider/Settings$Secure;->getString(Landroid/content/ContentResolver;Ljava/lang/String;)Ljava/lang/String;",
        )
        t = t.replace(
            "invoke-static {p0, v1, v0}, Lcom/oplus/wrapper/provider/Settings$Secure;->getIntForUser(Landroid/content/ContentResolver;Ljava/lang/String;I)I",
            "invoke-static {p0, v1, v0}, Landroid/provider/Settings$Secure;->getInt(Landroid/content/ContentResolver;Ljava/lang/String;I)I",
        )
        z_file.write_text(t, encoding="utf-8")

    su_file = s2 / "utils" / "ScreenUtils.smali"
    if su_file.exists():
        t = su_file.read_text(encoding="utf-8")
        t = re.sub(
            r"(\.method public static final k\(\)Z\n).*?(\.end method)",
            r"\1    .locals 1\n    .annotation runtime Lkotlin/jvm/JvmStatic;\n    .end annotation\n\n    const/4 v0, 0x0\n\n    return v0\n\2",
            t,
            count=1,
            flags=re.DOTALL,
        )
        su_file.write_text(t, encoding="utf-8")

    y_file = s2 / "utils" / "y.smali"
    if y_file.exists():
        t = y_file.read_text(encoding="utf-8")
        t = re.sub(
            r"(\.method public static final f\(Landroid/content/Intent;I\)V\n).*?(\.end method)",
            r"\1    .locals 1\n    .param p0    # Landroid/content/Intent;\n        .annotation build Lorg/jetbrains/annotations/Nullable;\n        .end annotation\n    .end param\n    .annotation runtime Lkotlin/jvm/JvmStatic;\n    .end annotation\n\n"
            "    if-nez p0, :cond_0\n    return-void\n    :cond_0\n    :try_start_0\n"
            "    const/high16 v0, 0x10000000\n    invoke-virtual {p0, v0}, Landroid/content/Intent;->addFlags(I)Landroid/content/Intent;\n"
            "    sget-object v0, Lcom/oplus/aiwriter/utils/d;->a:Lcom/oplus/aiwriter/utils/d;\n"
            "    invoke-virtual {v0}, Lcom/oplus/aiwriter/utils/d;->a()Landroid/app/Application;\n"
            "    move-result-object v0\n    if-eqz v0, :cond_1\n"
            "    invoke-virtual {v0, p0}, Landroid/content/Context;->startActivity(Landroid/content/Intent;)V\n"
            "    :cond_1\n    return-void\n    :catchall_0\n    move-exception p0\n    return-void\n"
            r"\2",
            t,
            count=1,
            flags=re.DOTALL,
        )
        y_file.write_text(t, encoding="utf-8")

    g_file = s2 / "utils" / "G.smali"
    if g_file.exists():
        t = g_file.read_text(encoding="utf-8")
        t = re.sub(
            r"(\.method public static final l\(Ljava/lang/String;\)I\n).*?(\.end method)",
            r"\1    .locals 1\n    .annotation runtime Lkotlin/jvm/JvmStatic;\n    .end annotation\n\n    const/4 p0, 0x0\n\n    return p0\n\2",
            t,
            count=1,
            flags=re.DOTALL,
        )
        t = re.sub(
            r"new-instance (v\d+), Landroid/view/OplusWindowManager;\s+invoke-direct \{\1\}, Landroid/view/OplusWindowManager;-><init>\(\)V\s+invoke-virtual \{\1\}, Landroid/view/OplusWindowManager;->getAllVisibleWindowInfo\(\)Ljava/util/List;\s+move-result-object \1",
            r"const/4 \1, 0x0",
            t,
        )
        g_file.write_text(t, encoding="utf-8")

    yy_file = s2 / "utils" / "Y.smali"
    if yy_file.exists():
        t = yy_file.read_text(encoding="utf-8")
        t = re.sub(
            r"new-instance (v\d+), Landroid/view/OplusWindowManager;\s+invoke-direct \{\1\}, Landroid/view/OplusWindowManager;-><init>\(\)V\s+invoke-virtual \{\1\}, Landroid/view/OplusWindowManager;->getAllVisibleWindowInfo\(\)Ljava/util/List;\s+move-result-object \1",
            r"const/4 \1, 0x0",
            t,
        )
        yy_file.write_text(t, encoding="utf-8")

    sso_file = s2 / "runtime" / "listener" / "AppSplitScreenObserver.smali"
    if sso_file.exists():
        t = sso_file.read_text(encoding="utf-8")
        t = re.sub(
            r"(\.method public final registerSplitScreenObserver\(Lkotlin/jvm/functions/Function0;\)V\n.*?sput-object p1, Lcom/oplus/aiwriter/runtime/listener/AppSplitScreenObserver;->callback:Lkotlin/jvm/functions/Function0;\n).*?(\.end method)",
            r"\1\n    return-void\n\2",
            t,
            count=1,
            flags=re.DOTALL,
        )
        t = re.sub(
            r"(\.method public final unregisterSplitScreenObserver\(\)V\n).*?(\.end method)",
            r"\1    .locals 0\n\n    return-void\n\2",
            t,
            count=1,
            flags=re.DOTALL,
        )
        sso_file.write_text(t, encoding="utf-8")

    krtm_file = s2 / "runtime" / "KitRunningTimeManager.smali"
    if krtm_file.exists():
        t = krtm_file.read_text(encoding="utf-8")
        t = t.replace(
            "    :try_start_0\n    sget-object p0, Lkotlin/Result;->Companion:Lkotlin/Result$Companion;\n\n    new-instance p0, Landroid/view/OplusWindowManager;\n\n    invoke-direct {p0}, Landroid/view/OplusWindowManager;-><init>()V\n\n    const/4 v0, 0x0\n\n    invoke-virtual {p0, v0}, Landroid/view/OplusWindowManager;->getVisibleWindowInfo(I)Ljava/util/List;",
            "    const/4 p0, 0x0\n\n    return-object p0\n    :try_start_0\n    sget-object p0, Lkotlin/Result;->Companion:Lkotlin/Result$Companion;\n\n    new-instance p0, Landroid/view/OplusWindowManager;\n\n    invoke-direct {p0}, Landroid/view/OplusWindowManager;-><init>()V\n\n    const/4 v0, 0x0\n\n    invoke-virtual {p0, v0}, Landroid/view/OplusWindowManager;->getVisibleWindowInfo(I)Ljava/util/List;",
            1,
        )
        t = re.sub(
            r"(\.method private final n0\(Landroid/content/Context;Ljava/lang/String;\)Z\n).*?(\.end method)",
            r"\1    .locals 0\n\n    const/4 p0, 0x0\n\n    return p0\n\2",
            t,
            count=1,
            flags=re.DOTALL,
        )
        krtm_file.write_text(t, encoding="utf-8")

    krt_file = s2 / "runtime" / "KitRunningTime.smali"
    if krt_file.exists():
        t = krt_file.read_text(encoding="utf-8")
        t = t.replace(
            "    invoke-static {}, Lcom/oplus/view/inputmethod/OplusInputMethodManager;->getInstance()Lcom/oplus/view/inputmethod/OplusInputMethodManager;\n\n    move-result-object p0\n\n    invoke-virtual {p0}, Lcom/oplus/view/inputmethod/OplusInputMethodManager;->hideCurrentInputMethod()V\n\n",
            "",
        )
        krt_file.write_text(t, encoding="utf-8")

    kwsm_file = s2 / "runtime" / "KitWindowStateManager.smali"
    if kwsm_file.exists():
        t = kwsm_file.read_text(encoding="utf-8")
        for sig in [
            r"(\.method private final h\(\)V\n).*?(\.end method)",
            r"(\.method private final n\(\)V\n).*?(\.end method)",
            r"(\.method public static final g\(Landroid/content/Context;Landroid/content/ComponentName;\)V\n).*?(\.end method)",
            r"(\.method private final m\(Landroid/content/Context;\)V\n).*?(\.end method)",
        ]:
            t = re.sub(sig, r"\1    .locals 0\n\n    return-void\n\2", t, count=1, flags=re.DOTALL)
        kwsm_file.write_text(t, encoding="utf-8")

    amc_file = s2 / "utils" / "ActivityManagerCompat.smali"
    if amc_file.exists():
        t = amc_file.read_text(encoding="utf-8")
        t = re.sub(
            r"(\.method private static final loadService\(\)Lcom/oplus/wrapper/app/IActivityManager;\n).*?(\.end method)",
            r"\1    .locals 1\n    .annotation runtime Lkotlin/jvm/JvmStatic;\n    .end annotation\n\n    const/4 v0, 0x0\n\n    return-object v0\n\2",
            t,
            count=1,
            flags=re.DOTALL,
        )
        for sig in [
            r"(\.method private static final registerProcessObserver\(\)V\n).*?(\.end method)",
            r"(\.method private static final unregisterProcessObserver\(\)V\n).*?(\.end method)",
        ]:
            t = re.sub(sig, r"\1    .locals 0\n    .annotation runtime Lkotlin/jvm/JvmStatic;\n    .end annotation\n\n    return-void\n\2", t, count=1, flags=re.DOTALL)
        amc_file.write_text(t, encoding="utf-8")

    write_aiwriter_stubs(decode_dir)
    strip_aiwriter_mindmap(decode_dir)


def patch_apk(src_apk: Path, out_apk: Path, is_notes: bool, work_dir: Path):
    decode_dir = work_dir / src_apk.stem
    if decode_dir.exists():
        shutil.rmtree(decode_dir)
    cmd = ["apktool", "d", "-f", str(src_apk), "-o", str(decode_dir)]
    run(cmd)

    strip_oplus_component_permissions(decode_dir / "AndroidManifest.xml", strip_aimemory=is_notes)
    if is_notes:
        patch_disable_mindspace(decode_dir)
    else:
        patch_aiwriter_fwk(decode_dir)

    out_apk.parent.mkdir(parents=True, exist_ok=True)
    run(["apktool", "b", str(decode_dir), "-o", str(out_apk)])
    shutil.rmtree(decode_dir, ignore_errors=True)
    print(f"  built {out_apk} ({out_apk.stat().st_size // (1024 * 1024)} MB)")


def process_device(device: str):
    print(f"\n=== Processing {device} ===", flush=True)
    dump = DUMPS_ROOT / device / "my_stock"
    notes_src = dump / "del-app" / "OppoNote2" / "OppoNote2.apk"
    writer_src = dump / "app" / "AIWriter" / "AIWriter.apk"

    blobs_base = NOTES_ROOT / device / "blobs" / "proprietary" / "system_ext"
    notes_out = blobs_base / "app" / "OppoNote2" / "OppoNote2.apk"
    writer_out = blobs_base / "priv-app" / "AIWriter" / "AIWriter.apk"

    with tempfile.TemporaryDirectory(prefix=f"oplus_notes_{device}_") as tmp:
        work = Path(tmp)
        patch_apk(notes_src, notes_out, is_notes=True, work_dir=work)
        patch_apk(writer_src, writer_out, is_notes=False, work_dir=work)


def main():
    devices = sys.argv[1:] if len(sys.argv) > 1 else ["avalon", "audi"]
    for dev in devices:
        process_device(dev)


if __name__ == "__main__":
    main()
