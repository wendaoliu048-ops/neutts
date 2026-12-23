package com.example.neuttsdemo;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Java wrapper over libneutts (prefab module inside neutts.aar) through libspeaker.so.
 * One instance owns one model; create voices on it and speak through them.
 */
public class Speaker implements AutoCloseable {
    static { System.loadLibrary("speaker"); }

    /** Needed only to clone a voice (make a new .mtv from a recording). */
    public static final String ENCODER = "neutts-voice-encoder-q8_0.gguf";
    public static final int SAMPLE_RATE = 24000;

    private native boolean nativeOpenModel(String folder);
    private native boolean nativeOpenVoice(String mtvPath, String transcript, String lang);
    private native int nativeCreateVoice(String encoderPath, float[] samples, int sampleRate,
                                         String transcript, String lang, String outPath);
    private native void nativeClose();
    private native float[] nativeSynth(byte[] text, String lang, boolean stream, boolean words);
    private native void nativeStop();
    private native String nativeWordDump();
    private native double nativeFirstChunkMs();
    private native String nativeVersion();
    private native String nativeLastError();
    private native boolean nativeSupportsLanguage(String lang);

    /** One synthesis call: audio, timing and (optionally) word timings. */
    public static final class Synth {
        public float[] audio;
        public double firstChunkMs;
        public final List<String> words = new ArrayList<>();
        public final List<double[]> spans = new ArrayList<>(); // {start_s, end_s}
        public boolean stopped;
        public boolean cutShort;
    }

    private final File dir;
    private boolean modelOpen = false;
    private String voiceName = null;

    /** Copies the model assets into filesDir (once) and opens the model. */
    public Speaker(Context context) throws Exception {
        dir = context.getFilesDir();
        for (String name : new String[]{"neutts-backbone-q8_0.gguf", "neutts-decoder-q8_0.gguf",
                                        "neutts-data"}) {
            copy(context, name);
        }
        modelOpen = nativeOpenModel(dir.getAbsolutePath());
        if (!modelOpen) throw new IllegalStateException("neutts_model_open failed: " + nativeLastError());
    }

    public String version() { return nativeVersion(); }
    public String lastError() { return nativeLastError(); }
    public boolean supports(String lang) { return nativeSupportsLanguage(lang); }
    public String voiceName() { return voiceName; }
    public File dir() { return dir; }

    /** Uses a stock voice shipped in assets (wei/mei/hao/amelia) or one made earlier by clone(). */
    public void useStockVoice(Context context, String mtv, String transcript, String lang) throws Exception {
        copy(context, mtv);
        if (!nativeOpenVoice(new File(dir, mtv).getAbsolutePath(), transcript, lang)) {
            throw new IllegalStateException("neutts_voice_open failed: " + nativeLastError());
        }
        voiceName = mtv;
    }

    /** Uses a .mtv that already exists in filesDir (e.g. the output of clone()). */
    public void useVoiceFile(File mtv, String transcript, String lang) {
        if (!nativeOpenVoice(mtv.getAbsolutePath(), transcript, lang)) {
            throw new IllegalStateException("neutts_voice_open failed: " + nativeLastError());
        }
        voiceName = mtv.getName();
    }

    /**
     * Clones a voice from a recording: mono float samples, 8 kHz..192 kHz. 5-8 s of speech sounds most like the
     * speaker (up to 20 s; under 3 s warns SHORT). Writes <name>.mtv into filesDir and makes it the active voice.
     * @return {File mtv, Integer warningsBitmask}
     */
    public Object[] clone(Context context, float[] samples, int sampleRate, String transcript,
                          String lang, String name) throws Exception {
        copy(context, ENCODER);
        File vdir = new File(dir, "voices");
        vdir.mkdirs();
        File out = new File(vdir, name + ".mtv");
        int warnings = nativeCreateVoice(new File(dir, ENCODER).getAbsolutePath(), samples, sampleRate,
                                         transcript, lang, out.getAbsolutePath());
        if (warnings < 0) throw new IllegalStateException("neutts_voice_create failed: " + nativeLastError());
        useVoiceFile(out, transcript, lang);
        return new Object[]{out, warnings};
    }

    /** Synthesizes 24 kHz mono samples. Returns null on failure; see {@link #lastError()}. */
    public Synth synthesize(String text, String lang, boolean stream, boolean collectWords) {
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        float[] audio = nativeSynth(utf8, lang, stream, collectWords);
        if (audio == null) return null;
        Synth s = new Synth();
        s.audio = audio;
        s.firstChunkMs = nativeFirstChunkMs();
        if (collectWords) {
            String dump = nativeWordDump();
            if (dump != null) {
                for (String line : dump.split("\n")) {
                    if (line.isEmpty()) continue;
                    int t1 = line.indexOf('\t');
                    int t2 = line.indexOf('\t', t1 + 1);
                    if (t1 <= 0 || t2 <= 0) continue;
                    try {
                        double st = Double.parseDouble(line.substring(0, t1));
                        double en = Double.parseDouble(line.substring(t1 + 1, t2));
                        s.words.add(line.substring(t2 + 1));
                        s.spans.add(new double[]{st, en});
                    } catch (NumberFormatException ignored) { }
                }
            }
        }
        return s;
    }

    /** Convenience: plain synthesis, no word timings. */
    public float[] synth(String text, String lang, boolean stream) {
        Synth s = synthesize(text, lang, stream, false);
        return s == null ? null : s.audio;
    }

    /** Asks a running synthesis to stop early (the stream callback returns 0). */
    public void stop() { nativeStop(); }

    /** Wall time (ms) until audio availability: first chunk when streaming, whole call otherwise. */
    public double lastSynthesisMs() { return nativeFirstChunkMs(); }

    @Override
    public void close() {
        if (modelOpen) {
            nativeClose();
            modelOpen = false;
        }
    }

    private static void copy(Context context, String name) throws Exception {
        String[] inside = context.getAssets().list(name);
        File file = new File(context.getFilesDir(), name);
        if (inside != null && inside.length > 0) {
            for (String child : inside) copy(context, name + "/" + child);
            return;
        }
        if (file.exists() && file.length() > 0) return;
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        try (InputStream in = context.getAssets().open(name);
             OutputStream out = new FileOutputStream(file)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }
}
