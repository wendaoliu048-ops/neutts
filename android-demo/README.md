# NeuTTS Android demo

Minimal app that speaks text offline with [NeuTTS Mini 1](https://huggingface.co/neuphonic/neutts-mini-1) through the
`neutts.aar` prefab package (see `../.github/workflows/android-demo-apk.yml` for the exact staging steps: `app/libs/neutts.aar`,
the two `.gguf` models, `.mtv` voices and `neutts-data/` under `app/src/main/assets`).

No INTERNET permission: nothing leaves the phone.

## Usage

    # build in GitHub Actions: Actions -> "Android Demo APK" -> Run workflow
    adb install -r app-debug.apk

    # headless: synthesize to /sdcard/Android/data/com.example.neuttsdemo/files/out.wav
    adb shell am start -n com.example.neuttsdemo/.MainActivity \
        --es text "你好，我是本地语音合成，完全离线运行。" --es voice wei --es lang zh --ez play false
    adb logcat -s neuttsdemo

Or open the app and tap the button to hear it.

## Notes

- `Speaker.java` copies assets to `filesDir` once (the C library reads real files).
- `speaker.cpp` is the JNI glue from the upstream README, extended with streaming (`neutts_synthesize_stream`) and
  time-to-first-chunk measurement (`lastSynthesisMs()`).
- Stock voices: `wei` male / `mei` female / `hao` male (Chinese), `amelia` (English). Transcripts are in
  `neutts/voices/voices.json` upstream.
