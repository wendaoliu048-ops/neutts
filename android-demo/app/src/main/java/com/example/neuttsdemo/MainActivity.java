package com.example.neuttsdemo;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.util.Log;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/**
 * Headless-friendly demo of NeuTTS Mini 1.
 *
 *   Speak with a stock voice:
 *     adb shell am start -n com.example.neuttsdemo/.MainActivity \
 *         --es text "你好，世界" --es voice wei --es lang zh --ez play false
 *
 *   Clone a voice from a WAV (in the app's external files dir) and speak with it:
 *     adb shell am start -n com.example.neuttsdemo/.MainActivity \
 *         --es text "这是克隆的声音" --es cloneRef ref.wav \
 *         --es transcript "参考音频里说的原话" --es newvoice myclone \
 *         --es voice wei --es lang zh --ez play false
 *
 * Writes <external files>/out.wav (24 kHz mono 16-bit) and logs under the tag "neuttsdemo".
 */
public class MainActivity extends Activity {
    private static final String TAG = "neuttsdemo";
    private static final int SR = 24000;
    private static final int REC_PERM = 42;

    // stock voices: name, language, transcript of the reference clip (neutts/voices/voices.json), demo line
    private static final String[][] VOICES = {
            {"wei", "zh", "原子如此微小,以至于这句话末尾的句号处可以",
                    "你好，我是 NeuTTS 本地语音合成，完全离线运行。"},
            {"mei", "zh", "薄墙不可能长时间抵抗得住一次坚决的",
                    "你好，我是 NeuTTS 本地语音合成，完全离线运行。"},
            {"hao", "zh", "土耳其三面环海：西面是爱琴海，北面是黑海",
                    "你好，我是 NeuTTS 本地语音合成，完全离线运行。"},
            {"amelia", "en", "It is part of the National Underground Railroad Network",
                    "Hello, this is NeuTTS running fully offline on the phone."},
    };

    private TextView status;
    private EditText input;
    private EditText transcriptInput;
    private Button recordButton;
    private Speaker speaker;
    private String voice = "wei";
    private String lang = "zh";
    private volatile boolean recording = false;
    private File lastRecording = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (12 * d);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        status = new TextView(this);
        status.setText("ready");
        status.setTextSize(13);
        root.addView(status);

        input = new EditText(this);
        input.setText(VOICES[0][3]);
        root.addView(input);

        transcriptInput = new EditText(this);
        transcriptInput.setHint("参考音频里说的原话（做克隆音色用）");
        transcriptInput.setTextSize(13);
        root.addView(transcriptInput);

        Button speakButton = new Button(this);
        speakButton.setText("合成并播放");
        speakButton.setOnClickListener(v -> speakFromUi());
        root.addView(speakButton);

