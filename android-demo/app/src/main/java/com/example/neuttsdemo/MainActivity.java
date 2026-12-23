package com.example.neuttsdemo;

import android.app.Activity;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/**
 * Headless-friendly demo:
 *   adb shell am start -n com.example.neuttsdemo/.MainActivity --es text "你好，世界" --ez play false
 * Writes <external files>/out.wav (24 kHz mono 16-bit) and logs timings under the tag "neuttsdemo".
 */
public class MainActivity extends Activity {
    private static final String TAG = "neuttsdemo";
    private static final int SR = 24000;

    // transcripts for the stock voices (see neutts/voices/voices.json in the NeuTTS repo)
    private static final String[][] VOICES = {
            {"wei", "原子如此微小,以至于这句话末尾的句号处可以"},
            {"mei", "薄墙不可能长时间抵抗得住一次坚决的"},
            {"hao", "土耳其三面环海：西面是爱琴海，北面是黑海"},
            {"amelia", "It is part of the National Underground Railroad Network"},
    };

    private TextView status;
    private Button button;
    private Speaker speaker;
    private String voice = "wei";
    private String lang = "zh";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        status = new TextView(this);
        status.setText("ready");
        status.setTextSize(14);
        root.addView(status);

        button = new Button(this);
        button.setText("合成并播放");
        button.setOnClickListener(v -> run("你好，我是 NeuTTS 本地语音合成，完全离线运行。", false, true));
        root.addView(button);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);

        Intent intent = getIntent();
        if (intent != null && intent.hasExtra("text")) {
            voice = intent.getStringExtra("voice") == null ? voice : intent.getStringExtra("voice");
            lang = intent.getStringExtra("lang") == null ? lang : intent.getStringExtra("lang");
            boolean play = intent.getBooleanExtra("play", false);
            boolean stream = intent.getBooleanExtra("stream", true);
            run(intent.getStringExtra("text"), stream, play);
        }
    }

    private synchronized void run(String text, boolean stream, boolean play) {
        new Thread(() -> {
            try {
                if (speaker == null) {
                    String[] sel = VOICES[0];
                    for (String[] v : VOICES) if (v[0].equals(voice)) sel = v;
                    long t0 = System.currentTimeMillis();
                    speaker = new Speaker(this, sel[0] + ".mtv", sel[1], lang);
                    Log.i(TAG, "open_ms=" + (System.currentTimeMillis() - t0) + " version=" + speaker.version());
                }
                long t0 = System.currentTimeMillis();
                float[] audio = speaker.synth(text, lang, stream);
                long total = System.currentTimeMillis() - t0;
                if (audio == null) {
                    String err = "synth failed: " + speaker.lastError();
                    Log.e(TAG, err);
                    ui(err);
                    return;
                }
                double seconds = audio.length / (double) SR;
                File out = new File(getExternalFilesDir(null), "out.wav");
                writeWav(out, audio);
                String msg = String.format(Locale.US,
                        "voice=%s lang=%s\nsamples=%d (%.2fs audio)\n%s=%.0f ms synth_call=%d ms RTF=%.3f\nwav=%s",
                        voice, lang, audio.length, seconds, stream ? "first_chunk_ms" : "full_ms",
                        speaker.lastSynthesisMs(), total, total / 1000.0 / Math.max(seconds, 1e-6),
                        out.getAbsolutePath());
                Log.i(TAG, msg.replace('\n', ' '));
                ui(msg);
                if (play) play(audio);
            } catch (Throwable t) {
                Log.e(TAG, "error", t);
                ui("error: " + t);
            }
        }, "neutts-worker").start();
    }

    private void ui(String s) {
        runOnUiThread(() -> {
            status.setText(s);
            button.setEnabled(true);
        });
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

    private static void writeWav(File file, float[] audio) throws Exception {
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
        h.putShort((short) 1);       // PCM
        h.putShort((short) 1);       // mono
        h.putInt(SR);
        h.putInt(SR * 2);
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
}
