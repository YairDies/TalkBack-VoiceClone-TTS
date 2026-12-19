#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Objective speaker similarity (WavLM-SV) for the voice-quality protocol.

Usage:
  python scripts/voice-quality/evaluate_similarity.py \
      --model /path/to/wavlm-base-plus-sv/onnx_model.onnx \
      --reference docs/voice-quality/materials/reference_mono.wav \
      --clips docs/voice-quality/materials \
      --out docs/voice-quality/similarity.json

The model is microsoft/wavlm-base-plus-sv converted to ONNX by Xenova
(https://huggingface.co/Xenova/wavlm-base-plus-sv, file onnx/model.onnx).
WavLM is MIT licensed. No audio leaves the machine: this script is local only.
"""
import argparse
import json
import math
import os
import wave

import numpy as np


def read_wav(path):
    with wave.open(path, "rb") as w:
        channels = w.getnchannels()
        width = w.getsampwidth()
        rate = w.getframerate()
        raw = w.readframes(w.getnframes())
    if width == 2:
        x = np.frombuffer(raw, dtype="<i2").astype(np.float32) / 32768.0
    elif width == 3:
        b = np.frombuffer(raw, dtype=np.uint8).reshape(-1, 3)
        x = (b[:, 0].astype(np.int32) | (b[:, 1].astype(np.int32) << 8) | (b[:, 2].astype(np.int8).astype(np.int32) << 16)) / 8388608.0
    elif width == 4:
        x = np.frombuffer(raw, dtype="<i4").astype(np.float32) / 2147483648.0
    elif width == 1:
        x = (np.frombuffer(raw, dtype=np.uint8).astype(np.float32) - 128.0) / 128.0
    else:
        raise ValueError("unsupported sample width: %d" % width)
    if channels > 1:
        x = x.reshape(-1, channels).mean(axis=1)
    return x.astype(np.float32), rate


def resample(x, sr_in, sr_out, taps=16):
    if sr_in == sr_out:
        return x.astype(np.float32)
    ratio = sr_out / sr_in
    out_len = max(1, int(round(len(x) * ratio)))
    # Windowed-sinc interpolation: adequate anti-aliasing for speaker embeddings.
    cutoff = min(1.0, sr_out / sr_in)
    pos = np.arange(out_len, dtype=np.float64) * (sr_in / sr_out)
    i0 = np.floor(pos).astype(np.int64)
    frac = pos - i0
    acc = np.zeros(out_len, dtype=np.float64)
    weight_sum = np.zeros(out_len, dtype=np.float64)
    for k in range(-taps, taps + 1):
        idx = np.clip(i0 + k, 0, len(x) - 1)
        d = k - frac
        w = np.sinc(d * cutoff) * cutoff
        # Hann window around the tap
        w = w * (0.5 + 0.5 * np.cos(np.pi * d / (taps + 1)))
        w = w * (np.abs(d) <= taps)
        acc += x[idx] * w
        weight_sum += w
    weight_sum[weight_sum == 0] = 1.0
    return (acc / weight_sum).astype(np.float32)


def embed(session, x, sr):
    x16 = resample(x, sr, 16000)
    if len(x16) < 1600:
        raise ValueError("clip is too short for WavLM-SV")
    out = session.run(["embeddings"], {"input_values": x16[None, :].astype(np.float32)})[0][0]
    norm = np.linalg.norm(out)
    return out / norm if norm > 0 else out


def cosine(a, b):
    return float(np.dot(a, b))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", required=True)
    ap.add_argument("--reference", required=True)
    ap.add_argument("--clips", required=True)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    import onnxruntime as ort

    opts = ort.SessionOptions()
    opts.intra_op_num_threads = min(8, os.cpu_count() or 4)
    session = ort.InferenceSession(args.model, sess_options=opts, providers=["CPUExecutionProvider"])

    ref, ref_rate = read_wav(args.reference)
    ref_duration = len(ref) / ref_rate
    ref_emb = embed(session, ref, ref_rate)

    # Same-speaker ceiling: two halves of the reference against each other.
    half = len(ref) // 2
    h1 = embed(session, ref[:half], ref_rate)
    h2 = embed(session, ref[half:], ref_rate)

    result = {
        "model": "microsoft/wavlm-base-plus-sv / Xenova/wavlm-base-plus-sv onnx/model.onnx",
        "metric": "cosine similarity of L2-normalized WavLM-SV embeddings (whole clip)",
        "reference": {
            "file": os.path.basename(args.reference),
            "duration_s": round(ref_duration, 3),
            "sample_rate": ref_rate,
            "half_to_half_cosine": round(cosine(h1, h2), 4),
        },
        "clips": [],
    }

    names = sorted(f for f in os.listdir(args.clips) if f.lower().endswith(".wav") and f != os.path.basename(args.reference))
    cloned = []
    base = []
    for name in names:
        if not (name.startswith("cloned_") or name.startswith("base_") or name.startswith("dur")):
            continue
        x, sr = read_wav(os.path.join(args.clips, name))
        emb = embed(session, x, sr)
        sim = cosine(emb, ref_emb)
        row = {
            "file": name,
            "duration_s": round(len(x) / sr, 3),
            "sample_rate": sr,
            "cosine_to_reference": round(sim, 4),
        }
        result["clips"].append(row)
        if name.startswith("cloned_"):
            cloned.append(sim)
        elif name.startswith("base_"):
            base.append(sim)

    def mean(xs):
        return round(float(sum(xs) / len(xs)), 4) if xs else None

    by_duration = {}
    for row in result["clips"]:
        if row["file"].startswith("dur"):
            key = row["file"].split("_")[0]
            by_duration.setdefault(key, []).append(row["cosine_to_reference"])
    result["summary"] = {
        "cloned_mean_cosine": mean(cloned),
        "base_mean_cosine": mean(base),
        "cloned_min_cosine": round(min(cloned), 4) if cloned else None,
        "cloned_count": len(cloned),
        "base_count": len(base),
        "duration_means": {k: mean(v) for k, v in sorted(by_duration.items())},
    }
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(result, f, indent=2, ensure_ascii=False)
    print(json.dumps(result, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
