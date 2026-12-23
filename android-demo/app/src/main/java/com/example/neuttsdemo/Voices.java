package com.example.neuttsdemo;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/** The stock voices that come with the model (assets/voices.json + *.mtv) and the ones cloned on the phone. */
public class Voices {

    public static class Voice {
        public String name;        // file base name, e.g. "mei"
        public String lang;        // ISO 639-1
        public String transcript;  // every word of the reference clip
        public boolean builtin;
        public File file;          // set for cloned voices

        public String key() { return (builtin ? "s:" : "c:") + name; }
        public String display() { return name + " · " + langName(lang) + (builtin ? "" : " · 克隆"); }
    }

    public static String langName(String code) {
        if (code == null) return "";
        switch (code) {
            case "zh": return "中文";
            case "en": return "英语";
            case "de": return "德语";
            case "es": return "西语";
            case "fr": return "法语";
            case "it": return "意语";
            case "ja": return "日语";
            case "ko": return "韩语";
            case "pt": return "葡语";
            default: return code;
        }
    }

    static int langOrder(String code) {
        String[] order = {"zh", "en", "ja", "ko", "de", "fr", "es", "it", "pt"};
        for (int i = 0; i < order.length; i++) if (order[i].equals(code)) return i;
        return 50;
    }

    private static List<Voice> cachedBuiltin;

    /** Parsed once from assets/voices.json. */
    public static synchronized List<Voice> builtin(Context c) {
        if (cachedBuiltin != null) return cachedBuiltin;
        List<Voice> out = new ArrayList<>();
        try {
            AssetManager am = c.getAssets();
            InputStream in = am.open("voices.json");
            StringBuilder sb = new StringBuilder();
            BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
            r.close();
            JSONObject o = new JSONObject(sb.toString());
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject v = o.getJSONObject(k);
                Voice vo = new Voice();
                vo.name = k;
                vo.lang = v.optString("language", "en");
                vo.transcript = v.optString("transcript", "");
                vo.builtin = true;
                out.add(vo);
            }
        } catch (Exception ignored) { }
        Collections.sort(out, (a, b) -> {
            int d = langOrder(a.lang) - langOrder(b.lang);
            return d != 0 ? d : a.name.compareTo(b.name);
        });
        cachedBuiltin = out;
        return out;
    }

    /** All .mtv files the user created, newest first. Metadata (language, transcript) is in shared prefs. */
    public static List<Voice> cloned(Context c) {
        List<Voice> out = new ArrayList<>();
        File dir = new File(c.getFilesDir(), "voices");
        File[] files = dir.listFiles();
        if (files == null) return out;
        SharedPreferences p = c.getSharedPreferences("voices", Context.MODE_PRIVATE);
        for (File f : files) {
            if (!f.getName().endsWith(".mtv")) continue;
            String name = f.getName().substring(0, f.getName().length() - 4);
            String meta = p.getString(name, null);
            Voice v = new Voice();
            v.name = name;
            v.builtin = false;
            v.file = f;
            if (meta != null) {
                int nl = meta.indexOf('\n');
                v.lang = nl < 0 ? meta : meta.substring(0, nl);
                v.transcript = nl < 0 ? "" : meta.substring(nl + 1);
            } else {
                v.lang = "zh";
                v.transcript = "";
            }
            out.add(v);
        }
        Collections.sort(out, (a, b) -> Long.compare(b.file.lastModified(), a.file.lastModified()));
        return out;
    }

    public static void saveMeta(Context c, Voice v) {
        c.getSharedPreferences("voices", Context.MODE_PRIVATE).edit()
         .putString(v.name, v.lang + "\n" + v.transcript).apply();
    }

    public static void deleteMeta(Context c, String name) {
        c.getSharedPreferences("voices", Context.MODE_PRIVATE).edit().remove(name).apply();
    }

    /** Looks a voice up by base name: cloned first, then stock. */
    public static Voice byName(Context c, String name) {
        if (name == null) return null;
        String base = new File(name).getName();
        if (base.endsWith(".mtv")) base = base.substring(0, base.length() - 4);
        for (Voice v : cloned(c)) if (v.name.equals(base)) return v;
        for (Voice v : builtin(c)) if (v.name.equals(base)) return v;
        return null;
    }

    /** A name that is safe as a file name: letters, digits and CJK kept, everything else becomes '_'. */
    public static String safeName(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (Character.isLetterOrDigit(ch)) sb.append(ch);
            else if (ch == ' ' || ch == '-' || ch == '_') sb.append('_');
            if (sb.length() >= 24) break;
        }
        return sb.toString();
    }
}
