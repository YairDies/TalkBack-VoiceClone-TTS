# Materials

The reference recording and generated clips are **not committed** because they contain a
real speaker's voice. Generate them locally:

1. Push the reference WAV with the exact transcript to
   `/sdcard/Android/data/com.talkbackvoiceclone.app/files/ref26.wav`.
2. Run `com.talkbackvoiceclone.app.VoiceQualityInstrumentedTest` (see the README).
3. Pull `files/voice-quality/` and `files/voice-quality-dur/`.

Expected files: `reference_mono.wav`, `cloned_1..3.wav`, `base_1..3.wav`,
`cloned_2_warm.wav`, and the `dur{10,15,20,26}_s{1,2,3}.wav` comparison set.
Keep them outside git; `docs/voice-quality/materials/*.wav` is ignored.
