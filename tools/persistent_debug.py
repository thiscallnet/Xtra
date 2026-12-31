"""Build a debug APK in a private, reusable source mirror shared by linked worktrees."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile


ROOT = Path(__file__).resolve().parents[1]
MODULES = ("app", "database", "glide", "graphql", "models")
ROOT_FILES = ("gradlew", "gradlew.bat", "gradle.properties", "local.properties",
              "settings.gradle.kts", "build.gradle.kts")
APK = "app/build/outputs/apk/debug/app-debug.apk"
PUBLISHED_APK = "build/persistent/app-debug.apk"
SCHEMAS = "app/schemas"


def workspace(source):
    common = subprocess.check_output(
        ["git", "rev-parse", "--path-format=absolute", "--git-common-dir"],
        cwd=source, text=True, encoding="utf-8",
    ).strip()
    key = hashlib.sha256(os.fsencode(os.path.normcase(os.path.realpath(common)))).hexdigest()[:16]
    return Path(os.environ["LOCALAPPDATA"]) / "XtraBuild" / key


def check_path(path):
    if path.is_symlink() or path.is_junction():
        raise RuntimeError(f"Linked paths are unsupported in persistent builds: {path}")


def read_files(entries):
    files = {}
    for name, path in entries:
        with open(path, "rb") as stream:
            files[name] = stream.read()
    return files


def snapshot(root, paths=(*ROOT_FILES, "gradle", *MODULES, "tools/persistent-debug.gradle"),
             *, readers=1):
    # Read actual files, including uncommitted changes. Never import another
    # checkout's generated state or depend on Git timestamps for correctness.
    inputs = []

    def visit(directory, prefix):
        with os.scandir(directory) as entries:
            for entry in entries:
                if prefix in MODULES and entry.name in ("build", ".cxx", ".externalNativeBuild",
                                                        ".gradle", ".kotlin"):
                    continue
                name = f"{prefix}/{entry.name}"
                if entry.is_symlink() or entry.is_junction():
                    raise RuntimeError(f"Linked build input: {entry.path}")
                if entry.is_dir():
                    visit(entry.path, name)
                elif entry.is_file():
                    inputs.append((name, entry.path))
                else:
                    raise RuntimeError(f"Unsupported build input: {name}")

    check_path(root / "tools")
    for name in paths:
        path = root / name
        check_path(path)
        if path.is_dir():
            visit(path, name)
        elif path.is_file():
            inputs.append((name, path))
    if readers == 1:
        return read_files(inputs)

    # Spread adjacent files over readers without creating a future per file.
    batches = (inputs[i::readers] for i in range(readers))
    files = {}
    with ThreadPoolExecutor(max_workers=readers) as pool:
        for batch in pool.map(read_files, batches):
            files.update(batch)
    return files


def schemas(files):
    return {name: data for name, data in files.items() if name.startswith(SCHEMAS + "/")}


def sync(mirror, files, previous):
    obsolete = previous.keys() - files.keys()
    for name in obsolete:
        target = mirror / name
        target.unlink()
        for parent in target.parents:
            if parent == mirror or any(parent.iterdir()):
                break
            parent.rmdir()
    for name, data in files.items():
        if previous.get(name) != data:
            target = mirror / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)


def publish(source, apk, files):
    target = source / PUBLISHED_APK
    output = target.parent
    check_path(output.parent)
    check_path(output)
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=output, delete=False) as temp:
        staging = Path(temp.name)
    try:
        shutil.copyfile(apk, staging)
        if snapshot(source) != files:
            raise RuntimeError("Build inputs changed during assembly. Rerun to publish the APK.")
        staging.replace(target)
    finally:
        staging.unlink(missing_ok=True)
    print(f"Persistent APK: {target}", flush=True)


def build(source, slot, abi, workers):
    print(f"Persistent build directory: {slot}", flush=True)
    check_path(slot.parent)
    check_path(slot)
    slot.mkdir(parents=True, exist_ok=True)
    lock = slot / "busy"
    try:
        lock.mkdir()
    except FileExistsError:
        raise RuntimeError(f"Persistent build is busy or was interrupted. Check {lock}") from None
    try:
        mirror = slot / "project"
        marker = slot / "owned-v1"
        check_path(mirror)
        if not marker.is_file():
            mirror.mkdir()
            marker.touch()
        # A previous APK is only a hint that this checkout's files are warm.
        # Always read every input, regardless of the reader count.
        cold = workers > 1 and not (source / PUBLISHED_APK).is_file()
        files = snapshot(source, readers=4 if cold else 1)
        previous = snapshot(mirror)
        # Room exports are outside KSP's declared outputs. Remember the need
        # to regenerate them even if Gradle fails between sync and KSP.
        pending = slot / "rerun-room"
        check_path(pending)
        if schemas(previous) != schemas(files):
            pending.touch()
        tasks = [":database:kspDebugKotlin", "--rerun"] if pending.exists() else []
        sync(mirror, files, previous)
        del previous
        subprocess.run(
            [str(mirror / "gradlew.bat"), *tasks, ":app:assembleDebug", "--init-script",
             "tools/persistent-debug.gradle", f"--max-workers={workers}", f"-PxtraDebugAbi={abi}"],
            cwd=mirror, check=True,
        )
        if snapshot(mirror, (SCHEMAS,)) != schemas(files):
            raise RuntimeError("Room schema exports changed. Run build-debug.ps1 without "
                               "-Persistent to generate them in this worktree.")
        pending.unlink(missing_ok=True)
        publish(source, mirror / APK, files)
    except KeyboardInterrupt:
        # Gradle may still be writing. Leave the marker for explicit recovery.
        raise
    except Exception:
        lock.rmdir()
        raise
    else:
        lock.rmdir()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("abi", choices=["x86_64", "x86", "arm64-v8a", "armeabi-v7a", "universal"])
    parser.add_argument("workers", type=int, choices=[1, 2])
    args = parser.parse_args()
    if sys.version_info < (3, 12):
        parser.error("Persistent builds need Python 3.12 or newer.")
    try:
        build(ROOT, workspace(ROOT), args.abi, args.workers)
    except (OSError, RuntimeError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
