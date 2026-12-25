#!/usr/bin/env python3
"""Patch stock Oplus Notes (OppoNote2.apk) and AIWriter (AIWriter.apk) for custom ROMs:
- Strip oplus.permission.OPLUS_COMPONENT_SAFE / oppo.permission.OPPO_COMPONENT_SAFE component gates
- Strip Mind Space (com.oplus.aimemory) query and force NoteListViewModel.isSupportAiAsk() -> false
- Rebuild cleanly via apktool so Soong android_app_import signs & aligns them during ROM build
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


def patch_apk(src_apk: Path, out_apk: Path, is_notes: bool, work_dir: Path):
    decode_dir = work_dir / src_apk.stem
    if decode_dir.exists():
        shutil.rmtree(decode_dir)
    cmd = ["apktool", "d", "-f"]
    if not is_notes:
        # AIWriter only needs manifest patching (skip dex baksmali/smali for speed & reliability)
        cmd.append("-s")
    cmd += [str(src_apk), "-o", str(decode_dir)]
    run(cmd)

    strip_oplus_component_permissions(decode_dir / "AndroidManifest.xml", strip_aimemory=is_notes)
    if is_notes:
        patch_disable_mindspace(decode_dir)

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
