# TalkBack VoiceClone TTS

An offline, open-source Android text-to-speech engine that gives TalkBack and other
screen readers a zero-shot cloned voice. It runs **MOSS-TTS-Nano 100M INT8** on-device
with ONNX Runtime Mobile by default, and can optionally use **Audio8-TTS-Realistic** on
newer flagship phones.

The engine implements Android's `TextToSpeechService` contract, streams PCM frame by
frame while generating, and keeps the user's reference recording in app-private storage.
No model weights are shipped in the APK: models are downloaded on demand from Hugging
Face, resumed with HTTP Range and verified with SHA-256.

> **Status: functional on real hardware, with measured strengths and limits.** Tested on a
> Snapdragon 870 (POCO F3, 2021). Warm TTFA is 0.24–0.43 s with a short reference and
> 0.67–1.01 s with a 26 s reference; PSS stays at 449–558 MB in the default low-memory
> mode. RTF there is 1.2–1.7 (slower than real time); Performance mode reaches RTF ~0.9
> at 847–940 MB PSS. The objective speaker similarity of the cloned voice is **0.938**
> (WavLM-SV cosine, base MOSS voice 0.857). The **human subjective panel has not been
> run yet**; the protocol and score sheet are ready and the ASR intelligibility proxy is
> reported below. See [Voice quality](#voice-quality).

## What works

- **Reference audio of 10–30 s**, recorded with the microphone or **uploaded** as
  WAV/MP3/OGG. Duration is validated on device; shorter or longer clips are rejected
  with a clear message.
- **Exact transcript (`ref_text`) is mandatory.** The app asks "¿Qué dice tu audio de
  referencia?", requires a confirmation checkbox, stores the text next to the WAV, and
  the MOSS engine refuses to clone with a blank transcript
  (`MissingReferenceTextException` → `ERROR_INVALID_REQUEST`).
- **Voice style (prosody) controls**: emotion label (Neutral/Warm/Lively/Serious/Soft)
  mapped to `emotion` + `emotion_detail` (valence/arousal/intensity), plus rate and
  pitch sliders mapped to `prosody_hint`. Applied acoustically after the codec, because
  the exported ONNX graphs have no prosody inputs. This is **prosodic control, not acted
  emotion** (see [Voice style](#voice-style)).
- **Dynamic model downloads** from Hugging Face in `ModelManagerActivity`:
  MOSS-TTS-Nano INT8 (13 files, ~275 MB with the codec) and Audio8-TTS (6 files,
  ~1.51 GB). WorkManager long-running foreground worker, resumable HTTP Range,
  SHA-256 verification, progress UI, cancel/retry/delete.
- **MOSS-TTS-Nano INT8** in `tts-engine` with ONNX Runtime Mobile:
  `moss_tts_prefill.onnx` → per-frame `moss_tts_decode_step.onnx` (24 KV state
  tensors) + `moss_tts_local_fixed_sampled_frame.onnx` → frame-by-frame
  `moss_audio_tokenizer_decode_step.onnx` with its cached attention state.
- **On-device SentencePiece BPE tokenizer** written in Kotlin (no JNI): parses
  `tokenizer.model` directly and reproduces the reference token IDs.
- **Zero-shot voice cloning**: the reference WAV is resampled to 48 kHz, encoded by the
  MOSS codec encoder, and cached as `moss_codes.json`. Longer references are encoded in
  10 s windows with 2 s overlap to keep peak memory safe on a 6 GB phone. A built-in
  voice is used before the user records one.
- **Backend selection** by SoC: Snapdragon 870-class devices default to MOSS; Snapdragon
  8 Gen 3/4/5 devices prefer Audio8 when downloaded, otherwise fall back to MOSS.
- **Streaming TTS service** with immediate `callback.start()`, chunks clamped to
  `SynthesisCallback.getMaxBufferSize()`, cancellation via `onStop()`, and `TTFA` /
  `RTF` / `MEM` logcat metrics.
- **Optional Audio8-TTS backend** (LiteRT) remains available for high-end hardware.
- **APK with no weights**: ~16 MB; only small support assets remain.

## Why MOSS-TTS-Nano is the default

| | MOSS-TTS-Nano INT8 (ONNX) | Audio8-TTS-Realistic (LiteRT) |
| --- | --- | --- |
| Download | ~275 MB including codec | ~1.51 GB |
| Runtime | ONNX Runtime Mobile, CPU | LiteRT, CPU AR + GPU/CPU codec |
| On Snapdragon 870 | RTF 1.2–1.7 (low RAM) / ~0.9 (performance) | RTF 6.5–9.7 (measured previously) |
| PSS on Snapdragon 870 | 449–558 MB (low RAM) / 847–940 MB (performance) | ~1.1 GB |
| Languages | 20, including Spanish, English, Chinese | 23 languages |
| Reference audio | 10–30 s + exact `ref_text` | 10 s window |
| Best for | CPU-class devices, older Snapdragon | Snapdragon 8 Gen 3/4/5 class |

ZONOS3-Mini is still not integrated: its LiteRT Android runner speaks only prepared
sentences and has no on-device text front end. The backend boundary
(`VoiceCloneEngine` / `MossTtsEngine`) leaves room for it later.

## Repository layout

```text
TalkBack-VoiceClone-TTS/
├── app/
│   ├── MainActivity.kt                  # welcome, backend/voice status, TTS probe
│   ├── ModelManagerActivity.kt          # download/delete models, performance switch
│   ├── VoiceRecordingActivity.kt        # 10–30 s recording/upload + transcript
│   ├── VoiceStyleActivity.kt            # emotion + rate/pitch sliders
│   └── download/ModelDownloadWorker.kt  # WorkManager foreground download
├── tts-engine/src/main/java/com/talkbackvoiceclone/tts/
│   ├── VoiceCloneTtsService.kt          # TextToSpeechService, backend selection, metrics
│   ├── BackendPolicy.kt                 # SoC + model availability decision
│   ├── PerformanceMode.kt               # low-memory vs optimized ONNX graphs
│   ├── ReferenceRules.kt                # 10–30 s validation shared by UI/engine
│   ├── ProsodySettings.kt               # emotion presets + post-codec processor
│   ├── VoiceProfile*.kt                 # reference WAV, ref_text, MOSS cache, Audio8 codes
│   ├── ModelStore.kt                    # Audio8 model access (downloaded files)
│   ├── model/ModelCatalog.kt            # file URLs, sizes, SHA-256 values
│   ├── model/ModelDownloader.kt         # resumable download + verification
│   ├── audio/AudioFileDecoder.kt        # WAV/MP3/OGG import decoder
│   ├── moss/MossTtsEngine.kt            # MOSS streaming engine (chunked codec encode)
│   ├── moss/SentencePieceTokenizer.kt   # on-device BPE tokenizer
│   ├── VoiceCloneEngine.kt              # Audio8 facade
│   └── audio8/                          # LiteRT port (MIT, adapted from official sample)
├── tts-engine/src/main/assets/audio8/   # only small support assets (1 MB reference check)
├── docs/voice-quality-protocol.md       # subjective protocol + score sheet
├── scripts/voice-quality/               # WavLM-SV similarity + ASR WER tools
├── scripts/fetch-audio8-assets.{ps1,sh} # optional developer prefetch helper
├── third_party/Audio8-TTS-Android-MIT.txt
├── THIRD_PARTY_NOTICES.md
└── LICENSE
```

## Requirements

- Android 8.0 (API 26) or newer, **arm64-v8a**
- About 600 MB free for MOSS (plus ~1.51 GB if Audio8 is also downloaded)
- About 2 GB of free RAM; a 6 GB phone is comfortable in low-memory mode
- Network access **only for the initial model download**; synthesis is offline
- JDK 17+ and Android SDK Platform 36 / Build Tools 36.0.0 to build
- Android Gradle Plugin 9.5.3 (built-in Kotlin)

## Model downloads

No model weights are committed or packaged. Open **Manage models** in the app and
download:

| Model | Files | Size | SHA-256 |
| --- | ---: | ---: | --- |
| MOSS-TTS-Nano INT8 | 13 | 288,067,050 B (~274.7 MiB) | verified per file |
| Audio8-TTS-Realistic | 6 | 1,581,034,080 B (~1.51 GiB) | verified per file |

MOSS files come from
`REALBITS/MOSS-TTS-Nano-100M-ONNX-int8` and
`OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano-ONNX`; Audio8 files come from
`litert-community/Audio8-TTS-Realistic-0.6b`. Every URL, byte size and SHA-256 is in
[`ModelCatalog.kt`](tts-engine/src/main/java/com/talkbackvoiceclone/tts/model/ModelCatalog.kt).

Downloads are stored in `filesDir/models/<model-id>/`:

- `ModelDownloadWorker` is a WorkManager `CoroutineWorker` that calls
  `setForeground()` with a `dataSync` notification while downloading.
- `ModelDownloader` writes `<file>.part`, resumes with `Range: bytes=N-` when the
  server supports it, restarts if the server ignores Range, and moves each file into
  place only after its size and SHA-256 match.
- The UI polls WorkManager, shows progress, and offers Cancel / Retry / Delete.
- `POST_NOTIFICATIONS` is requested for the foreground notification (Android 13+).
- Android 14+ User-Initiated Data Transfer (UIDT) jobs were considered: UIDT has no
  foreground-service time limit, while a dataSync foreground service is capped at six
  hours on Android 15. These downloads finish in about a minute on a normal connection,
  so the simpler WorkManager path is used.

`scripts/fetch-audio8-assets.*` remains as an optional developer prefetch helper for
`models/audio8-tts/`; it is not required to build or use the app.

## Use it

1. Install the APK (`adb install -r app/build/outputs/apk/debug/app-debug.apk`).
2. Open **TalkBack VoiceClone TTS** → **Manage models** → download **MOSS-TTS-Nano INT8**.
3. Record or upload your voice:
   - **Record my voice (10–30 s)**: read the guide text exactly; the timer stops at 30 s.
   - **Upload audio**: choose a WAV/MP3/OGG file of 10–30 s.
   - Review the transcript, fix it until it matches the audio word for word, and tick
     **"I confirm that this transcription is exact"**. Save. The WAV and `ref_text`
     are stored privately.
4. Open **Voice style** to choose an emotion and rate/pitch (optional; neutral works).
5. Open **Android text-to-speech settings** and choose **TalkBack VoiceClone TTS** as the
   preferred engine; select **Mi Voz Clonada (MOSS)** (preferred automatically once it
   exists) or **MOSS (built-in)**.
6. Enable TalkBack and use it normally. The first synthesis after boot loads the model
   (2.9–3.4 s). If the reference was never encoded, the first utterance also pays a
   one-time codec encode (7–9 s for a 26 s reference); after that the cached codes make
   warm announcements start in ~0.4–1.0 s depending on prompt length.

**Performance mode** is a switch in Manage models. It trades RAM for speed:

- **Off (default):** all MOSS graphs run with ONNX Runtime `NO_OPT`; PSS stays under
  ~560 MB with a 26 s reference, RTF 1.2–1.7 on the POCO F3.
- **On:** decode and local sampler graphs are optimized by ONNX Runtime; RTF ~0.9,
  PSS 847–940 MB.

The TTS service reads the switch when it loads the model. Restart the TTS engine (or
reboot) after changing it.

## Reference audio and `ref_text`

The app enforces the reference contract on device:

| Rule | Behavior |
| --- | --- |
| Duration | 10.0–30.0 s accepted; < 10 s or > 30 s rejected with a message |
| Format | WAV (PCM 8/16/24/32-bit or float), MP3, OGG/Opus |
| Transcript | Required; blank `ref_text` rejects cloning |
| Storage | `filesDir/audio8/voices/my_voice/{reference.wav,meta.json,moss_codes.json}` |
| Privacy | Stays in app-private storage; no upload |

**How long should the reference be?** We measured 10/15/20/26 s slices of the same
26.013 s Spanish recording on the POCO F3 (single deterministic sample per cell, so
one-word differences are within model variance):

| Reference | MOSS prompt frames | Encode time | Warm TTFA | WavLM-SV cosine | ASR word errors |
| ---: | ---: | ---: | ---: | ---: | --- |
| 10 s | 125 | 3.2 s | 0.40–0.72 s | 0.962 | 0.067 WER |
| 15 s | 187 | 4.0–5.5 s | 0.50–0.56 s | 0.951 | 0.404 WER (one short-sentence failure) |
| 20 s | 250 | 6.3–6.6 s | 0.61–0.67 s | 0.930 | 0.000 WER |
| 26 s | 325 | 6.7–8.6 s | 0.67–0.84 s | 0.936 | 0.033 WER |

**Recommendation: 15–20 s.** It keeps TTFA below 1 s (engine warm), gives the best ASR
result in our run (20 s had zero WER; 15 s had one short-sentence failure), and
similarity around 0.93–0.95. 26–30 s is fully supported and is what the test file used;
it costs about 20% more compute per frame and did not improve similarity over 10 s in
our measurements. References above 20 s occasionally drop a
function word in our samples; that is a model limitation, not a validation problem.

**Important honesty about `ref_text`:** the MOSS-TTS-Nano ONNX prefill format consumes
the reference **audio codes** and the target text tokens. The exported graph has **no
reference-text input**, so `ref_text` is validated, stored, logged and passed through the
engine API, but it is not tokenized into the ONNX prompt. This matches the official ONNX
voice-clone path, which takes prompt audio + target text. We enforce `ref_text` as a
project requirement, use it for the UI contract and future backends, and fail loudly
when it is missing; we do not claim it changes the ONNX conditioning.

### Codec memory finding

A single codec-encode pass over a 26 s reference asked the kernel for ~2.3 GB of
additional RSS and the POCO F3's low-memory killer terminated the process. Encoding the
same reference as 10 s windows stayed at ~490 MB PSS. The engine therefore encodes long
references in **10 s windows with 2 s overlap** and drops the repeated frames, keeping
the prompt continuous without the memory spike. Encode time is ~7–9 s for 26 s; the
result is cached in `moss_codes.json` keyed by the reference SHA-256.

## Voice style

**MOSS-TTS-Nano ONNX controls prosody, not acted emotion.** The graph has no emotion or
prosody inputs, so the app applies pitch/rate/volume acoustically after the codec and
logs the requested values. Do not expect an "angry voice"; expect a slower, lower or
brighter delivery.

| Emotion | `emotion` | `emotion_detail` (valence, arousal, intensity) | Base rate | Base pitch | Volume |
| --- | --- | --- | ---: | ---: | ---: |
| Neutral | `neutral` | 0.00, 0.00, 0.00 | 1.00 | 1.00 | 1.00 |
| Warm | `warm` | 0.60, 0.25, 0.40 | 0.96 | 0.98 | 1.00 |
| Lively | `lively` | 0.50, 0.75, 0.70 | 1.08 | 1.04 | 1.05 |
| Serious | `serious` | -0.20, 0.20, 0.50 | 0.94 | 0.96 | 1.00 |
| Soft | `soft` | 0.30, -0.20, 0.30 | 0.90 | 1.00 | 0.90 |

Rate and pitch sliders override the preset within 0.80–1.20. For TalkBack, our ASR
comparison found **no intelligibility benefit from slowing to 0.90–0.95**; all rate
variants transcribed identically, so use the neutral rate unless a human listener
prefers slower. A stable pitch (1.00) avoids the chipmunk/robotic artifacts that large
pitch shifts can add.

Processing is per streaming chunk (WSOLA time scaling + linear pitch resample), so the
streaming latency does not change. Very small chunks can have a slight seam; this is
documented rather than hidden.

## Logcat

```bash
adb logcat -s TTFA RTF VoiceCloneTts MossTtsEngine BackendPolicy ModelDownloader
```

- `TTFA`: `backend=`, `first_audio_ms` from `callback.start()` to the first PCM
  chunk, `load_ms`, `voice=`.
- `RTF`: `rtf` (wall time including callback blocking), `rtf_compute` (engine compute
  excluding callback time), `compute_ms`, `audio_s`, `sample_rate`.
- `MossTtsEngine`: `ENCODE chunk=...`, `ENCODE reference ... chunks=`,
  `CHUNK prompt_len= text_tokens= frames= prefill_ms= loop_ms= codec_ms=`, and
  `SYNTH ... cloning= ref_text_chars= emotion= prosody_rate= emotion_detail=`.
- `MEM`: `pss_mb` and `private_dirty_mb` after model load and after synthesis.
- `BackendPolicy`: `selected <backend> for <SoC> reason=... moss_ready=... audio8_ready=...`.
- `ModelDownloader`: per-file start/done, byte count and SHA-256.

## Backend selection

`BackendPolicy.resolve()` combines the SoC with the models currently on disk:

- Snapdragon 870 (SM8250), SM8350, and other CPU-class SoCs → **MOSS-TTS-Nano**.
- Snapdragon 8 Gen 3/4/5 (SM8650/SM8750/SM8850) → **Audio8** if downloaded, else MOSS.
- If the preferred model is missing but the other is downloaded, the downloaded backend
  is used; if neither is downloaded, the preferred backend is reported and the model
  manager is the next step.
- Decision is logged by `BackendPolicy`. NPU capability is detected and logged, but no
  AOT-compiled NPU graphs are shipped; execution stays on CPU (ONNX Runtime) or
  CPU/GPU (Audio8 LiteRT codec after its output check).

## Measured performance

Device: **Xiaomi M2012K11AG (POCO F3 / Redmi K40, alioth)**, Snapdragon 870 (SM8250),
Adreno 650, Android 13 (API 33), 6 GB RAM, arm64-v8a. MOSS-TTS-Nano INT8, ONNX Runtime
Mobile 1.20.0, 4 CPU threads, 48 kHz mono output. Values from logcat on 2026-12-19; the
device was not thermally controlled, so ranges reflect run-to-run variation.

### With the 4.1 s English reference (previous phase)

| Measurement | Result |
| --- | --- |
| Engine load (warm cache) | 2.9–3.9 s |
| TTFA, service loaded | 0.24–0.43 s |
| RTF, low-memory mode | 1.1–1.6 |
| PSS | 453–524 MB |

### With the 26.013 s Spanish reference (this phase)

| Measurement | Result |
| --- | --- |
| APK size | **16.1 MB**, no `.onnx`/`.tflite`/`.data`/tokenizer entries |
| Reference | 26.013 s, 48 kHz stereo source, exact `ref_text` (469 chars) |
| Codec encode (cached once) | 7–9 s, 325 frames, 3 windows with 2 s overlap |
| Engine load | 2.9–3.4 s |
| Warm TTFA (cached codes) | **0.67–1.01 s** (target < 1.5 s met) |
| Cold first utterance (no cache) | 11.3–12.4 s (load 2.9 s + encode 7.7–8.1 s + synthesis) |
| RTF | **1.3–1.7** cloned, 1.2–1.3 base |
| PSS after load / synthesis | 449–458 MB / **543–558 MB** (target < 600 MB met) |
| TalkBack announcements | same path, `voice=my_voice`, 48 kHz accessibility stream |
| Prompt length | 411–446 rows for 26 s vs 184–219 for the built-in voice |

### Targets vs measured

| Target | Result |
| --- | --- |
| Reference 10–30 s with exact transcript | **Met**; UI + engine reject short/long/blank |
| TTFA < 1.5 s warm, 20 s reference | **Met**: 0.61–0.67 s |
| TTFA < 1.5 s warm, 26 s reference | **Met**: 0.67–1.01 s |
| RTF < 1 on POCO F3 | **Only in Performance mode** (~0.9); default is 1.2–1.7 |
| PSS < 600 MB | **Met** in default mode (543–558 MB); Performance mode is 847–940 MB |
| Objective similarity > 0.8 | **Met**: 0.938 (base 0.857, same-speaker half-to-half 0.992) |
| No models in APK | **Met**: 16.1 MB APK, zero model-like entries |

Both RTF < 1 and PSS < 600 MB cannot currently be met at the same time on this phone
with ONNX Runtime 1.20.0. The default favours memory; Performance mode favours real-time
playback.

## Voice quality

**Protocol:** [`docs/voice-quality-protocol.md`](docs/voice-quality-protocol.md).
Materials are regenerated locally and **not committed** because they contain the
speaker's voice.

### Objective speaker similarity (WavLM-SV)

Model: `microsoft/wavlm-base-plus-sv` converted to ONNX by Xenova; cosine of
L2-normalized embeddings, computed locally with
[`scripts/voice-quality/evaluate_similarity.py`](scripts/voice-quality/evaluate_similarity.py).
Reference: the 26.013 s Spanish clip. Same-speaker ceiling (two halves of the reference
compared to each other): **0.992**.

| Clip | Duration | Cosine to reference |
| --- | ---: | ---: |
| Cloned, sentence 1 | 1.8 s | 0.856 |
| Cloned, sentence 2 | 6.2 s | **0.971** |
| Cloned, sentence 3 | 7.0 s | **0.981** |
| Cloned, sentence 2 (Warm) | 6.5 s | 0.944 |
| **Cloned mean (4 clips)** | — | **0.938** |
| **Cloned mean (neutral 3)** | — | **0.936** |
| Base MOSS voice, 3 clips | 2.6–12.8 s | **0.857** |

The short 1.8 s clip scores lower (0.856) partly because the embedding is noisier for
short audio; the two longer clips are 0.97–0.98. The cloned voice is clearly closer to
the reference than the base voice (Δ ≈ 0.08), and above the 0.8 threshold. The
0.8 threshold is a project heuristic, not a calibrated decision boundary.

### Intelligibility proxy (ASR, not subjective)

Whisper `large-v3-turbo` (Spanish) transcribed each clip; WER was computed after
lower-casing, accent stripping and punctuation removal. This is an **objective proxy**,
not a human listening test.

| Clip | Target words | WER | Transcription issue |
| --- | ---: | ---: | --- |
| Cloned 1 | 3 | 0.000 | — |
| Cloned 2 | 10 | 0.100 | omitted "artificial" |
| Cloned 3 | 18 | 0.000 | — |
| Cloned 2 Warm | 10 | 0.100 | omitted "artificial" |
| Base 1 | 3 | 0.000 | — |
| Base 2 | 10 | 0.100 | inserted "la" |
| Base 3 | 18 | 0.056 | inserted "la" |
| **Cloned mean (neutral 3)** | — | **0.033** | |
| **Base mean** | — | **0.052** | |

The earlier, non-overlapping 26 s encode produced "Онасо и паудо" for sentence 1 and
"decisión" for "precisión"; the 2 s overlap fix removed both errors. The remaining
"artificial" omission in sentence 2 is a genuine model limitation, not a decode bug.

### Subjective panel: pending

The protocol requires **at least 3 human judges**. No human panel was available in this
environment, so **no subjective score is claimed**. The score sheet
([`docs/voice-quality/score-sheet.csv`](docs/voice-quality/score-sheet.csv)) and the
protocol are ready; run them with 3 people before claiming that the voice "is
understood" subjectively. If the mean intelligibility score is below 3/5 or the
objective similarity falls below 0.8, document the quality as hardware/model limited and
recommend longer references or a device with an NPU.

## Verification status

- [x] APK builds without model weights; only small support assets remain.
- [x] Model Manager downloads MOSS from Hugging Face with foreground notification and
      SHA-256 verification.
- [x] 10–30 s reference recording, 30 s auto-stop, and short/long rejection messages.
- [x] WAV upload through the system file picker; 26 s WAV loads as 26.0 s.
- [ ] MP3/OGG decoding is implemented with MediaExtractor/MediaCodec but was not
      device-tested in this run (only WAV).
- [x] Exact transcript field + confirmation checkbox; blank `ref_text` rejected by UI
      and engine.
- [x] MOSS engine encodes a 26 s reference in memory-safe windows and streams PCM.
- [x] Cloned-voice synthesis through `TextToSpeechService` (`voice=my_voice`).
- [x] TalkBack drives the MOSS engine and audio is routed as accessibility playback.
- [x] Warm TTFA < 1.5 s and low-memory PSS < 600 MB with a 26 s reference.
- [x] WavLM-SV similarity 0.938; ASR WER 0.033 cloned vs 0.052 base.
- [ ] Human subjective panel (3 judges) — protocol ready, not executed here.
- [ ] Default low-memory RTF is not below 1; Performance mode reaches ~0.9.
- [ ] Deliberate network-interruption test for resumable Range download.
- [ ] Audio8 download/synthesis re-measured after runtime downloads.
- [ ] Flagship (8 Gen 3/4) tests and subjective naturalness evaluation.

## Tests

```bash
./gradlew :tts-engine:testDebugUnitTest   # 37 JVM tests
./gradlew :app:lintDebug                 # 0 errors
```

The JVM suite covers duration validation, mandatory `ref_text`, emotion→prosody
mapping, the WSOLA/prosody processor, text chunking, the model catalog and the Audio8
helpers.

Device tests (MOSS downloaded, `ref26.wav` pushed):

```bash
adb push "audio_clonacion_stereo duplicado.wav" \
  /sdcard/Android/data/com.talkbackvoiceclone.app/files/ref26.wav
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r -e class com.talkbackvoiceclone.app.VoiceQualityInstrumentedTest \
  com.talkbackvoiceclone.app.test/androidx.test.runner.AndroidJUnitRunner
```

- `VoiceQualityInstrumentedTest`: registers the 26 s reference, encodes it, writes the
  three cloned clips, three base clips and one Warm clip to
  `files/voice-quality/` on external app storage.
- `PromptDurationInstrumentedTest`: generates the 10/15/20/26 s comparison clips.
- `ProsodyIntelligibilityInstrumentedTest`: generates rate variants for ASR.
- `VoiceRegistrationInstrumentedTest`: long reference accepted, 5 s and blank text
  rejected.
- `MossTtsInstrumentedTest`: end-to-end `TextToSpeech` synthesis.

Pull the clips and run the objective tools:

```bash
adb pull /sdcard/Android/data/com.talkbackvoiceclone.app/files/voice-quality ./voice-quality
python scripts/voice-quality/evaluate_similarity.py \
  --model /path/to/wavlm-base-plus-sv/onnx_model.onnx \
  --reference voice-quality/reference_mono.wav \
  --clips voice-quality --out voice-quality/similarity.json
```

## Limitations and roadmap

- MOSS-TTS-Nano supports 20 languages, including Spanish and English. Audio8 adds more
  languages on high-end hardware.
- No acted emotion; prosody only, applied after the codec.
- No NPU execution; ONNX Runtime CPU and LiteRT CPU/GPU only.
- Default RTF is above 1 on Snapdragon 870; Performance mode fixes speed but exceeds
  600 MB PSS.
- Long prompts (> 20 s) occasionally drop a function word; 15–20 s is the measured
  sweet spot.
- The ONNX prefill does not consume `ref_text`; it is a required project contract and
  future-backend input, not an ONNX conditioning signal.
- Human subjective evaluation is still pending; MP3/OGG import is implemented but not
  device-tested.
- Future: prepacked weight cache to combine low memory and RTF < 1; per-sentence
  pre-synthesis while TalkBack is idle; live microphone validation; flagship and Audio8
  re-measurement; optional ZONOS3-Mini backend.

## Contributing

Read [CONTRIBUTING.md](CONTRIBUTING.md). Model weights, voice recordings and reference
WAVs must not be committed.

## License and attribution

Project code is licensed under the [Apache License 2.0](LICENSE). MOSS-TTS-Nano and its
audio codec are Apache-2.0 (OpenMOSS); the INT8 conversion is by REALBITS. ONNX Runtime is
MIT. The Audio8 model is Apache-2.0 and its adapted Android sample code is MIT
(Copyright 2026 Daisuke Majima). WorkManager is Apache-2.0. WavLM-SV (MIT, Microsoft) is
used only by the local evaluation script, not shipped in the APK. The SentencePiece
tokenizer implementation in this repository is original Apache-2.0 code written against
the SentencePiece BPE algorithm and `tokenizer.model` format. See
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

TalkBack is a trademark of Google LLC. This independent project is not affiliated with or
endorsed by Google. Only clone voices whose owners have given permission. Generated audio
is synthetic; say so when sharing it.
