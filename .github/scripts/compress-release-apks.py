"""Recompress native libraries and Gecko resources without changing installed files."""

import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile


def contents(apk):
    with ZipFile(apk) as archive:
        result = {}
        for entry in archive.infolist():
            if entry.filename in result:
                raise ValueError(f"Duplicate APK entry: {entry.filename}")
            with archive.open(entry) as stream:
                result[entry.filename] = (entry.compress_type, hashlib.file_digest(stream, "sha256").digest())
        return result


def signer_digest(report):
    # Build Tools 37 prefixes the signer with the signature scheme.
    label = r"(?:Signer #\d+|V\d+(?:\.\d+)? Signer:) certificate SHA-256 digest: "
    digests = {match[1].lower() for line in report.splitlines()
               if (match := re.fullmatch(label + r"([0-9a-fA-F]{64})", line.strip()))}
    if len(digests) != 1:
        raise ValueError(f"Expected one distinct APK signing certificate, found {len(digests)}")
    return digests.pop()


def signer(apksigner, apk):
    return signer_digest(subprocess.check_output([apksigner, "verify", "--print-certs", apk], text=True))


def compress(apk, apksigner, zipalign):
    original_size = apk.stat().st_size
    certificate = signer(apksigner, apk)
    with tempfile.TemporaryDirectory(dir=apk.parent) as tmp:
        work = Path(tmp)
        packed = work / "packed.apk"
        aligned = work / "aligned.apk"
        signed = work / "signed.apk"
        shutil.copyfile(apk, packed)
        with ZipFile(apk) as archive:
            targets = [
                e.filename for e in archive.infolist()
                if e.compress_type == ZIP_DEFLATED
                and (e.filename == "assets/omni.ja" or re.fullmatch(r"lib/[\w-]+/[\w.+-]+\.so", e.filename))
            ]
            if not targets:
                return
            archive.extractall(work, targets)
            for name in targets:
                # Don't embed the extraction time in the distributed APK.
                os.utime(work / name, (946684800, 946684800))

        # Replace even entries with matching size and timestamp (z2). Copy everything else.
        subprocess.run(["7z", "u", "-tzip", "-mm=Deflate", "-mx=7", "-mmt=1",
                        "-up1q1r2x2y2z2w2", packed, *targets], cwd=work, check=True)
        subprocess.run([zipalign, "4", packed, aligned], check=True)
        # Match the repository's public debug signing config used for GitHub releases.
        subprocess.run([apksigner, "sign", "--ks", "app/debug-keystore.jks", "--ks-key-alias", "debug",
                        "--ks-pass", "pass:123456", "--v1-signing-enabled", "false", "--v3-signing-enabled", "false",
                        "--v4-signing-enabled", "false", "--out", signed, aligned], check=True)
        subprocess.run([zipalign, "-c", "4", signed], check=True)
        if signer(apksigner, signed) != certificate or contents(apk) != contents(signed):
            raise ValueError(f"Repacking changed signer, payload or storage method for {apk.name}")
        saved = original_size - signed.stat().st_size
        if saved > 0:
            signed.replace(apk)
            print(f"{apk.name}: saved {saved:,} bytes")


if __name__ == "__main__":
    signer_tool, align_tool, *paths = sys.argv[1:]
    with ThreadPoolExecutor(max_workers=4) as pool:
        list(pool.map(lambda p: compress(Path(p).resolve(), signer_tool, align_tool), paths))
