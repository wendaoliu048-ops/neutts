package com.example.neuttsdemo;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;

/**
 * Scripted runs, driven by intent extras (used by adb / CI):
 *   --es text "..."            what to say (required)
 *   --es voice mei             stock or cloned voice name (default from --es lang, else mei)
 *   --es lang zh               language for synthesis (default: the voice's language)
 *   --ez play false            play through the speaker (default false in scripted runs)
 *   --es cloneRef <wav>        clone a voice from this WAV first (name relative to filesDir or absolute)
 *   --es transcript "..."      what the reference clip says (needed with cloneRef)
 *   --es newvoice myclone      name of the new voice (default myclone)
 */
public class Cli {
    public static final String TAG = "neuttsdemo";

    public static void run(Activity act, Intent in) {
        long t0 = SystemClock.uptimeMillis();
        File extDir = act.getExternalFilesDir(null);
        if (extDir == null) extDir = act.getFilesDir();
        String wavPath = null;
        try (Speaker sp = new Speaker(act)) {
            Log.i(TAG, "model_ms=" + (SystemClock.uptimeMillis() - t0) + " version=" + sp.version());

            String voiceName = in.getStringExtra("voice");
            String lang = in.getStringExtra("lang");
            String transcript = in.getStringExtra("transcript");
            String text = in.getStringExtra("text");
            if (text == null) text = "";

            if (in.hasExtra("cloneRef")) {
                String ref = in.getStringExtra("cloneRef");
                File refFile = new File(ref);
                if (!refFile.isAbsolute()) refFile = new File(act.getFilesDir(), ref);
                if (transcript == null) transcript = "";
                String cloneLang = lang != null ? lang : detectLang(transcript);
                float[] pcm = Wav.readMono(refFile);
                String newName = in.getStringExtra("newvoice");
                if (newName == null || newName.isEmpty()) newName = "myclone";
                newName = Voices.safeName(newName);
                long c0 = SystemClock.uptimeMillis();
                Object[] res = sp.clone(act, pcm, Speaker.SAMPLE_RATE, transcript, cloneLang, newName);
                File mtv = (File) res[0];
                int warnings = (Integer) res[1];
                Log.i(TAG, String.format("cloned voice=%s from=%s (%.2fs @%dHz) in %d ms mtv=%d bytes warnings=0x%x",
                        mtv.getName(), refFile.getName(), pcm.length / (float) Speaker.SAMPLE_RATE,
                        Speaker.SAMPLE_RATE, SystemClock.uptimeMillis() - c0, mtv.length(), warnings));
                Voices.Voice nv = new Voices.Voice();
                nv.name = newName;
                nv.lang = cloneLang;
                nv.transcript = transcript;
                nv.builtin = false;
                nv.file = mtv;
                Voices.saveMeta(act, nv);
                voiceName = newName;
                if (lang == null) lang = cloneLang;
            }

            Voices.Voice v = Voices.byName(act, voiceName != null ? voiceName : "mei");
            if (v == null) { Log.e(TAG, "unknown voice: " + voiceName); return; }
            if (lang == null || lang.isEmpty()) lang = v.lang;
            long v0 = SystemClock.uptimeMillis();
            if (v.builtin) sp.useStockVoice(act, v.name + ".mtv", v.transcript, v.lang);
            else sp.useVoiceFile(v.file, v.transcript, v.lang);
            Log.i(TAG, String.format("voice_open_ms=%d voice=%s", SystemClock.uptimeMillis() - v0, v.name));

            Speaker.Synth s = sp.synthesize(text, lang, true, false);
            if (s == null) { Log.e(TAG, "synth failed: " + sp.lastError()); return; }
            long synthMs = SystemClock.uptimeMillis() - v0;
            float secs = s.audio.length / (float) Speaker.SAMPLE_RATE;
            wavPath = writeWav(act, s.audio, extDir);
            Log.i(TAG, String.format("voice=%s lang=%s samples=%d (%.2fs audio) first_chunk_ms=%.0f ms synth_call=%d ms RTF=%.3f wav=%s",
                    v.name + ".mtv", lang, s.audio.length, secs, s.firstChunkMs, synthMs, synthMs / (secs * 1000f), wavPath));

            if (in.getBooleanExtra("play", false)) {
                play(s.audio);
            }
        } catch (Throwable e) {
            Log.e(TAG, "failed: " + e, e);
        } finally {
            act.runOnUiThread(act::finish);
        }
    }

    static String detectLang(String transcript) {
        if (transcript == null) return "zh";
        for (int i = 0; i < transcript.length(); i++) {
            char c = transcript.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return "zh";
        }
        return "en";
    }

    private static String writeWav(Context ctx, float[] pcm, File extDir) {
        File out = new File(extDir, "out.wav");
        try {
            Wav.write(out, pcm, Speaker.SAMPLE_RATE);
            return out.getAbsolutePath();
        } catch (Exception e) {
            Log.w(TAG, "external write failed (" + e.getMessage() + "), using internal storage");
            File inner = new File(ctx.getFilesDir(), "out.wav");
            try {
                Wav.write(inner, pcm, Speaker.SAMPLE_RATE);
                return inner.getAbsolutePath();
            } catch (Exception e2) {
                Log.e(TAG, "write failed: " + e2.getMessage());
                return "";
            }
        }
    }

    private static void play(float[] pcm) {
        short[] p16 = new short[pcm.length];
        for (int i = 0; i < p16.length; i++) p16[i] = (short) (pcm[i] * 32767f);
        AudioTrack tr = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(Speaker.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(8192)
                .setTransferMode(AudioTrack.MODE_STREAM).build();
        if (tr.getState() != AudioTrack.STATE_INITIALIZED) { tr.release(); return; }
        try {
            tr.play();
            int off = 0;
            while (off < p16.length) {
                int w = tr.write(p16, off, Math.min(1200, p16.length - off), AudioTrack.WRITE_BLOCKING);
                if (w <= 0) break;
                off += w;
            }
            while (tr.getPlaybackHeadPosition() < off) Thread.sleep(30);
        } catch (Exception e) {
            Log.e(TAG, "play failed", e);
        } finally {
            try { tr.stop(); } catch (Exception ignored) { }
            tr.release();
        }
    }
}
