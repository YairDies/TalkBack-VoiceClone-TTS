# TalkBack VoiceClone TTS

An offline, open-source Android text-to-speech engine that gives TalkBack and other
screen readers a zero-shot cloned voice. It runs **MOSS-TTS-Nano 100M INT8** on-device
with ONNX Runtime Mobile by default, and can optionally use **Audio8-TTS-Realistic** on
newer flagship phones.

The engine implements Android's `TextToSpeechService` contract, streams PCM frame by
frame while generating, and keeps the user's reference recording in app-private storage.
No model weights are shipped in the APK: models are downloaded on demand from Hugging
Face, resumed with HTTP Range and verified with SHA-256.

> **Status: functional on real hardware.** Tested on a Snapdragon 870 (POCO F3, 2021).
> Warm TTFA is 0.24–0.43 s and PSS stays at 453–524 MB in the default low-memory mode,
> but RTF there is 1.1–1.6 (slightly slower than real time). Enabling Performance mode
> reaches RTF ~0.9 at the cost of 847–940 MB PSS. See
> [Measured performance](#measured-performance).

## What works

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
- **Zero-shot voice cloning**: the user's reference WAV is resampled to 48 kHz, encoded
  by the MOSS codec encoder, and cached as `moss_codes.json`. A built-in voice is used
  before the user records one.
- **Backend selection** by SoC: Snapdragon 870-class devices default to MOSS; Snapdragon
  8 Gen 3/4/5 devices prefer Audio8 when downloaded, otherwise fall back to MOSS.
- **Streaming TTS service** with immediate `callback.start()`, chunks clamped to
  `SynthesisCallback.getMaxBufferSize()`, cancellation via `onStop()`, and `TTFA` /
  `RTF` / `MEM` logcat metrics.
- **Optional Audio8-TTS backend** (LiteRT) remains available for high-end hardware.
- **APK with no weights**: 16.08 MB, only small support assets remain.

## Why MOSS-TTS-Nano is the default

| | MOSS-TTS-Nano INT8 (ONNX) | Audio8-TTS-Realistic (LiteRT) |
| --- | --- | --- |
| Download | ~275 MB including codec | ~1.51 GB |
| Runtime | ONNX Runtime Mobile, CPU | LiteRT, CPU AR + GPU/CPU codec |
| On Snapdragon 870 | RTF 1.1–1.6 (low RAM) / ~0.9 (performance) | RTF 6.5–9.7 (measured previously) |
| PSS on Snapdragon 870 | 453–524 MB (low RAM) / 847–940 MB (performance) | ~1.1 GB |
| Languages | English, Chinese, Japanese | 23 languages |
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
│   ├── VoiceRecordingActivity.kt        # 10 s guide-sentence recording
│   └── download/ModelDownloadWorker.kt  # WorkManager foreground download
├── tts-engine/src/main/java/com/talkbackvoiceclone/tts/
│   ├── VoiceCloneTtsService.kt          # TextToSpeechService, backend selection, metrics
│   ├── BackendPolicy.kt                 # SoC + model availability decision
│   ├── PerformanceMode.kt               # low-memory vs optimized ONNX graphs
│   ├── VoiceProfile*.kt                 # reference WAV, transcript, MOSS cache, Audio8 codes
│   ├── ModelStore.kt                    # Audio8 model access (downloaded files)
│   ├── model/ModelCatalog.kt            # file URLs, sizes, SHA-256 values
│   ├── model/ModelDownloader.kt         # resumable download + verification
│   ├── moss/MossTtsEngine.kt            # MOSS streaming engine
│   ├── moss/SentencePieceTokenizer.kt   # on-device BPE tokenizer
│   ├── VoiceCloneEngine.kt              # Audio8 facade
│   └── audio8/                          # LiteRT port (MIT, adapted from official sample)
├── tts-engine/src/main/assets/audio8/   # only small support assets (1 MB reference check)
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
  so the simpler WorkManager path is used. `ModelDownloader` is independent of
  WorkManager and can be moved behind a UIDT `JobService` later.

`scripts/fetch-audio8-assets.*` remains as an optional developer prefetch helper for
`models/audio8-tts/`; it is not required to build or use the app.

## Use it

1. Install the APK (`adb install -r app/build/outputs/apk/debug/app-debug.apk`).
2. Open **TalkBack VoiceClone TTS** → **Manage models** → download **MOSS-TTS-Nano INT8**.
3. Optionally record your voice: **Record my voice (10 s)**, read the guide sentence
   exactly, then **Stop and save**. The WAV and transcript are stored privately.
4. Open **Android text-to-speech settings** and choose **TalkBack VoiceClone TTS** as the
   preferred engine; select **Mi Voz Clonada (MOSS)** (preferred automatically once it
   exists) or **MOSS (built-in)**.
5. Enable TalkBack and use it normally. The first synthesis loads the model (2.9–3.9 s);
   the service starts loading as soon as Android binds it, so later announcements begin
   in about 0.3 s.

**Performance mode** is a switch in Manage models. It trades RAM for speed:

- **Off (default):** all MOSS graphs run with ONNX Runtime `NO_OPT`; PSS stays under
  ~520 MB, RTF 1.1–1.6 on the POCO F3.
- **On:** decode and local sampler graphs are optimized by ONNX Runtime; RTF ~0.9,
  PSS 847–940 MB.

The TTS service reads the switch when it loads the model. Restart the TTS engine (or
reboot) after changing it.

### Logcat

```bash
adb logcat -s TTFA RTF VoiceCloneTts MossTtsEngine BackendPolicy ModelDownloader
```

- `TTFA`: `backend=`, `first_audio_ms` from `callback.start()` to the first PCM
  chunk, `load_ms` (cold load already completed before this utterance), `voice=`.
- `RTF`: `rtf` (wall time including callback blocking), `rtf_compute` (engine compute
  excluding callback time), `compute_ms`, `audio_s`, `sample_rate`.
- `MossTtsEngine`: `CHUNK prompt_len= text_tokens= frames= prefill_ms= loop_ms= codec_ms=`
  and `SYNTH ... first_audio_ms wall_ms compute_ms`.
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
Mobile 1.20.0, 4 CPU threads, 48 kHz mono output, voice `my_voice` (4.1 s English
reference clip, cached codes). Values from logcat on 2026-12-19; the device was not
thermally controlled, so ranges reflect run-to-run variation.

| Measurement | Result |
| --- | --- |
| APK size | **16.08 MB** (no model weights; ONNX Runtime + LiteRT native libraries account for most of it) |
| MOSS download | 288,067,050 B in ~58 s; all 13 SHA-256 checks passed |
| Engine load (warm cache, low-memory mode) | **2.9–3.9 s** (session creation + 0.4–0.8 s warmup) |
| First reference encode | 1.7–1.9 s, then cached in `moss_codes.json` |
| TTFA, service already loaded | **0.24–0.43 s** (target < 1.5 s met) |
| TTFA, first synthesis while loading | 3.1–4.2 s (includes 2.9–3.9 s load) |
| RTF, low-memory mode | **1.1–1.6** (compute RTF; wall RTF is similar or slightly higher) |
| RTF, Performance mode | **~0.9** (0.8–0.9 observed; target < 1 met) |
| PSS, low-memory mode | **453 MB** after load, **485–524 MB** after synthesis (target < 600 MB met) |
| PSS, Performance mode | 847–940 MB |
| TalkBack announcements | TTFA 0.29–0.43 s, RTF 1.2–1.6, PSS 485–524 MB, `voice=my_voice` |
| Reference clip / prompt | prompt length 129–144, 12–48 generated frames per sentence |

Per-chunk breakdown in low-memory mode (12-token sentence, 33 frames, 2.64 s audio):
prefill ~120 ms, frame loop ~2.4 s, codec decode ~0.5 s. ONNX Runtime graph optimization
(local sampler + decode) cuts the loop to ~1.8–2.0 s and reaches RTF ~0.9, but duplicates
INT8 weights in native memory and raises PSS to ~850–940 MB. That is the reason for the
Performance mode switch.

### Targets vs measured

| Target | Result |
| --- | --- |
| TTFA < 1.5 s (warm) | **Met**: 0.24–0.43 s |
| RTF < 1 on POCO F3 | **Met only in Performance mode** (~0.9). Default low-memory mode is 1.1–1.6. |
| PSS < 600 MB | **Met in default low-memory mode** (453–524 MB). Performance mode is 847–940 MB. |
| No models in APK | **Met**: 16.08 MB APK, no `.onnx`/`.tflite`/`.data`/tokenizer files |

Both targets cannot currently be met at the same time on this phone with ONNX Runtime
1.20.0. The default favours memory; Performance mode favours real-time playback. A
future optimization could prepack weights to a disk cache (ONNX Runtime
`session.save_external_prepacked_constant_initializers`) to get both; that is not
implemented here.

### TalkBack verification

The default TTS engine was temporarily switched to `com.talkbackvoiceclone.app`, and
TalkBack was driven with right-swipe focus navigation. Logcat showed:

- `BackendPolicy: selected MOSS-TTS-Nano INT8 for SM8250 ... moss_ready=true`
- `onLoadVoice id=my_voice name=Mi Voz Clonada (MOSS) backend=MOSS_TTS_NANO`
- `TTFA ... backend=MOSS_TTS_NANO first_audio_ms=290..430 load_ms=3079 voice=my_voice`
- `RTF ... backend=MOSS_TTS_NANO rtf=1.2..1.6 ...`
- `AUDIO_USAGE_ASSISTANCE_ACCESSIBILITY` with `uid 10116` (this app) at 48 kHz.

The original engine and accessibility settings were restored afterwards. A subjective
listening test of voice similarity was not possible in this environment.

## Verification status

- [x] APK builds without model weights; only small support assets remain.
- [x] Model Manager downloads MOSS from Hugging Face with foreground notification and
      SHA-256 verification.
- [x] MOSS engine loads, runs prefill/decode/local sampler/codec, and streams PCM.
- [x] Cloned-voice synthesis works through `TextToSpeechService` (`voice=my_voice`).
- [x] TalkBack drives the MOSS engine and audio is routed as accessibility playback.
- [x] Warm TTFA < 1.5 s and low-memory PSS < 600 MB.
- [ ] Default low-memory RTF is not below 1; Performance mode reaches ~0.9.
- [ ] Resumable Range download is implemented but a deliberate interruption test was not
      performed.
- [ ] Microphone recording UI with live human speech was not completed end to end on this
      test phone (the UI and codec encoding path were tested separately with a reference
      WAV; the phone's system UI hit a low-memory ANR and PIN lock during UI testing).
- [ ] Audio8 download and synthesis were not re-measured after switching to runtime
      downloads in this phase; its earlier measurements (RTF 6.5–9.7 on this phone) used
      the same LiteRT graphs.
- [ ] Subjective voice-similarity/naturalness evaluation and flagship (8 Gen 3/4) tests.

## Tests

```bash
./gradlew :tts-engine:testDebugUnitTest   # 22 JVM tests
./gradlew :app:lintDebug                 # 0 errors
```

MOSS end-to-end instrumentation test (needs the model downloaded on the device):

```bash
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r -e class com.talkbackvoiceclone.app.MossTtsInstrumentedTest \
  com.talkbackvoiceclone.app.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -s MOSS_TEST TTFA RTF VoiceCloneTts MossTtsEngine MEM
```

The test speaks two sentences through `TextToSpeech` bound to this engine, fails on any
utterance error, and logs cold/warm TTFA and RTF. The Audio8 encoder instrumentation test
is still present for the optional backend; it needs a reference WAV at
`files/reference.wav`.

## Limitations and roadmap

- MOSS supports English, Chinese and Japanese only. Audio8 adds more languages on
  high-end hardware.
- No emotion/breathing controls yet.
- No NPU execution; ONNX Runtime CPU and LiteRT CPU/GPU only.
- Default RTF is slightly above 1 on Snapdragon 870; Performance mode fixes speed but
  exceeds the 600 MB memory target.
- Model download requires network once; synthesis itself makes no network calls.
- Future: prepacked weight cache to combine low memory and RTF < 1; per-sentence
  pre-synthesis while TalkBack is idle; live microphone recording validation; flagship
  and Audio8 re-measurement; optional ZONOS3-Mini backend.

## Contributing

Read [CONTRIBUTING.md](CONTRIBUTING.md). Model weights, voice recordings and reference
WAVs must not be committed.

## License and attribution

Project code is licensed under the [Apache License 2.0](LICENSE). MOSS-TTS-Nano and its
audio codec are Apache-2.0 (OpenMOSS); the INT8 conversion is by REALBITS. ONNX Runtime is
MIT. The Audio8 model is Apache-2.0 and its adapted Android sample code is MIT
(Copyright 2026 Daisuke Majima). WorkManager is Apache-2.0. The SentencePiece tokenizer
implementation in this repository is original Apache-2.0 code written against the
SentencePiece BPE algorithm and `tokenizer.model` format. See
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

TalkBack is a trademark of Google LLC. This independent project is not affiliated with or
endorsed by Google. Only clone voices whose owners have given permission. Generated audio
is synthetic; say so when sharing it.
