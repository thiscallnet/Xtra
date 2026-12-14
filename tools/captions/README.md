# Android caption runtime

The [v1 dependency](https://github.com/thiscallnet/Xtra/releases/tag/xtra-captions-v1)
comes from the [four-ABI caption build](https://github.com/thiscallnet/Xtra/actions/runs/49195230174).
It keeps Sherpa ONNX v1.13.6 and replaces only ONNX Runtime. The operator list
targets the current Moonshine and Silero models. Rebuild and test both models
before changing the model files or Sherpa version.

The Android release workflow verifies the download against the SHA-256 in
the workflow and compares the packaged JNI and runtime libraries with the
download for each ABI. Local builds and fork PRs use Maven by default.

To roll back, set the repository variable `XTRA_USE_STOCK_CAPTIONS` to
`true` and start a fresh Build. Delete the variable to restore the pin.
For an upgrade, publish a new dependency tag, update the tag and checksum
together, and verify speech recognition and player captions on the new build.
