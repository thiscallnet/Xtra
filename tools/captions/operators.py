"""Generate a CPU kernel list from the exact models installed by Xtra."""

import hashlib
import subprocess
import sys
import tarfile
from pathlib import Path
from urllib.request import urlopen


def download(name, digest):
    with urlopen("https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" + name,
                 timeout=120) as response:
        data = response.read()
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError(f"Unexpected download for {name}")
    path = Path(name)
    path.write_bytes(data)
    return path


def main():
    root = "sherpa-onnx-moonshine-tiny-en-quantized-2026-02-27"
    archive = download(root + ".tar.bz2", "9ec31b342d8fa3240c3b81b8f82e1cf7e3ac467c93ca5a999b741d5887164f8d")
    vad = download("silero_vad.onnx", "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6")
    models = Path("models")
    models.mkdir()
    vad.rename(models / vad)
    with tarfile.open(archive) as tar:
        for name in ("encoder_model.ort", "decoder_model_merged.ort", "tokens.txt"):
            with tar.extractfile(f"{root}/{name}") as source:
                (models / name).write_bytes(source.read())

    # Silero loads as ONNX. Include kernels introduced by CPU graph optimization
    # as well as the original graph and both pre-optimized Moonshine graphs.
    import onnxruntime as ort
    opts = ort.SessionOptions()
    opts.optimized_model_filepath = str(models / "vad.optimized.ort")
    opts.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_EXTENDED
    ort.InferenceSession(str(models / vad), opts, providers=["CPUExecutionProvider"])
    configs = []
    for fmt in ("ONNX", "ORT"):
        config = Path(fmt + ".config")
        subprocess.run([sys.executable, "ort/tools/python/create_reduced_build_config.py",
                        "-f", fmt, str(models), str(config)], check=True)
        if not any(";" in line for line in config.read_text().splitlines()):
            raise ValueError(f"No {fmt} operators found")
        configs.append(config.read_text())
    Path("operators.config").write_text("\n".join(configs))


if __name__ == "__main__":
    main()
