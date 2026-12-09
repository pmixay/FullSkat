#!/usr/bin/env python3
"""Converts the official GigaAM-v4 RNN-T checkpoint into the streaming ONNX files the phone app runs.

    pip install torch torchaudio --index-url https://download.pytorch.org/whl/cpu
    pip install "gigaam @ git+https://github.com/salute-developers/GigaAM@<gigaam_commit>"
    python3 tools/gigaam/export.py --out <dir>

Steps: download the checkpoint with the gigaam package (Sber's CDN) and check its SHA-256 against
model.properties; export the fixed-context streaming graphs with GigaAM's own exporter
(`GigaAMStreaming.to_onnx`); quantize the encoder step to int8 (dynamic, weights only); write the e2e head's
token pieces; then transcribe GigaAM's sample with the files exactly as the app does (reference.py, plain numpy and
onnxruntime) and fail unless it matches GigaAM's own PyTorch streaming result. The output directory gets the files
and gigaam-v4.json, the manifest the app reads first (shapes of the stream state, feature settings, and the size and
SHA-256 of every file).
"""

import argparse
import hashlib
import json
import os
import shutil
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))


def properties() -> dict:
    out = {}
    for line in (HERE / "model.properties").read_text().splitlines():
        line = line.strip()
        if line and not line.startswith("#"):
            key, value = line.split("=", 1)
            out[key.strip()] = value.strip()
    return out


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def words_differ(a: str, b: str) -> int:
    """Word-level edit distance, ignoring case and punctuation."""
    norm = lambda s: "".join(c.lower() if c.isalnum() or c.isspace() else " " for c in s).split()
    x, y = norm(a), norm(b)
    row = list(range(len(y) + 1))
    for i, wx in enumerate(x, 1):
        prev, row[0] = row[0], i
        for j, wy in enumerate(y, 1):
            prev, row[j] = row[j], min(row[j] + 1, row[j - 1] + 1, prev + (wx != wy))
    return row[-1]


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    props = properties()

    import gigaam
    import soundfile
    import torch
    from onnxruntime.quantization import QuantType, quantize_dynamic

    import reference

    ms = int(props["future_context_ms"])
    stream = gigaam.load_model(props["model"], streaming=True, future_context_ms=ms, fp16_encoder=False, device="cpu")
    checkpoint = Path(os.path.expanduser("~/.cache/gigaam")) / f"{props['model']}.ckpt"
    digest = sha256(checkpoint)
    if digest != props["checkpoint_sha256"]:
        sys.exit(f"{checkpoint}: SHA-256 {digest}, model.properties expects {props['checkpoint_sha256']}")

    out = args.out
    out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        prefix = stream.to_onnx(str(tmp), dynamic_context=False)
        manifest = json.loads((tmp / f"{prefix}.streaming.json").read_text())
        quantize_dynamic(
            model_input=str(tmp / manifest["step"]["file"]),
            model_output=str(out / "step.int8.onnx"),
            weight_type=QuantType.QUInt8,
        )
        shutil.copyfile(tmp / manifest["frontend"]["file"], out / "frontend.onnx")
        shutil.copyfile(tmp / f"{prefix}_e2e_decoder.onnx", out / "decoder.onnx")
        shutil.copyfile(tmp / f"{prefix}_e2e_joint.onnx", out / "joint.onnx")

    model = stream.model
    decoding = model.decodings["e2e"]
    pieces = decoding.tokenizer.model
    blank = decoding.blank_id
    assert blank == pieces.vocab_size(), (blank, pieces.vocab_size())
    with open(out / "tokens.txt", "w", encoding="utf-8") as f:
        for i in range(pieces.vocab_size()):
            f.write(pieces.id_to_piece(i) + "\n")

    cfg = model.cfg
    pre = cfg.preprocessor
    head = cfg.heads.e2e
    spec = {
        "format": 1,
        "name": "GigaAM-v4 RNN-T (e2e head: punctuation and capitals), streaming, int8 encoder",
        "source": "https://github.com/salute-developers/GigaAM",
        "license": "MIT",
        "gigaam_commit": props["gigaam_commit"],
        "checkpoint_sha256": props["checkpoint_sha256"],
        "sample_rate": int(pre.sample_rate),
        "n_fft": int(pre.n_fft),
        "win_length": int(pre.win_length),
        "hop_length": int(pre.hop_length),
        "n_mels": int(pre.features),
        "f_min": float(pre.get("lowfreq", 0)),
        "f_max": float(pre.get("highfreq") or pre.sample_rate / 2),
        "future_context_ms": ms,
        "chunk_mel_frames": manifest["subsampling_factor"] * int(ms / manifest["frame_shift_ms"]),
        "encoder_dim": manifest["encoder_dim"],
        "blank": blank,
        "pred_hidden": int(head.decoder.pred_hidden),
        "pred_rnn_layers": int(head.decoder.pred_rnn_layers),
        "max_symbols_per_step": int(cfg.decodings.e2e.max_symbols_per_step),
        "frontend_states": [s["shape"] for s in manifest["frontend"]["states"]],
        "caches": [s["shape"] for s in manifest["states"]],
    }
    assert all(s["dtype"] == "float32" for s in manifest["frontend"]["states"] + manifest["states"])
    names = ["frontend.onnx", "step.int8.onnx", "decoder.onnx", "joint.onnx", "tokens.txt"]
    spec["files"] = [{"name": n, "size": (out / n).stat().st_size, "sha256": sha256(out / n)} for n in names]
    (out / "gigaam-v4.json").write_text(json.dumps(spec, indent=1, ensure_ascii=False) + "\n")

    # The app's pipeline on the exported files must give GigaAM's own streaming transcript.
    sample = gigaam.utils.download_short_audio()
    audio, rate = soundfile.read(sample, dtype="float32")
    assert rate == spec["sample_rate"]
    expected = ""
    with torch.inference_mode():
        for i in range(0, len(audio), 1600):
            expected += stream.transcribe_partial(torch.from_numpy(audio[i : i + 1600]))["e2e"].text
        expected += stream.flush()["e2e"].text
    got = reference.transcribe(out, audio)
    errors = words_differ(expected, got)
    print(f"GigaAM (PyTorch): {expected}\nexported (numpy):  {got}\nword errors: {errors}")
    if errors > 1:
        sys.exit("the exported model does not transcribe like GigaAM")
    for f in spec["files"]:
        print(f"{f['name']}: {f['size']} bytes, sha256 {f['sha256']}")


if __name__ == "__main__":
    main()
