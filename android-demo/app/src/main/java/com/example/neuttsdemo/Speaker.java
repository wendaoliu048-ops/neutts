package com.example.neuttsdemo;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** Thin Java wrapper over libneutts (the AAR's prefab module) through libspeaker.so. */
public class Speaker implements AutoCloseable {
    static { System.loadLibrary("speaker"); }

    private native boolean nativeOpen(String folder, String mtv, String transcript, String lang);
    private native void nativeClose();
    private native float[] nativeSynth(byte[] text, String lang, boolean stream);
    private native double nativeFirstChunkMs();
    private native String nativeVersion();
    private native String nativeLastError();
    private native boolean nativeSupportsLanguage(String lang);

    private boolean opened = false;

    /**
     * Copies assets/<name> recursively into filesDir and opens the model.
     * files that must exist in assets: neutts-backbone-q8_0.gguf, neutts-decoder-q8_0.gguf,
     * <mtv>, neutts-data/ (the text front-end data built with the AAR).
     */
    public Speaker(Context context, String mtv, String transcript, String lang) throws Exception {
        for (String name : new String[]{"neutts-backbone-q8_0.gguf", "neutts-decoder-q8_0.gguf",
                                        mtv, "neutts-data"}) {
            copy(context, name);
        }
        opened = nativeOpen(context.getFilesDir().getAbsolutePath(), mtv, transcript, lang);
        if (!opened) {
            throw new IllegalStateException("neutts_model_open/voice_open failed: " + nativeLastError());
        }
    }

    public String version() { return nativeVersion(); }
    public String lastError() { return nativeLastError(); }
    public boolean supports(String lang) { return nativeSupportsLanguage(lang); }

    /** Returns 24 kHz mono float samples, or null on failure. */
    public float[] synth(String text, String lang, boolean stream) {
        return nativeSynth(text.getBytes(java.nio.charset.StandardCharsets.UTF_8), lang, stream);
    }

    /** Wall time (ms) until audio availability: first chunk when streaming, whole call otherwise. */
    public double lastSynthesisMs() { return nativeFirstChunkMs(); }

    @Override
    public void close() {
        if (opened) {
            nativeClose();
            opened = false;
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
