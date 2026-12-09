"""The phone app's GigaAM-v4 streaming pipeline in plain numpy and onnxruntime, used by export.py to check the
exported files. phone/.../speech/GigaAmSpeech.kt and LogMel.kt are the Kotlin port; keep the two in step.

Per 0.1 s packet: log-mel frames (periodic Hann window, |rfft|^2, HTK mel bank, natural log clamped to 1e-9) are
queued until a chunk of `chunk_mel_frames` is complete; a chunk goes through frontend.onnx and step.int8.onnx, which
carry their state (frontend_* and cache_* tensors, position, cache_valid) from chunk to chunk; the encoded frames are
then decoded greedily with the RNN-T decoder and joint (at most `max_symbols_per_step` tokens per frame). At the end
the remaining frames are padded up to a chunk and sent as the last one.
"""

import json
from pathlib import Path

import numpy as np
import onnxruntime as rt


class LogMel:
    def __init__(self, spec):
        self.n_fft, self.hop = spec["n_fft"], spec["hop_length"]
        assert spec["win_length"] == self.n_fft
        n = np.arange(self.n_fft)
        self.window = 0.5 - 0.5 * np.cos(2 * np.pi * n / self.n_fft)
        bins = self.n_fft // 2 + 1
        freqs = np.linspace(0, spec["sample_rate"] / 2, bins)
        mel = lambda f: 2595.0 * np.log10(1.0 + f / 700.0)
        hz = lambda m: 700.0 * (10 ** (m / 2595.0) - 1.0)
        edges = hz(np.linspace(mel(spec["f_min"]), mel(spec["f_max"]), spec["n_mels"] + 2))
        self.bank = np.zeros((bins, spec["n_mels"]))
        for i in range(spec["n_mels"]):
            lo, mid, hi = edges[i : i + 3]
            self.bank[:, i] = np.maximum(0, np.minimum((freqs - lo) / (mid - lo), (hi - freqs) / (hi - mid)))

    def __call__(self, wave):
        count = (len(wave) - self.n_fft) // self.hop + 1
        out = np.empty((self.bank.shape[1], max(count, 0)), np.float32)
        for t in range(count):
            power = np.abs(np.fft.rfft(wave[t * self.hop : t * self.hop + self.n_fft] * self.window)) ** 2
            out[:, t] = np.log(np.clip(power @ self.bank, 1e-9, 1e9))
        return out


class Stream:
    def __init__(self, directory: Path, threads: int = 4):
        d = Path(directory)
        self.spec = spec = json.loads((d / "gigaam-v4.json").read_text())
        options = rt.SessionOptions()
        options.intra_op_num_threads = threads
        load = lambda name: rt.InferenceSession(str(d / name), options)
        self.frontend, self.step = load("frontend.onnx"), load("step.int8.onnx")
        self.decoder, self.joint = load("decoder.onnx"), load("joint.onnx")
        self.pieces = (d / "tokens.txt").read_text(encoding="utf-8").split("\n")[: spec["blank"]]
        self.mel = LogMel(spec)
        self.size = spec["chunk_mel_frames"]
        self.front = [np.zeros(s, np.float32) for s in spec["frontend_states"]]
        self.caches = [np.zeros(s, np.float32) for s in spec["caches"]]
        self.position = self.valid = 0
        self.wave = np.zeros(0)
        self.pending = np.zeros((spec["n_mels"], 0), np.float32)
        shape = (spec["pred_rnn_layers"], 1, spec["pred_hidden"])
        self.h, self.c = np.zeros(shape, np.float32), np.zeros(shape, np.float32)
        self.last = spec["blank"]
        self.prediction = None
        self.tokens = []

    def text(self) -> str:
        return "".join(self.pieces[t] for t in self.tokens).replace("▁", " ").strip()

    def accept(self, samples, final=False):
        self.wave = np.concatenate([self.wave, samples.astype(np.float64)])
        frames = max(0, (len(self.wave) - self.mel.n_fft) // self.mel.hop + 1)
        if frames:
            used = (frames - 1) * self.mel.hop + self.mel.n_fft
            self.pending = np.concatenate([self.pending, self.mel(self.wave[:used])], 1)
            self.wave = self.wave[frames * self.mel.hop :]
        while self.pending.shape[1] >= self.size or (final and self.pending.shape[1]):
            count = min(self.size, self.pending.shape[1])
            chunk = np.zeros((1, self.pending.shape[0], self.size), np.float32)
            chunk[0, :, :count] = self.pending[:, :count]
            self.pending = self.pending[:, count:]
            self.encode(chunk, count)

    def encode(self, chunk, count):
        feeds = {"features": chunk, "feature_lengths": np.array([count], np.int64)}
        feeds.update({f"front_{i}": s for i, s in enumerate(self.front)})
        pre, valid, *self.front = self.frontend.run(None, feeds)
        feeds = {
            "features": pre,
            "feature_lengths": valid,
            "position": np.array([self.position], np.int64),
            "cache_valid": np.array([self.valid], np.int64),
        }
        feeds.update({f"cache_{i}": c for i, c in enumerate(self.caches)})
        encoded, length, position, valid, *self.caches = self.step.run(None, feeds)
        self.position, self.valid = int(position[0]), int(valid[0])
        self.decode(encoded[:, :, : int(length[0])])

    def decode(self, encoded):
        blank = self.spec["blank"]
        for t in range(encoded.shape[2]):
            frame = encoded[:, :, t : t + 1]
            for _ in range(self.spec["max_symbols_per_step"]):
                if self.prediction is None:
                    x = np.array([[self.last]], np.int64)
                    self.prediction = self.decoder.run(None, {"x": x, "hi": self.h, "ci": self.c})
                g, h, c = self.prediction
                token = int(np.argmax(self.joint.run(None, {"enc": frame, "dec": g.transpose(0, 2, 1)})[0][0, 0, 0]))
                if token == blank:
                    break
                self.tokens.append(token)
                self.last, self.h, self.c, self.prediction = token, h, c, None


def transcribe(directory, audio) -> str:
    s = Stream(directory)
    for i in range(0, len(audio), 1600):
        s.accept(audio[i : i + 1600])
    s.accept(np.zeros(0), final=True)
    return s.text()


if __name__ == "__main__":
    import sys

    import soundfile

    audio, rate = soundfile.read(sys.argv[2], dtype="float32")
    print(transcribe(sys.argv[1], audio))
