# NeuTTS Android demo

Minimal app that speaks text offline with [NeuTTS Mini 1](https://huggingface.co/neuphonic/neutts-mini-1) through the
`neutts.aar` prefab package (see `../.github/workflows/android-demo-apk.yml` for the exact staging steps: `app/libs/neutts.aar`,
the two `.gguf` models, `.mtv` voices and `neutts-data/` under `app/src/main/assets`).

No INTERNET permission: nothing leaves the phone. The only permission is `RECORD_AUDIO`, used to record a voice to clone.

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

## Voice cloning

Cloning needs one more model file, the voice encoder; add `--cloning` to `get_models.sh` (it stages
`neutts-voice-encoder-q8_0.gguf`, ~49 MB, into `assets/`, which is what the workflow below does).

Headless, from a WAV you already have:

    adb push ref.wav /data/local/tmp/ref.wav
    adb shell "run-as com.example.neuttsdemo sh -c 'mkdir -p files && cp /data/local/tmp/ref.wav files/ref.wav'"
    adb shell am start -n com.example.neuttsdemo/.MainActivity \
        --es text "这是用克隆音色合成的一句话。" \
        --es cloneRef /data/data/com.example.neuttsdemo/files/ref.wav \
        --es transcript "参考音频里说的原话" --es newvoice myclone --es lang zh --ez play false

`cloneRef` may be relative to the external files dir or absolute; `transcript` must be what the reference clip
actually says. In the app: tap **录音 6 秒**, type the transcript into the second field, then **合成并播放** — the
recording is cloned once and spoken with the new voice from then on.

API used (`neutts.h`):

    neutts_voice_create_ex(model, encoder_path, samples, n_samples, sample_rate,
                           transcript, language, out_path, &warnings)   // writes <name>.mtv, 8..192 kHz mono float

`warnings` is a bitmask: `1<<0` SHORT (<3 s), `1<<1` LONG (>15 s), `1<<2` EDGE_NOISE (clipping/noise at the edges),
`1<<3` TIMING. 5–8 s of clean speech works best.

Measured on the same Redmi (6.52 s reference, 24 kHz):

| step | result |
|---|---|
| `neutts_voice_create_ex` | 1.95–2.45 s, `myclone.mtv` 164,528 bytes, `warnings=0x4` (EDGE_NOISE, reference was TTS output) |
| synthesis with the cloned voice | 4.46 s audio, first chunk 98 ms, whole call 496 ms, RTF 0.111 |
| same text, stock `mei` | 4.20 s audio, 178 ms, 985 ms, RTF 0.235 (envelope corr. 0.879 vs clone — same words, different timbre levels: RMS 1897 vs 4382) |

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
  throws `EACCES`. The app now falls back to `getFilesDir()` in that case, but `adb shell rm -rf
  /sdcard/Android/data/com.example.neuttsdemo` before reinstalling keeps things clean.
- Cloning from a TTS-generated reference triggers `warnings=0x4` (EDGE_NOISE) because the clip starts mid-speech;
  use a real 5–8 s recording with a bit of silence at both ends for the best copy.
