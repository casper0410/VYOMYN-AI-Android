#!/usr/bin/env python3
"""Check a built Android APK with the Android SDK Build Tools and GNU readelf."""

import argparse
import hashlib
import shutil
import subprocess
import tempfile
from pathlib import Path
from zipfile import ZipFile

MODEL_DIR = "assets/beat_this/"
MODEL = MODEL_DIR + "small0-768-int8.onnx"
MODEL_SHA = "740a05d5c4525514a299539fef6e76b3c3a62d152629f5daf5348e9d66035a62"
RUNTIME_LIBS = {"libonnxruntime.so", "libonnxruntime4j_jni.so"}
RUNTIME_ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
PAGE_SIZES = {"arm64-v8a": 16_384, "x86_64": 16_384, "armeabi-v7a": 4_096, "x86": 4_096}


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def run(*args):
    return subprocess.check_output(args, text=True)


def verify_elf(apk, entries):
    checked = {4096: 0, 16384: 0}
    with tempfile.TemporaryDirectory() as directory:
        library = Path(directory) / "library.so"
        for entry in sorted(entries):
            abi = entry.split("/")[1]
            require(abi in PAGE_SIZES, f"Unexpected native ABI {abi}")
            page_size = PAGE_SIZES[abi]
            with apk.open(entry) as source, library.open("wb") as output:
                shutil.copyfileobj(source, output)
            segments = [line.split() for line in run("readelf", "-lW", library).splitlines()
                        if line.strip().startswith("LOAD ")]
            require(segments, f"{entry} has no ELF LOAD segments")
            for segment in segments:
                offset, address = (int(value, 16) for value in segment[1:3])
                alignment = int(segment[-1], 16)
                require(alignment >= page_size and (address - offset) % page_size == 0,
                        f"{entry}: ELF LOAD segment fails {page_size // 1024} KiB alignment")
            checked[page_size] += 1
    return checked


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--build-tools", type=Path, required=True, help="SDK Build Tools 35 or newer")
    parser.add_argument("--mode", choices=("small0", "dsp"), required=True)
    args = parser.parse_args()

    permissions = run(args.build_tools / "aapt2", "dump", "permissions", args.apk)
    require("android.permission.INTERNET" not in permissions, "APK has INTERNET permission")
    subprocess.run([args.build_tools / "zipalign", "-c", "-P", "16", "4", args.apk], check=True)

    with ZipFile(args.apk) as apk:
        names = set(apk.namelist())
        require(len(names) == len(apk.infolist()), "APK has duplicate ZIP entries")
        libraries = {name for name in names if name.startswith("lib/") and name.endswith(".so")}
        runtime = {name for name in libraries if name.rsplit("/", 1)[-1] in RUNTIME_LIBS}
        assets = {name for name in names if name.startswith(MODEL_DIR) and not name.endswith("/")}
        runtime_dex = any(
            b"Lai/onnxruntime/OrtEnvironment;" in apk.read(name)
            for name in sorted(names) if name.startswith("classes") and name.endswith(".dex")
        )
        if args.mode == "small0":
            expected = {f"lib/{abi}/{library}" for abi in RUNTIME_ABIS for library in RUNTIME_LIBS}
            require(runtime == expected and runtime_dex, "APK has incomplete ONNX Runtime packaging")
            for path in (MODEL, *(MODEL_DIR + name for name in (
                "LICENSE-Small0.txt", "LICENSE-ONNX-Runtime.txt", "ONNX-Runtime-ThirdPartyNotices.txt"
            ))):
                require(path in assets and apk.getinfo(path).file_size > 0, f"Missing or empty asset {path}")
            with apk.open(MODEL) as model:
                require(hashlib.file_digest(model, "sha256").hexdigest() == MODEL_SHA, "Small0 hash mismatch")
        else:
            require(not (runtime or runtime_dex or assets), "DSP-only APK includes Small0 or ONNX Runtime")

        count = verify_elf(apk, libraries)
    print(f"{args.mode}: no INTERNET permission, correct assets and runtime, "
          f"16 KiB ZIP alignment, {count[16384]} 64-bit ELF libraries aligned to 16 KiB, "
          f"{count[4096]} 32-bit ELF libraries aligned to 4 KiB")


if __name__ == "__main__":
    main()
