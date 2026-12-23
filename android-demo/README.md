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

## Measured on a Redmi (arm64, Android 15) — build `fa8eace`

| text | voice/lang | audio | first chunk | whole call | RTF |
|---|---|---|---|---|---|
| 你好，我是本地语音合成，完全离线运行。 | wei / zh | 3.42 s | 123 ms | 885 ms | 0.259 |
| 这是一段测试语音，用来确认中文合成可以完整输出，而且速度足够快。 | mei / zh | 6.52 s | 426 ms | 1331 ms | 0.204 |
| The quick brown fox jumps over the lazy dog, and it sounds natural offline. | amelia / en | 4.92 s | 195 ms | 891 ms | 0.181 |

Model open (`neutts_model_open` + `neutts_voice_open`) takes 0.3–0.9 s once; the 123–426 ms figure is time to the
*first audio chunk* from `neutts_synthesize_stream`, so playback can start well before the sentence is finished.
README's 47 ms is the median of 43 phones, not a floor — this device lands at ~0.1 s.

## Gotchas

- **Stream callback must return non-zero.** `neutts_audio_callback` returning `0` *stops* the stream; a callback that
  returns 0 gives you exactly one chunk (~1440 samples) and a "successful" return code. Return `1` to keep going.
- **The voice's language must be able to speak the text's language.** `amelia` (opened with `en`) + `zh` text fails with
  `nothing to say in the text`; pick `wei`/`mei`/`hao` for Chinese, `amelia` for English (from `neutts/voices/voices.json`).
- **Debug APKs from CI are signed with a throwaway key**, so a second `adb install -r` fails with
  `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. Run `adb uninstall com.example.neuttsdemo` first (or add a fixed keystore).
- Uninstall leaves `/sdcard/Android/data/<pkg>` behind; if it is owned by the previous uid, writing `out.wav`
  throws `EACCES`. `adb shell rm -rf /sdcard/Android/data/com.example.neuttsdemo` before reinstalling.
