# GigaAM-v4 for the phone

The phone app recognises speech with [GigaAM-v4](https://github.com/salute-developers/GigaAM) (Sber, MIT), streaming
with 320 ms chunks: Russian and English, with punctuation and capitals (the model's `e2e` head). The official
release has PyTorch weights only, so CI converts them once with GigaAM's own streaming ONNX exporter and publishes the
result as the assets of a GitHub release (job `gigaam-model` in `.github/workflows/build-apk.yml`); the app downloads
them from Settings → Speech recognition. Nothing of it is in git or in the APK.

* `model.properties`: the release tag, the GigaAM commit and the checkpoint's SHA-256. Change them together with a
  new tag; a published release is never rebuilt.
* `export.py`: checkpoint → `frontend.onnx`, `step.int8.onnx` (the encoder step, int8 weights), `decoder.onnx`,
  `joint.onnx`, `tokens.txt` and the manifest `gigaam-v4.json` (state shapes, feature settings, size and SHA-256 of
  every file). It fails unless the exported files transcribe GigaAM's sample like GigaAM itself.
* `reference.py`: the app's pipeline in numpy and onnxruntime (log-mel, chunked encoder with state, greedy RNN-T).
  `phone/src/main/java/com/fullskat/phone/speech/` is the Kotlin port.

Local run (about a minute after the 464 MB checkpoint download):

```sh
python3 -m venv venv && . venv/bin/activate
pip install torch torchaudio --index-url https://download.pytorch.org/whl/cpu
pip install "gigaam @ git+https://github.com/salute-developers/GigaAM@$(grep ^gigaam_commit= tools/gigaam/model.properties | cut -d= -f2)"
python3 tools/gigaam/export.py --out /tmp/gigaam
cp ~/.cache/gigaam/example.wav /tmp/gigaam/ 2>/dev/null || curl -sSLo /tmp/gigaam/example.wav https://cdn.chatwm.opensmodel.sberdevices.ru/GigaAM/example.wav
./gradlew :phone:testDebugUnitTest -Pgigaam=/tmp/gigaam --tests '*GigaAmStreamTest*'
```