        recordButton = new Button(this);
        recordButton.setText("录音 6 秒");
        recordButton.setOnClickListener(v -> onRecordClicked());
        root.addView(recordButton);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);

        Intent intent = getIntent();
        if (intent != null && intent.hasExtra("text")) {
            voice = intent.getStringExtra("voice") == null ? voice : intent.getStringExtra("voice");
            lang = intent.getStringExtra("lang") == null ? lang : intent.getStringExtra("lang");
            boolean play = intent.getBooleanExtra("play", false);
            boolean stream = intent.getBooleanExtra("stream", true);
            String cloneRef = intent.getStringExtra("cloneRef");
            String refTranscript = intent.getStringExtra("transcript");
            String newVoice = intent.getStringExtra("newvoice");
            if (cloneRef != null) {
                File ref = new File(cloneRef);
                if (!ref.isAbsolute()) ref = new File(getExternalFilesDir(null), cloneRef);
                start(intent.getStringExtra("text"), ref, refTranscript == null ? "" : refTranscript,
                        newVoice == null ? "cloned" : newVoice, stream, play);
            } else {
                start(intent.getStringExtra("text"), null, null, "", stream, play);
            }
        }
    }

    // ---------------------------------------------------------------- worker

    private void start(String text, File cloneRef, String refTranscript, String newVoice,
                       boolean stream, boolean play) {
        new Thread(() -> {
            try {
                if (speaker == null) {
                    long t0 = System.currentTimeMillis();
                    speaker = new Speaker(this);
                    Log.i(TAG, "model_ms=" + (System.currentTimeMillis() - t0) + " version=" + speaker.version());
                }
                String v = voice, l = lang;
                if (cloneRef != null) {
                    float[][] pcm = readWav(cloneRef);
                    int rate = (int) pcm[1][0];
                    long t0 = System.currentTimeMillis();
                    Object[] res = speaker.clone(this, pcm[0], rate, refTranscript, l, newVoice);
                    File mtv = (File) res[0];
                    int warnings = (Integer) res[1];
                    v = mtv.getName();
                    String cm = String.format(Locale.US,
                            "cloned voice=%s from=%s (%.2fs @%dHz) in %d ms mtv=%d bytes warnings=0x%x",
                            v, cloneRef.getName(), pcm[0].length / (float) rate, rate,
                            System.currentTimeMillis() - t0, mtv.length(), warnings);
                    Log.i(TAG, cm);
                    ui(cm);
                    if (text == null || text.isEmpty()) return;
                } else {
                    String[] sel = VOICES[0];
                    for (String[] c : VOICES) if (c[0].equals(voice)) sel = c;
                    long t0 = System.currentTimeMillis();
                    speaker.useStockVoice(this, sel[0] + ".mtv", sel[2], sel[1]);
                    Log.i(TAG, "voice_open_ms=" + (System.currentTimeMillis() - t0) + " voice=" + sel[0]);
                }
                if (text == null) return;

                long t0 = System.currentTimeMillis();
                float[] audio = speaker.synth(text, l, stream);
                long total = System.currentTimeMillis() - t0;
                if (audio == null) {
                    String err = "synth failed: " + speaker.lastError();
                    Log.e(TAG, err);
                    ui(err);
                    return;
                }
                double seconds = audio.length / (double) SR;
                File out = writeOut(audio);
                String msg = String.format(Locale.US,
                        "voice=%s lang=%s samples=%d (%.2fs audio) %s=%.0f ms synth_call=%d ms RTF=%.3f wav=%s",
                        v, l, audio.length, seconds, stream ? "first_chunk_ms" : "full_ms",
                        speaker.lastSynthesisMs(), total, total / 1000.0 / Math.max(seconds, 1e-6),
                        out.getAbsolutePath());
                Log.i(TAG, msg);
                ui(msg);
                if (play) play(audio);
            } catch (Throwable t) {
                Log.e(TAG, "error", t);
                ui("error: " + t);
            }
        }, "neutts-worker").start();
    }

    // ---------------------------------------------------------------- UI actions

    /** Clone from the recording if there is one + a transcript, then speak. */
    private void speakFromUi() {
        String text = input.getText().toString();
        String tr = transcriptInput.getText().toString().trim();
        if (lastRecording != null && lastRecording.exists() && !tr.isEmpty()) {
            start(text, lastRecording, tr, "myvoice", true, true);
        } else {
            start(text, null, null, "", true, true);
        }
    }

    private void onRecordClicked() {
        if (recording) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REC_PERM);
            return;
        }
        recording = true;
        recordButton.setEnabled(false);
        recordButton.setText("录音中… 6 秒");
        new Thread(() -> {
            try {
                File wav = new File(getExternalFilesDir(null), "ref.wav");
                try {
                    record(wav, 6, SR);
                } catch (Exception e) {
                    Log.w(TAG, "external write failed (" + e.getMessage() + "), using internal storage");
                    wav = new File(getFilesDir(), "ref.wav");
                    record(wav, 6, SR);
                }
                lastRecording = wav;
                ui("已录 6 秒 → ref.wav。请填写“参考音频里说的原话”，再点“合成并播放”，即用克隆的声音朗读。");
            } catch (Throwable t) {
                Log.e(TAG, "record error", t);
                ui("record error: " + t);
            } finally {
                recording = false;
                runOnUiThread(() -> {
                    recordButton.setEnabled(true);
                    recordButton.setText("录音 6 秒");
                });
            }
        }, "neutts-recorder").start();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REC_PERM && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            onRecordClicked();
        } else if (requestCode == REC_PERM) {
            ui("需要麦克风权限才能录音克隆");
        }
    }

    private void ui(String s) {
        runOnUiThread(() -> status.setText(s));
    }

    // ---------------------------------------------------------------- audio io

    private void record(File file, int seconds, int sampleRate) throws Exception {
        int min = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int bufSize = Math.max(min * 2, sampleRate * 2);
        AudioRecord rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sampleRate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize);
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
            rec.release();
            throw new IllegalStateException("AudioRecord not initialized");
        }
        int total = sampleRate * seconds;
        short[] pcm = new short[total];
        rec.startRecording();
        int got = 0;
        while (got < total) {
            int n = rec.read(pcm, got, Math.min(4096, total - got));
            if (n <= 0) break;
            got += n;
        }
        rec.stop();
        rec.release();
        float[] f = new float[got];
        for (int i = 0; i < got; i++) f[i] = pcm[i] / 32768f;
        writeWav(file, f, sampleRate);
        Log.i(TAG, "recorded " + got + " samples (" + (got / (float) sampleRate) + "s) -> " + file);
    }

    private void play(float[] audio) {
        AudioFormat format = new AudioFormat.Builder()
                .setSampleRate(SR)
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build();
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build())
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(audio.length * 4)
                .build();
        track.write(audio, 0, audio.length, AudioTrack.WRITE_BLOCKING);
        track.play();
    }

    /** Writes out.wav to the external files dir, falling back to the internal one if that is not writable. */
    private File writeOut(float[] audio) throws Exception {
        File out = new File(getExternalFilesDir(null), "out.wav");
        try {
            writeWav(out, audio, SR);
            return out;
        } catch (Exception e) {
            Log.w(TAG, "external write failed (" + e.getMessage() + "), using internal storage");
            out = new File(getFilesDir(), "out.wav");
            writeWav(out, audio, SR);
            return out;
        }
    }

    private static void writeWav(File file, float[] audio, int sampleRate) throws Exception {
        int n = audio.length;
        ByteBuffer pcm = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (float f : audio) {
            int s = (int) Math.round(Math.max(-1f, Math.min(1f, f)) * 32767f);
            pcm.putShort((short) s);
        }
        byte[] data = pcm.array();
        ByteBuffer h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        h.put("RIFF".getBytes());
        h.putInt(36 + data.length);
        h.put("WAVEfmt ".getBytes());
        h.putInt(16);
        h.putShort((short) 1);
        h.putShort((short) 1);
        h.putInt(sampleRate);
        h.putInt(sampleRate * 2);
        h.putShort((short) 2);
        h.putShort((short) 16);
        h.put("data".getBytes());
        h.putInt(data.length);
        if (file.getParentFile() != null) file.getParentFile().mkdirs();
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(h.array());
            out.write(data);
        }
    }

    /** Reads a 16-bit PCM WAV (any channel count, first channel kept). Returns {samples, {sampleRate}}. */
    private static float[][] readWav(File file) throws Exception {
        byte[] all = readAll(file);
        ByteBuffer bb = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN);
        if (all.length < 44 || bb.getInt(0) != 0x46464952) throw new IllegalArgumentException("not a RIFF/WAV file");
        int pos = 12, fmt = 0, channels = 1, rate = 24000, bits = 16;
        int dataOff = -1, dataLen = 0;
        while (pos + 8 <= all.length) {
            int id = bb.getInt(pos);
            int size = bb.getInt(pos + 4);
            if (id == 0x20746d66) { // "fmt "
                fmt = bb.getShort(pos + 8) & 0xffff;
                channels = bb.getShort(pos + 10) & 0xffff;
                rate = bb.getInt(pos + 12);
                bits = bb.getShort(pos + 22) & 0xffff;
            } else if (id == 0x61746164) { // "data"
                dataOff = pos + 8;
                dataLen = Math.min(size, all.length - dataOff);
                break;
            }
            pos += 8 + size + (size & 1);
        }
        if (dataOff < 0) throw new IllegalArgumentException("no data chunk");
        if (fmt != 1 || bits != 16) {
            throw new IllegalArgumentException("only 16-bit PCM WAV supported (fmt=" + fmt + ", bits=" + bits + ")");
        }
        int frames = dataLen / (2 * channels);
        float[] out = new float[frames];
        for (int i = 0; i < frames; i++) out[i] = bb.getShort(dataOff + i * 2 * channels) / 32768f;
        return new float[][]{out, {rate}};
    }

    private static byte[] readAll(File file) throws Exception {
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        }
    }
}
