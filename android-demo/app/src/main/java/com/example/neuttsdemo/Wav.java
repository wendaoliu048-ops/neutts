package com.example.neuttsdemo;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Minimal 16-bit mono WAV helpers. */
public class Wav {

    public static byte[] bytes(float[] pcm, int rate) {
        int n = pcm.length;
        ByteBuffer b = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes());
        b.putInt(36 + n * 2);
        b.put("WAVE".getBytes());
        b.put("fmt ".getBytes());
        b.putInt(16);
        b.putShort((short) 1);              // PCM
        b.putShort((short) 1);              // mono
        b.putInt(rate);
        b.putInt(rate * 2);
        b.putShort((short) 2);
        b.putShort((short) 16);
        b.put("data".getBytes());
        b.putInt(n * 2);
        for (int i = 0; i < n; i++) {
            float v = pcm[i];
            if (v > 1f) v = 1f;
            if (v < -1f) v = -1f;
            b.putShort((short) (v * 32767f));
        }
        return b.array();
    }

    public static void write(File f, float[] pcm, int rate) throws IOException {
        File parent = f.getParentFile();
        if (parent != null) parent.mkdirs();
        try (OutputStream os = new FileOutputStream(f)) {
            os.write(bytes(pcm, rate));
        }
    }

    /** Reads a 16-bit PCM WAV (mono or stereo) into mono floats in [-1, 1]. */
    public static float[] readMono(File f) throws IOException {
        byte[] all = new byte[(int) Math.min(Integer.MAX_VALUE, f.length())];
        int len = 0;
        try (InputStream in = new FileInputStream(f)) {
            int r;
            while (len < all.length && (r = in.read(all, len, all.length - len)) > 0) len += r;
        }
        ByteBuffer b = ByteBuffer.wrap(all, 0, len).order(ByteOrder.LITTLE_ENDIAN);
        if (len < 44 || b.get(0) != 'R' || b.get(1) != 'I' || b.get(2) != 'F' || b.get(3) != 'F') {
            throw new IOException("不是一个 WAV 文件");
        }
        int channels = 1;
        int pcmStart = -1;
        int pcmLen = 0;
        int p = 12;
        while (p + 8 <= len) {
            String tag = new String(all, p, 4, "US-ASCII");
            int size = b.getInt(p + 4);
            int body = p + 8;
            if (tag.equals("fmt ")) {
                channels = Math.max(1, b.getShort(body + 2) & 0xffff);
                if ((b.getShort(body) & 0xffff) != 1) throw new IOException("只支持未压缩 PCM WAV");
                if ((b.getShort(body + 14) & 0xffff) != 16) throw new IOException("只支持 16 位 WAV");
            } else if (tag.equals("data")) {
                pcmStart = body;
                pcmLen = Math.min(size, len - body);
                break;
            }
            p += 8 + size + (size & 1);
        }
        if (pcmStart < 0) throw new IOException("WAV 里没有 data 段");
        int frames = pcmLen / (2 * channels);
        float[] out = new float[frames];
        for (int i = 0; i < frames; i++) {
            short s = b.getShort(pcmStart + i * 2 * channels);
            out[i] = s / 32768f;
        }
        return out;
    }
}
