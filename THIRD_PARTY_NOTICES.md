# Third-party notices

TalkBack VoiceClone TTS is licensed under the Apache License 2.0 (see [LICENSE](LICENSE)).
The following components and assets keep their own licenses.

## MOSS-TTS-Nano 100M (INT8 ONNX)

- Model: OpenMOSS/MOSS-TTS-Nano (100M), Apache-2.0, <https://github.com/OpenMOSS/MOSS-TTS-Nano>.
- INT8 conversion and shared external data: REALBITS/MOSS-TTS-Nano-100M-ONNX-int8,
  Apache-2.0, <https://huggingface.co/REALBITS/MOSS-TTS-Nano-100M-ONNX-int8>.
- Audio codec: OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano-ONNX, Apache-2.0,
  <https://huggingface.co/OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano-ONNX>.
- The model files (`moss_*.onnx`, `*.data`, `tokenizer.model`, manifests/templates and
  codec graphs) are **not committed**; the app downloads them on demand into
  `filesDir/models/moss-tts-nano-int8/` and verifies their SHA-256. The model's own
  license/README files are listed in the Hugging Face repositories above.
- The SentencePiece tokenizer algorithm was reimplemented in Kotlin in
  `tts-engine/src/main/java/com/talkbackvoiceclone/tts/moss/SentencePieceTokenizer.kt`
  against the Apache-2.0 SentencePiece BPE algorithm
  (<https://github.com/google/sentencepiece>) and the model's `tokenizer.model` format.
  No SentencePiece code or JNI library is bundled.

## ONNX Runtime Mobile

- `com.microsoft.onnxruntime:onnxruntime-android:1.20.0`, MIT License,
  Copyright (c) Microsoft Corporation, <https://github.com/microsoft/onnxruntime>.
- The AAR supplies `libonnxruntime.so`, `libonnxruntime4j_jni.so` and the Java
  `ai.onnxruntime` API used by `MossTtsEngine`.

## WavLM-SV (evaluation only, not shipped)

- `microsoft/wavlm-base-plus-sv`, MIT License, Microsoft, used only by
  `scripts/voice-quality/evaluate_similarity.py` to compute speaker-embedding cosine
  similarity on a development machine.
- ONNX conversion: `Xenova/wavlm-base-plus-sv`, file `onnx/model.onnx`,
  <https://huggingface.co/Xenova/wavlm-base-plus-sv>.
- The model is **not** downloaded by the app, embedded in the APK, or used at runtime.

## WorkManager

- `androidx.work:work-runtime-ktx:2.10.5`, Apache-2.0, Android Open Source Project /
  Google, <https://developer.android.com/jetpack/androidx/releases/work>.
- Used for the long-running foreground model download worker.

## Audio8-TTS-Realistic-0.6b

- Upstream model: Edge0/Audio8-TTS-Realistic-Air (formerly Audio8-TTS-Realistic-0.6b),
  Apache-2.0.
- LiteRT conversion and Android sample: litert-community/Audio8-TTS-Realistic-0.6b,
  <https://huggingface.co/litert-community/Audio8-TTS-Realistic-0.6b>.
- The five `.tflite` graphs and `tokenizer.json` are downloaded on demand by the app
  and are not committed.
- License and notice shipped as small APK assets:
  `tts-engine/src/main/assets/audio8/licenses/Audio8-TTS-Model-LICENSE.txt` and
  `Audio8-TTS-Model-NOTICE.txt`.

## Audio8-TTS Android sample code

The low-level LiteRT port in `tts-engine/src/main/java/com/talkbackvoiceclone/tts/audio8/`
and the encoder registration flow are adapted from the official Android sample in
`litert-community/Audio8-TTS-Realistic-0.6b/android`.

```text
MIT License

Copyright (c) 2026 Daisuke Majima

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

The full text is also in [third_party/Audio8-TTS-Android-MIT.txt](third_party/Audio8-TTS-Android-MIT.txt)
and in the APK assets as `audio8/licenses/Audio8-TTS-Android-MIT.txt`.

## LiteRT 2.2.0

- `com.google.ai.edge.litert:litert:2.2.0` (which brings `litert-api`), Apache-2.0,
  Google AI Edge, <https://ai.google.dev/edge/litert>.
- The CompiledModel API, CPU accelerator and OpenCL GPU accelerator are distributed in
  that AAR.

## Bundled reference voices

- `en_librispeech_1272`: LibriSpeech dev-clean, speaker 1272, CC BY 4.0
  (<https://www.openslr.org/12>). The codes and transcript were prepared by the
  Audio8-TTS LiteRT model repository.
- `ja_funasr_example`: the example clip from FunAudioLLM/Fun-ASR-Nano-2512, Apache-2.0.
  The codes and transcript were prepared by the Audio8-TTS LiteRT model repository.

These two voices are fallbacks for the optional Audio8 backend. "Mi Voz Clonada" is
created on the device from a 10-second recording and never leaves app-private storage.
The MOSS backend instead uses a built-in voice from `browser_poc_manifest.json` until
the user records one, and encodes the user's WAV with the MOSS codec.

## ZONOS3-Mini

ZONOS3-Mini was evaluated as an alternative backend and is not included in this build.
Its LiteRT repository is Apache-2.0: <https://huggingface.co/litert-community/ZONOS3-Mini>.
