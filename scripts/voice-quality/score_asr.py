#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Word error rate for the voice-quality ASR proxy.

Usage:
  python scripts/voice-quality/score_asr.py \
      --asr docs/voice-quality/asr.json \
      --targets scripts/voice-quality/targets.json \
      --out docs/voice-quality/wer.json

asr.json: {"cloned_1.wav": "transcription ...", ...}
targets.json: {"s1": "Hola, soy Aldo.", ...}

Filenames are matched to target keys by the trailing sentence number
(cloned_1.wav -> s1, dur26_s3.wav -> s3). Normalization lowercases, strips accents and
punctuation, and collapses whitespace. This is a proxy metric, not a subjective score.
"""
import argparse
import json
import re
import unicodedata


def normalize(text):
    text = unicodedata.normalize("NFD", text.lower())
    text = "".join(ch for ch in text if unicodedata.category(ch) != "Mn")
    text = re.sub(r"[^a-z0-9ñü ]+", " ", text)
    return " ".join(text.split())


def word_error_rate(reference, hypothesis):
    ref = normalize(reference).split()
    hyp = normalize(hypothesis).split()
    if not ref:
        return 0.0 if not hyp else 1.0
    d = [[0] * (len(hyp) + 1) for _ in range(len(ref) + 1)]
    for i in range(len(ref) + 1):
        d[i][0] = i
    for j in range(len(hyp) + 1):
        d[0][j] = j
    for i in range(1, len(ref) + 1):
        for j in range(1, len(hyp) + 1):
            cost = 0 if ref[i - 1] == hyp[j - 1] else 1
            d[i][j] = min(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
    return d[len(ref)][len(hyp)] / len(ref)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--asr", required=True)
    parser.add_argument("--targets", required=True)
    parser.add_argument("--out", required=True)
    args = parser.parse_args()

    with open(args.asr, encoding="utf-8") as handle:
        asr = json.load(handle)
    with open(args.targets, encoding="utf-8") as handle:
        targets = json.load(handle)

    rows = {}
    for filename, hypothesis in sorted(asr.items()):
        match = re.search(r"_s?([0-9]+)\.wav$", filename)
        if not match:
            continue
        key = "s" + match.group(1)
        if key not in targets:
            continue
        rows[filename] = {
            "wer": round(word_error_rate(targets[key], hypothesis), 4),
            "reference": targets[key],
            "hypothesis": hypothesis,
        }

    grouped = {}
    for filename, row in rows.items():
        prefix = re.match(r"([a-z]+[0-9]*)", filename)
        group = prefix.group(1) if prefix else "other"
        grouped.setdefault(group, []).append(row["wer"])

    result = {
        "metric": "word error rate after lowercasing, accent stripping and punctuation removal",
        "clips": rows,
        "means": {k: round(sum(v) / len(v), 4) for k, v in sorted(grouped.items())},
    }
    with open(args.out, "w", encoding="utf-8") as handle:
        json.dump(result, handle, indent=2, ensure_ascii=False)
    print(json.dumps(result, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
