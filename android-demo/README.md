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

Or open the app and use it directly.

## The app (小讯朗读)

Four numbered steps on one screen, dark cards, everything in Chinese. Chips wrap onto a second line
(`FlowLayout`) so nothing is cut off at the right edge:

0. **Header** — a 「完全离线」 badge, then a single status card with a coloured dot (green = ready, blue = working,
   amber = something to fix) and a thin indeterminate bar only while a job is running.
1. **选择音色** — language tabs (中文 / 英语 / 日语 … 按模型支持的语言自动列出), the voices for that language
   (all 22 stock `.mtv` files in `neutts/voices/`, filtered by `neutts_supports_language`), a 「克隆音色」tab for
   your own voices, a one-line "现在用：…" readout and a **试听** chip that speaks a short sample with the selected
   voice without touching the text box. The choice is remembered across launches.
2. **输入文字** — a text box with a live counter (`N 字 · 预计读 M 秒`), a **粘贴** chip (drops in whatever you last
   copied, so long text needn't be typed here), a **清空** chip (dimmed while the box is empty), and five one-tap
   examples (打个招呼 / 绕口令 / 数字与日期 / English / 长段落). Long text is split at sentence ends and spoken
   sentence by sentence, so the 30 s per-call ceiling never gets hit. **语速** chips (慢 0.8× / 正常 / 快 1.2×,
   remembered) stretch playback with `AudioTrack.setPlaybackParams`, which keeps the pitch.
   If the typed text looks like another language than the selected voice (e.g. English text with `mei`), the app
   asks first and offers to switch to a matching voice instead of letting the model fail.
   While speaking: a **停止** button, and a card that shows the current sentence with the word being spoken
   highlighted (word timings come from `neutts_synthesize_stream_words`). **开始朗读** and **停止** live in a pinned
   bottom bar outside the scroll view, so the main action is always on screen; status lines are kept short
   (「试听完成 · 3.2 秒」/「读完了（4.4 秒，2 句）· 可保存或分享」) and never split a quoted button name.
3. **克隆一个自己的音色** — collapsed by default (tap the header or 展开/收起, remembered), so the main flow fits
   one screen. Inside: 5 / 6 / 8 s recording length chips, **开始录音** (tap again mid-way to stop early; a live
   level meter and countdown run while recording), **听录音** to replay, the transcript box, an optional name
   (default 我的音色) and **生成音色**. The language is guessed from the transcript (CJK → zh, kana → ja,
   hangul → ko, otherwise en). Too-short / silent / noisy recordings are called out in plain Chinese before you
   clone; afterwards the new voice is selected and a demo line is spoken with it.
4. **我的音色** — hidden until you have one; each cloned voice is a card with language, size, date and
   **用这个 / 试听 / 删除** (deleting asks first).

**保存到音乐** writes the last result as a WAV through MediaStore (`Music/NeuTTS/`), then **分享** hands that file
to another app via a chooser. Both stay visible but dim until there is something to save, and tapping one explains
what is missing ("先点「开始朗读」生成声音，再保存" / "先点『保存到音乐』，再分享") instead of sitting dead.
The WAV keeps the normal speaking rate; only in-app playback is sped up.
Nothing is uploaded anywhere: there is still no INTERNET permission.

Scripted extras understood by `MainActivity` (handled by `Cli.java`):

| extra | meaning |
|---|---|
| `text` | what to say (presence of this extra switches to the headless path — no UI) |
| `voice` / `lang` | stock or cloned voice name (default `mei`), language (default: the voice's) |
| `play` | `--ez play true` plays through the speaker |
| `cloneRef` / `transcript` / `newvoice` | clone first from that WAV, then speak with the result |

## Notes

- `Speaker.java` copies assets to `filesDir` once (the C library reads real files). Cloned voices live in
  `filesDir/voices/<name>.mtv`, separate from the stock ones copied to `filesDir/`.
- `speaker.cpp` is the JNI glue from the upstream README, extended with streaming (`neutts_synthesize_stream` /
  `neutts_synthesize_stream_words`), cancellation (`g_stop` makes the audio callback return 0), word timings
  (`nativeWordDump`) and time-to-first-chunk measurement (`lastSynthesisMs()`).
- Stock voices: `neutts/voices/voices.json` lists 22 voices in 9 languages (`zh`, `en`, `ja`, `ko`, `de`, `fr`,
  `es`, `it`, `pt`); the app only shows the ones the loaded model reports as supported.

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

`cloneRef` may be relative to `filesDir` or absolute; `transcript` must be what the reference clip actually says.
In the app: pick 5/6/8 s, tap **开始录音**, type the transcript, tap **生成音色** — the voice is cloned, selected and
used to speak a demo line straight away.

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
- **The CI key is fixed now** (`android-demo/keystore.jks`, alias/password `neuttsdemo`, a throwaway demo key).
  `assembleDebug` is signed with it, so later builds install over earlier ones with plain `adb install -r` and
  cloned voices survive the update. Builds before this change used a fresh random debug key each run, so the first
  upgrade from one of those still needs `adb uninstall com.example.neuttsdemo` once.
- Uninstall leaves `/sdcard/Android/data/<pkg>` behind; if it is owned by the previous uid, writing `out.wav`
  throws `EACCES`. The app now falls back to `getFilesDir()` in that case, but `adb shell rm -rf
  /sdcard/Android/data/com.example.neuttsdemo` before reinstalling keeps things clean.
- Cloning from a TTS-generated reference triggers `warnings=0x4` (EDGE_NOISE) because the clip starts mid-speech;
  use a real 5–8 s recording with a bit of silence at both ends for the best copy.
