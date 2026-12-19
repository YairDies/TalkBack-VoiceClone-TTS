# TalkBack VoiceClone TTS

An offline, free, and open-source Android text-to-speech engine that aims to bring
zero-shot voice cloning to TalkBack and other screen readers.

> **Project status: early scaffold (0.1.0).** The Android project, the TTS engine
> service, and the setup screen exist. The voice-cloning inference backend is not
> integrated yet, so this build does **not** synthesize speech.

## Why this project

Most high-quality voice-cloning tools depend on a cloud service. TalkBack users
should be able to choose a personal, expressive voice without sending text or
voice samples to a server. This project is being built around three constraints:

- **Offline by default.** Text, reference audio, and voice profiles stay on the device.
- **Free and open source.** The project is Apache-2.0 licensed; model choices must
  have compatible open licenses.
- **A real Android TTS engine.** TalkBack and other apps select it through the
  standard `TextToSpeechService` contract, not a custom integration.

Candidate open models:

- [ZONOS3-Mini](https://github.com/Zyphra/ZONOS3-Mini) - compact, multilingual,
  zero-shot voice cloning, Apache-2.0.
- [Audio8-TTS](https://github.com/Edge0-AI/Audio8_TTS) - compact zero-shot voice
  cloning, Apache-2.0.

The final runtime and model choice will be made from measured Android latency,
memory use, and audio quality. No model weights are included in this repository.

## Repository layout

```text
TalkBack-VoiceClone-TTS/
├── app/                 # Welcome and setup UI
├── tts-engine/          # TextToSpeechService and future inference boundary
├── gradle/wrapper/      # Pinned Gradle wrapper
├── build.gradle.kts     # Root build configuration
├── settings.gradle.kts  # Gradle modules
└── README.md
```

The `tts-engine` module exposes `VoiceCloneTtsService`. Its manifest entry uses
`android.intent.action.TTS_SERVICE` and `BIND_TTS_SERVICE`, so Android can bind to
it as a system TTS engine. The service currently returns an error for synthesis
requests and contains explicit TODOs for the model boundary.

## Status

| Area | State |
| --- | --- |
| Android project and Gradle wrapper | Done |
| TTS service registration | Done |
| Welcome / setup screen | Done |
| On-device voice profiles | Planned |
| ZONOS3-Mini or Audio8-TTS backend | Planned |
| Streaming PCM and cancellation | Planned |
| TalkBack end-to-end testing | Planned |
| Release signing and distribution | Planned |

## Build

Requirements:

- Android Studio with Android Gradle Plugin 9.5.3 support, or a compatible CLI setup
- JDK 17 or newer
- Android SDK Platform 36 and Build Tools 36.0.0

Build the debug APK with the checked-in wrapper:

```bash
./gradlew :app:assembleDebug
```

On Windows:

```powershell
.\gradlew.bat :app:assembleDebug
```

Install it on a connected device:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Open the app, tap **Open Android text-to-speech settings**, and select
**TalkBack VoiceClone TTS** as the preferred engine. Speech is expected to remain
unavailable until the backend is implemented.

## Design direction

The engine should eventually follow this path:

1. The user records or imports a short reference sample with explicit consent.
2. A local voice profile is created and stored in app-private storage.
3. The chosen model converts text and the profile into PCM audio on device.
4. `VoiceCloneTtsService` streams PCM to Android through `SynthesisCallback`.
5. TalkBack uses the engine like any other system TTS engine.

The Android service should stay small. Model loading, tokenization, audio decoding,
and voice-profile storage belong behind a separate engine interface so the model
and runtime can change without disturbing the platform contract.

## Roadmap

- [x] Create the Android project and TTS service scaffold.
- [x] Register the engine with Android and add a setup screen.
- [ ] Benchmark ZONOS3-Mini and Audio8-TTS on representative Android hardware.
- [ ] Define the inference adapter and document the selected runtime.
- [ ] Add voice profile capture, consent, and local storage.
- [ ] Implement streaming synthesis, stop/cancel behavior, and locale mapping.
- [ ] Add instrumentation tests and a TalkBack integration checklist.
- [ ] Publish a signed alpha build.

## Contributing

Contributions are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md) before opening a
pull request. Large features should start as an issue so the design can be agreed
on first.

## License

This project is licensed under the [Apache License 2.0](LICENSE). Model weights and
third-party runtimes keep their own licenses; review them before distributing a
build that bundles them.

TalkBack is a trademark of Google LLC. This independent project is not affiliated
with or endorsed by Google. Only clone voices that you have permission to use.
