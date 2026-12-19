# Contributing to TalkBack VoiceClone TTS

Thanks for helping build an offline, accessible voice-cloning TTS engine. This
project is at an early stage, so design discussion is as valuable as code.

## Before you start

- Search existing issues and pull requests before opening a new one.
- Open an issue before a large feature, a model/runtime change, or a new dependency.
- Keep the project offline-first, free, and compatible with Apache-2.0.
- Be respectful. Harassment, discrimination, and non-consensual voice cloning are
  not acceptable in this community.

## Development setup

Requirements:

- JDK 17 or newer
- Android SDK Platform 36 and Build Tools 36.0.0
- Android Studio with Android Gradle Plugin 9.5.3 support (optional but recommended)
- About 2 GB free disk for the build, plus the models you choose to download

The APK ships **no model weights**: MOSS-TTS-Nano INT8 and Audio8-TTS are downloaded
on demand from the app's Model Manager into `filesDir/models/<model-id>/`. Build and
run the checks with the checked-in wrapper:

```bash
./gradlew :tts-engine:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

On Windows, use `gradlew.bat`. Do not commit `local.properties`, SDK paths, signing
keys, reference WAVs, voice profiles, or model weights (`models/`, `*.onnx`,
`*.tflite`, `*.data` and `tokenizer.model` are ignored).

`scripts/fetch-audio8-assets.*` is an optional developer helper that prefetches the
Audio8 files into `models/audio8-tts/` for offline inspection or adb seeding. It is not
needed to build or to use the app.

To test MOSS end to end, download MOSS in Model Manager and run the instrumentation test
described in the README. It measures TTFA, RTF and PSS and fails if synthesis reports an
error.

Reference contract: a reference must be 10–30 s and needs its **exact transcript**
(`ref_text`). The app rejects shorter/longer clips and blank text; the engine throws
`MissingReferenceTextException` if a cloning request arrives without `ref_text`. Do not
relax this to "try anyway": the project treats it as non-negotiable.

Voice-quality changes need evidence. Follow
[`docs/voice-quality-protocol.md`](docs/voice-quality-protocol.md): objective WavLM-SV
cosine similarity and ASR WER are useful, but a human panel of at least 3 judges is still
required before claiming subjective intelligibility. Keep reference WAVs and generated
clips out of git.

The build sets `android.uniquePackageNames=false` in `gradle.properties` because
LiteRT 2.2.0's `litert` and transitive `litert-api` artifacts use the same manifest
namespace. Remove that workaround only after LiteRT fixes the upstream collision
(<https://github.com/google-ai-edge/LiteRT/issues/8474>).

See the README for the device tests. `VoiceQualityInstrumentedTest` needs a 10–30 s
reference WAV (`ref26.wav`) with its exact transcript and a connected phone; the MOSS
codec encoder is the slow part. Do not commit the WAV or the generated clips.

## Branches and commits

Create a topic branch from `main`:

```text
feat/voice-profile-capture
fix/tts-cancellation
docs/engine-architecture
```

Use clear Conventional Commits messages, for example:

```text
feat: add voice profile storage boundary
fix: release PCM buffer when synthesis is stopped
docs: describe the LiteRT integration plan
```

## Pull requests

A pull request should:

- Explain the problem and the chosen approach.
- Build with `./gradlew :app:assembleDebug`.
- Pass `./gradlew :app:lintDebug` and `./gradlew :tts-engine:testDebugUnitTest`.
- Include tests when logic can be tested without a device.
- Include a TalkBack or accessibility check when the UI changes.
- Avoid committing binaries, model weights, secrets, or generated build output.
- Update the README or docs when behavior or setup changes.

Keep Android's `TextToSpeechService` contract intact. Synthesis must remain
synchronous from the service's perspective, cancellation must be honored, and the
service must not retain a `SynthesisCallback` after `onSynthesizeText` returns.

## Model and dependency contributions

Models and runtimes are the highest-risk part of this project. For a proposed
addition, document:

- License and redistribution terms (commercial use must be allowed).
- Model size, memory footprint, and expected Android runtime.
- Input sample rate and output PCM format.
- Supported languages and hardware acceleration.
- How weights are obtained, verified with a checksum, and kept out of git.
- Whether any network access is required. The default must be no network access.

Do not add a model simply because it works on desktop. Include measurements from an
Android device when possible.

## Voice data and privacy

- Obtain explicit consent before using a reference voice.
- Store voice profiles in app-private storage.
- Do not log raw text, reference audio, or speaker embeddings.
- Provide a clear way to delete voice profiles.
- Do not add telemetry or cloud calls without an explicit, reviewed design.

## Reporting bugs

Include the Android version, device model, app version, selected TTS engine, and
steps to reproduce. Never attach a private voice recording to a public issue.

## License

By contributing, you agree that your contributions are licensed under the
[Apache License 2.0](LICENSE).
