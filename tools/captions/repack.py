"""Replace only ORT in the verified Sherpa AAR, failing on any missing ABI."""

import hashlib
import sys
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED


def repack(original, libs, output):
    if hashlib.sha256(original.read_bytes()).hexdigest() != "0012d9a28f15bd6fb966b62b70a75da3990512fdccce28b83098248ce4be1698":
        raise ValueError("Unexpected Sherpa AAR")
    targets = {f"jni/{abi}/libonnxruntime.so" for abi in ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")}
    with ZipFile(original) as src, ZipFile(output, "x") as dst:
        for entry in src.infolist():
            name = entry.filename
            data = src.read(entry)
            if name in targets:
                targets.remove(name)
                replacement = (libs / name).read_bytes()
                if (not replacement.startswith(b"\x7fELF") or replacement[4:6] != data[4:6]
                        or replacement[18:20] != data[18:20] or b"OrtGetApiBase\x00" not in replacement
                        or b"\x001.27.1\x00" not in replacement):
                    raise ValueError(f"Invalid runtime for {name}")
                before = entry.compress_size
                dst.writestr(name, replacement, compress_type=ZIP_DEFLATED)
                after = dst.getinfo(name).compress_size
                print(f"{name} compressed bytes {before} -> {after}")
                if after >= before:
                    raise ValueError(f"No size improvement for {name}")
            else:
                dst.writestr(entry, data)
        if targets:
            raise ValueError(f"Missing runtimes {targets}")


if __name__ == "__main__":
    repack(*map(Path, sys.argv[1:]))
