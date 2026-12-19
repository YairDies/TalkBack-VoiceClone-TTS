# TalkBack VoiceClone TTS

An offline, open-source Android text-to-speech engine that gives TalkBack and other
screen readers a zero-shot cloned voice. It is built on
[Audio8-TTS-Realistic-0.6b](https://huggingface.co/litert-community/Audio8-TTS-Realistic-0.6b)
running on-device with LiteRT 2.2.0.

The engine implements Android's `TextToSpeechService` contract, streams decoded PCM to
TalkBack while a sentence is still being generated, and stores the user's voice profile
only in app-private storage. No network permission is requested.

> **Hardware reality check.** Synthesis is functionally working on a real phone, but the
> Snapdragon 870 test device (POCO F3, 2021) is far below real-time for this model. See
> [Measured performance](#measured-performance). Low-latency use needs newer hardware;
> the publisher's reference phones (Pixel 11 Pro, Galaxy S26) report RTF below 1.

## What works

- Android TTS engine service (`TextToSpeechService`) discoverable in system settings.
- Audio8-TTS-Realistic inference through LiteRT `CompiledModel` (arm64-v8a only).
- Streaming synthesis: `callback.start()` is called immediately, then PCM chunks are
  emitted as they are decoded, respecting `SynthesisCallback.getMaxBufferSize()`.
- Multi-sentence input: text is split into model-sized chunks (up to 49 tokens) without
  dropping words, so long TalkBack utterances are read in sequence.
- Voice profile recording screen (10 s guide sentence) and local profile storage.
- Voice catalog: `Mi Voz Clonada` (user profile, preferred automatically) plus two bundled
  fallback voices.
- Dynamic backend policy with clear logcat output: CPU AR (4 threads), GPU codec when its
  output passes the bundled CPU-reference check, otherwise CPU codec. NPU capability is
  detected and logged, but no NPU-compiled graphs are distributed.
- TTFA and RTF metrics in logcat under the `TTFA` and `RTF` tags.

## Why Audio8-TTS instead of ZONOS3-Mini in this phase

Both models are Apache-2.0. The project selected Audio8-TTS-Realistic for the first
end-to-end TalkBack integration because it is the one that currently ships everything
needed for arbitrary text and user voices on Android:

| Requirement | Audio8-TTS-Realistic | ZONOS3-Mini (LiteRT repo at the time of writing) |
| --- | --- | --- |
| Arbitrary text on Android | Official Kotlin Android sample | Android runner speaks only six prepared sentences; no Android text front end |
| User voice on Android | Encoder graph and "Record my voice" flow included | Speaker encoder is used by the desktop script; Android runner has no recording flow |
| Model size | ~1.58 GB | ~4.7 GB (LM alone is 3.34 GB float32) |
| Runtime | LiteRT 2.2.0 CompiledModel; AR CPU, codec GPU/CPU | CPU only per the model card; GPU output was not shown to match |
| Streaming starting point | Frame loop and decoder are directly usable | Prepared-input runner is not a TTS service |

ZONOS3-Mini can be added later behind `VoiceCloneEngine` once its Android text front end
and voice-recording path are available. Its integration is not hidden behind a fake
backend in this build.

## Repository layout

```text
TalkBack-VoiceClone-TTS/
├── app/                         # Welcome/setup UI and 10 s voice recording screen
├── tts-engine/
│   ├── src/main/java/com/talkbackvoiceclone/tts/
│   │   ├── VoiceCloneTtsService.kt     # TextToSpeechService contract, streaming callback, metrics
│   │   ├── VoiceCloneEngine.kt         # Audio8 facade: load, synthesizeStreaming, cancel
│   │   ├── BackendPolicy.kt            # CPU/GPU/NPU policy and logging
│   │   ├── ModelStore.kt               # Copies model assets to app-private storage
│   │   ├── VoiceProfile*.kt            # Profile model, store, encoder registration
│   │   ├── StreamingTextChunker.kt     # Long-text splitting for the 49-token limit
│   │   └── audio8/                     # LiteRT port adapted from the official MIT sample
│   ├── src/main/assets/audio8/         # Small committed assets + gitignored model weights
│   └── src/test/                       # JVM tests for Npy, WeightCache, ReferenceAudio, chunker
├── scripts/fetch-audio8-assets.{ps1,sh}
├── third_party/Audio8-TTS-Android-MIT.txt
├── THIRD_PARTY_NOTICES.md
├── LICENSE
├── README.md
└── CONTRIBUTING.md
```

## Requirements

- Android 8.0 (API 26) or newer, **arm64-v8a**
- At least 4 GB of free storage (the APK is ~1.58 GB, its extracted model copy is
  another ~1.58 GB, and the XNNPACK weight cache is ~365 MB)
- About 2 GB of free RAM while the engine is loaded; a 6 GB phone is recommended
- JDK 17+ and Android SDK Platform 36 / Build Tools 36.0.0 to build
- Android Gradle Plugin 9.5.3 (built-in Kotlin; no separate Kotlin plugin)

## Model assets

The five `.tflite` graphs and `tokenizer.json` are **not committed to git** (see
`.gitignore`). They are bundled into the APK as assets when present locally, and
`ModelStore` copies them into app-private storage on first use because LiteRT needs real
file paths.

Fetch and verify them from the official model repository:

```powershell
# Windows
powershell -ExecutionPolicy Bypass -File scripts/fetch-audio8-assets.ps1
```

```bash
# Linux / macOS
bash scripts/fetch-audio8-assets.sh
```

The scripts verify the SHA-256 values from the model repository's `SHA256SUMS` and write
to `tts-engine/src/main/assets/audio8/`. Committed small assets next to them:
`prompt_constants.json`, `codec_check_T128.{json,f32}`, the two bundled reference voices
and license texts.

After fetching, the assets directory is ~1.58 GB and the debug APK is ~1.58 GB.
**Do not commit these files.**

## Build and install

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

On Windows use `gradlew.bat`. If the model assets are missing the APK still builds, but
the app and service report `MissingModelAssets` and synthesis returns
`ERROR_NOT_INSTALLED_YET`.

The build sets `android.uniquePackageNames=false` because LiteRT 2.2.0 publishes
`litert` and its transitive `litert-api` with the same manifest namespace; AGP 9 rejects
the pair. This is a documented upstream issue
([LiteRT #8474](https://github.com/google-ai-edge/LiteRT/issues/8474)) and can be removed
when LiteRT ships distinct namespaces.

## Use it

1. Open **TalkBack VoiceClone TTS** and tap **Record my voice (10 s)**.
2. Read the guide sentence exactly as shown. Recording stops at 10.03 s or when you tap
   **Stop and save**. The take is trimmed/normalized, encoded to codec codes and saved as
   `my_voice` in `filesDir/audio8/voices/my_voice` (`reference.wav`, `codes.npy`,
   `meta.json`).
3. Return to the main screen and tap **Test the TTS engine** for a quick synthesis test.
4. Open **Android text-to-speech settings** and choose **TalkBack VoiceClone TTS** as the
   preferred engine, then select **Mi Voz Clonada** as its voice. TalkBack also prefers
   it automatically via `onGetDefaultVoiceNameFor`.
5. Enable TalkBack and use it normally.

You can delete the user profile from the recording screen; this removes all three files.
The two bundled fallback voices (LibriSpeech English and Fun-ASR Japanese) work without
recording anything.

### Logcat metrics

```bash
adb logcat -s TTFA RTF VoiceCloneTts VoiceCloneEngine BACKEND
```

- `TTFA`: `first_audio_ms` from `callback.start()` to the first audio chunk. On a cold
  service this includes `load_ms` (model materialization, graph creation, GPU codec
  check). `voice=` identifies the profile used.
- `RTF`: `rtf = synth_ms / audio_s` for the synthesis loop (model load excluded);
  `rtf_compute` excludes time spent blocked inside `audioAvailable`. `codec=` is GPU or CPU.
- `VoiceCloneEngine`: per-synthesis frames, audio seconds, first-audio time, codec time
  and per-phase graph creation/warmup times.
- `BACKEND`: SoC, CPU threads, AR backend, codec mode and NPU fallback reason.

## Measured performance

Test device: **Xiaomi M2012K11AG (POCO F3 / Redmi K40, alioth)**, Snapdragon 870
(SM8250), Adreno 650, Android 13 (API 33), 6 GB RAM, arm64-v8a. Final configuration:
LiteRT 2.2.0, AR on CPU with 4 threads, GPU (OpenCL) codec, XNNPACK weight cache hit,
T192 decoder lazy.

| Measurement | Result |
| --- | --- |
| Warm-cache engine load | **23.1 s** (GPU check ~11.3 s, T128 GPU warmup ~5.5 s, weight-cache prepare ~1.1 s) |
| Cold first load after install | **55.9 s** in the earlier T192-prewarmed configuration; not re-measured after clearing caches with the final lazy-T192 configuration |
| First utterance, app probe (cold service) | TTFA **30.8 s**, of which load was 23.1 s; voice `my_voice`; 2.88 s audio |
| Warm utterance, app probe | TTFA **7.80 s**; RTF **6.5** (engine compute RTF 6.0); 62 frames / 2.88 s audio; codec 11.6 s |
| Warm TalkBack announcements | TTFA **8.1–8.4 s**; RTF **9.5–9.7** for 1.67 s utterances; `voice=my_voice` |
| GPU codec check | correlation **0.99984** against bundled CPU reference, passes |
| CPU codec comparison | RTF **12.4**, codec 37.7 s for 3.9 s audio — GPU is faster even on this old Adreno |
| Encoder registration | 3.92 s kept audio → 85 frames; encoder create 2.37 s + encode 12.97 s |
| Process memory after load | PSS **1.10 GB**, RSS **1.17 GB** (without T192) |

These numbers are **not** low-latency and **not** real-time on this 2021 phone. The
publisher reports RTF 0.80–0.88 on Pixel 11 Pro / Galaxy S26. On this Snapdragon 870 the
codec has a large fixed per-call cost (~5.5 s on GPU, ~19 s on CPU) and the CPU AR loop is
slower than real time. Streaming still starts playback earlier than a full-utterance
decode (first chunk after 16 frames instead of after all frames), but the gaps between
chunks remain long on this hardware. Do not interpret these results as representative of
current flagship phones.

### TalkBack verification

The default TTS engine was temporarily switched to `com.talkbackvoiceclone.app` and
TalkBack was exercised with right-swipe focus navigation. Logcat showed:

- `onLoadVoice id=my_voice name=Mi Voz Clonada`
- `TTFA ... voice=my_voice` and `RTF ... voice=my_voice`
- `reportAudiotrackParameters ... usage is AUDIO_USAGE_ASSISTANCE_ACCESSIBILITY`
  from the engine process, confirming TalkBack used this engine's audio.

The original engine and TalkBack settings were restored after the test. A human listening
test of voice similarity was not possible in this environment.

## Verification status

- [x] APK builds with the five graphs and tokenizer inside `assets/audio8/`.
- [x] Engine loads on a real arm64 phone and selects the GPU codec after its check passes.
- [x] Cloned-voice synthesis works through the service (`voice=my_voice` in logs).
- [x] TalkBack drives the engine and the audio is routed as accessibility playback.
- [x] Voice encoder/profile store verified on-device with a reference WAV through the
  instrumentation test.
- [ ] Microphone recording UI validated with a live human take. The screen, permission
  flow and encoder code are implemented; the test phone's system UI hit a low-memory ANR
  and then the PIN lock during UI testing, so the UI path could not be completed on-device.
- [ ] Subjective voice-similarity / naturalness evaluation.
- [ ] RTF/TTFA on current flagship hardware (Pixel 11 Pro / Galaxy S26 class) and NPU
  graphs. The NPU path is detection-only until AOT-compiled graphs exist.

## Tests

```bash
./gradlew :tts-engine:testDebugUnitTest
./gradlew :app:lintDebug
```

The encoder instrumentation test needs a reference WAV at
`files/reference.wav` (the repository does not bundle a human recording):

```bash
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb push /path/to/reference.wav /data/local/tmp/reference.wav
adb shell run-as com.talkbackvoiceclone.app cp /data/local/tmp/reference.wav files/reference.wav
adb shell am instrument -w -r -e class com.talkbackvoiceclone.app.VoiceRegistrationInstrumentedTest \
  com.talkbackvoiceclone.app.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -s VOICE_TEST VoiceCloneRegistrar
```

The test expects the reference clip to say "The quick brown fox jumps over the lazy dog
near the riverbank." because that sentence becomes the profile transcript.

## Roadmap

- Add a compact streaming decoder (or a shorter first codec window) to cut the fixed
  first-chunk cost on phones where the T128 call dominates TTFA.
- Add a debug WAV dump and an automated device benchmark to compare TTFA/RTF across
  codec modes and hardware.
- Validate the microphone recording UI with live speech and add a spoken test loop.
- Add AOT NPU graphs for supported SoCs and expose a real NPU backend; the current
  policy only detects capability and logs the fallback.
- Evaluate a second backend (ZONOS3-Mini) once an Android text front end is available.
- Consider moving the 1.58 GB model out of the APK into an in-app download/import flow
  while keeping the asset-bundled build for offline installations.

## Contributing

Read [CONTRIBUTING.md](CONTRIBUTING.md). Model weights, voice recordings and reference
WAVs must not be committed.

## License and attribution

Project code is licensed under the [Apache License 2.0](LICENSE). The Audio8-TTS model is
Apache-2.0; the adapted Android sample code is MIT (Copyright 2026 Daisuke Majima);
bundled reference voices are CC BY 4.0 (LibriSpeech) and Apache-2.0 (Fun-ASR). See
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) and
[third_party/Audio8-TTS-Android-MIT.txt](third_party/Audio8-TTS-Android-MIT.txt).

TalkBack is a trademark of Google LLC. This independent project is not affiliated with or
endorsed by Google. Only clone voices whose owners have given permission. Generated audio
is synthetic; say so when sharing it.
