package com.example.neuttsdemo;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import android.util.Log;

/**
 * 小讯朗读 — on-device TTS demo over libneutts. No INTERNET permission: text, audio and cloned voices stay on the phone.
 * Scripted runs (adb) are handled by {@link Cli} when the intent carries an extra "text".
 */
public class MainActivity extends Activity {

    // ---- palette ---------------------------------------------------------------------------------
    static final int BG = 0xFF0F1419;
    static final int CARD = 0xFF18202A;
    static final int CARD2 = 0xFF243040;
    static final int ACCENT = 0xFF5AA9FF;
    static final int TEXT = 0xFFE9EEF3;
    static final int TEXT2 = 0xFFB4C0CC;
    static final int DIM = 0xFF7C8A99;
    static final int WARN = 0xFFE3B341;
    static final int OK = 0xFF57D39B;

    private static final int REQ_MIC = 7;
    private static final String TAG = "neuttsdemo";

    private SharedPreferences prefs;
    private ExecutorService worker;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Speaker speaker;

    // ---- state -----------------------------------------------------------------------------------
    private List<Voices.Voice> voices = new ArrayList<>();
    private Voices.Voice current;
    private String tab = null;
    private volatile boolean busy = false;
    private volatile boolean speaking = false;
    private volatile boolean stopRequested = false;
    private volatile boolean recording = false;
    private volatile float recLevel = 0f;
    private long recStart = 0;
    private int recSeconds = 6;
    private float[] recorded = null;
    private float[] lastAudio = null;
    private AudioTrack curTrack = null;

    // ---- views -----------------------------------------------------------------------------------
    private TextView status, highlight, partLabel, recInfo;
    private LinearLayout hlCard;
    private ProgressBar busyBar, levelBar;
    private LinearLayout langRow, voiceChips, clonedList, durationRow;
    private EditText input, transcriptInput, nameInput;
    private TextView speakBtn, stopBtn, saveBtn, recordBtn, playRecBtn, cloneBtn;

    // ---- lifecycle -------------------------------------------------------------------------------
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        prefs = getSharedPreferences("app", MODE_PRIVATE);
        if (getIntent() != null && getIntent().hasExtra("text")) {
            final android.content.Intent in = getIntent();
            new Thread(() -> Cli.run(MainActivity.this, in), "neutts-cli").start();
            return;
        }
        View rootView = buildUi();
        setContentView(rootView);
        // targetSdk 35 draws edge-to-edge: keep content clear of the status bar, cutout and gesture bar
        if (Build.VERSION.SDK_INT >= 30) {
            rootView.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets sb = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
                v.setPadding(0, sb.top, 0, sb.bottom);
                return insets;
            });
        } else {
            rootView.setFitsSystemWindows(true);
        }
        worker = Executors.newSingleThreadExecutor();
        loadModel();
    }

    @Override
    protected void onDestroy() {
        recording = false;
        stopRequested = true;
        if (speaker != null) {
            speaker.stop();
            speaker.close();
            speaker = null;
        }
        if (worker != null) worker.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_MIC) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startRecording();
            } else {
                setStatus("没有麦克风权限。到「系统设置 → 应用 → 小讯朗读 → 权限」里打开后再试。");
            }
        }
    }

    // ---- small view helpers ----------------------------------------------------------------------
    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    private GradientDrawable round(int color, float radiusDp, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(radiusDp));
        g.setColor(color);
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    private TextView label(String text, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(dp(2), 1f);
        return t;
    }

    private LinearLayout.LayoutParams gap(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private LinearLayout cardBox() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(14), dp(14), dp(14), dp(14));
        l.setBackground(round(CARD, 16, 0));
        return l;
    }

    private TextView sectionTitle(String s) {
        TextView t = label(s, 13, ACCENT, true);
        t.setLetterSpacing(0.06f);
        return t;
    }

    private TextView chip(String text, boolean on, Runnable click) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(14);
        t.setTextColor(on ? 0xFF0B1218 : TEXT2);
        t.setPadding(dp(14), dp(8), dp(14), dp(8));
        t.setBackground(round(on ? ACCENT : CARD2, 18, 0));
        t.setOnClickListener(v -> click.run());
        return t;
    }

    private LinearLayout.LayoutParams chipLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        return lp;
    }

    private TextView button(String text, boolean primary) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(primary ? 0xFF08131F : TEXT);
        t.setGravity(android.view.Gravity.CENTER);
        t.setPadding(dp(10), dp(13), dp(10), dp(13));
        t.setBackground(round(primary ? ACCENT : CARD2, 14, 0));
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    private EditText field(String hint, int lines) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextColor(TEXT);
        e.setHintTextColor(DIM);
        e.setTextSize(15);
        e.setBackground(round(CARD2, 12, 0));
        e.setPadding(dp(12), dp(12), dp(12), dp(12));
        e.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        e.setMinLines(lines);
        e.setMaxLines(lines + 3);
        e.setLineSpacing(dp(3), 1f);
        return e;
    }

    private HorizontalScrollView hscroll(LinearLayout row) {
        HorizontalScrollView h = new HorizontalScrollView(this);
        h.setHorizontalScrollBarEnabled(false);
        row.setPadding(0, 0, dp(16), 0);
        h.addView(row);
        return h;
    }

    private LinearLayout rowBox() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        return l;
    }

    // ---- UI --------------------------------------------------------------------------------------
    private View buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(18), dp(16), dp(40));
        sv.addView(root);

        // header
        root.addView(label("小讯朗读", 24, TEXT, true));
        TextView sub = label("NeuTTS · 全部在本机完成，不联网、不上传", 12, DIM, false);
        root.addView(sub, gap(4));

        // status card
        LinearLayout st = cardBox();
        status = label("正在准备模型…", 14, TEXT, false);
        st.addView(status);
        busyBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        busyBar.setIndeterminate(true);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(5));
        bp.topMargin = dp(12);
        st.addView(busyBar, bp);
        root.addView(st, gap(16));

        // voice
        root.addView(sectionTitle("① 选择音色"), gap(18));
        langRow = rowBox();
        root.addView(hscroll(langRow), gap(10));
        voiceChips = rowBox();
        root.addView(hscroll(voiceChips), gap(10));

        // text
        root.addView(sectionTitle("② 输入文字"), gap(20));
        input = field("输入要朗读的文字，可长可短（长文会自动分句接着读）", 3);
        root.addView(input, gap(10));
        LinearLayout presets = rowBox();
        addPreset(presets, "打个招呼", "你好，我是小讯。不用联网，也能把文字读出来。");
        addPreset(presets, "绕口令", "四是四，十是十，十四是十四，四十是四十，谁能说准四十、十四、四十四。");
        addPreset(presets, "数字与日期", "12 月 23 日气温 3 到 8 度，订单金额 128.50 元，约好下午 2 点 30 分见面。");
        addPreset(presets, "English", "It is part of the National Underground Railroad Network, founded in eighteen fifty.");
        addPreset(presets, "长段落", "冬天的傍晚，城里的灯一盏一盏亮起来。公交车沿着河走，玻璃上有一层薄薄的雾。有人低头看手机，有人提着刚买的菜，谁也没有说话。车到站了，门一开，冷风灌进来，几个人同时打了个哆嗦，又各自匆匆走进夜色里。");
        root.addView(hscroll(presets), gap(10));

        // actions
        LinearLayout actions = rowBox();
        speakBtn = button("开始朗读", true);
        LinearLayout.LayoutParams sp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        actions.addView(speakBtn, sp1);
        stopBtn = button("停止", false);
        LinearLayout.LayoutParams sp2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sp2.leftMargin = dp(10);
        actions.addView(stopBtn, sp2);
        root.addView(actions, gap(12));

        // highlight card (spoken words)
        hlCard = cardBox();
        partLabel = label("", 11, DIM, false);
        hlCard.addView(partLabel);
        highlight = label("", 16, TEXT, false);
        highlight.setLineSpacing(dp(4), 1f);
        hlCard.addView(highlight, gap(6));
        highlight.setVisibility(View.GONE);
        partLabel.setVisibility(View.GONE);
        hlCard.setVisibility(View.GONE);
        root.addView(hlCard, gap(12));

        // save
        LinearLayout saveRow = rowBox();
        saveBtn = button("保存到「音乐/NeuTTS」", false);
        saveBtn.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        saveRow.addView(saveBtn);
        root.addView(saveRow, gap(10));

        // clone
        root.addView(sectionTitle("③ 克隆一个自己的音色"), gap(26));
        TextView hint = label("录 5～8 秒你正常说话的声音，把这段录音里说的每个字写在下面，模型就能用你的声音朗读。录音只保存在本机。", 12, TEXT2, false);
        hint.setLineSpacing(dp(3), 1f);
        root.addView(hint, gap(10));

        transcriptInput = field("录音里说的原话（逐字写下，越多越准）", 2);
        root.addView(transcriptInput, gap(10));
        transcriptInput.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable s) { refreshUi(); }
        });

        nameInput = field("音色名字，例如 我的声音", 1);
        nameInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        nameInput.setSingleLine(true);
        root.addView(nameInput, gap(10));

        LinearLayout recRow = rowBox();
        recordBtn = button("开始录音", true);
        recRow.addView(recordBtn);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p2.leftMargin = dp(10);
        playRecBtn = button("试听录音", false);
        recRow.addView(playRecBtn, p2);
        root.addView(recRow, gap(10));

        durationRow = rowBox();
        root.addView(hscroll(durationRow), gap(10));
        rebuildDuration();

        levelBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        levelBar.setMax(100);
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(6));
        lp3.topMargin = dp(8);
        root.addView(levelBar, lp3);
        levelBar.setVisibility(View.GONE);

        recInfo = label("还没有录音", 12, DIM, false);
        root.addView(recInfo, gap(6));

        cloneBtn = button("生成音色", true);
        root.addView(cloneBtn, gap(12));

        // my voices
        root.addView(sectionTitle("④ 我的音色"), gap(26));
        clonedList = new LinearLayout(this);
        clonedList.setOrientation(LinearLayout.VERTICAL);
        root.addView(clonedList, gap(10));

        // wiring
        speakBtn.setOnClickListener(v -> speak());
        stopBtn.setOnClickListener(v -> stopSpeaking());
        saveBtn.setOnClickListener(v -> saveWav());
        recordBtn.setOnClickListener(v -> {
            if (recording) recording = false;
            else askAndRecord();
        });
        playRecBtn.setOnClickListener(v -> playRecording());
        cloneBtn.setOnClickListener(v -> cloneVoice());

        refreshUi();
        ui.postDelayed(this::restoreSettings, 50);
        return sv;
    }

    private void addPreset(LinearLayout row, String label, final String text) {
        TextView c = chip(label, false, () -> {
            input.setText(text);
            input.setSelection(input.getText().length());
        });
        row.addView(c, chipLp());
    }

    private void restoreSettings() {
        String t = prefs.getString("text", null);
        if (t != null && input.getText().length() == 0) input.setText(t);
    }

    private void rebuildDuration() {
        durationRow.removeAllViews();
        durationRow.addView(chip("录音长度", false, () -> { }), chipLp());
        for (int sec : new int[]{5, 6, 8}) {
            final int s = sec;
            TextView c = chip(sec + " 秒", sec == recSeconds, () -> {
                if (recording) return;
                recSeconds = s;
                rebuildDuration();
            });
            durationRow.addView(c, chipLp());
        }
    }

    // ---- model / voices --------------------------------------------------------------------------
    private void loadModel() {
        setStatus("正在准备模型（第一次启动要复制约 180 MB，稍等几秒）…");
        busy = true;
        refreshUi();
        worker.execute(() -> {
            try {
                final Speaker s = new Speaker(MainActivity.this);
                speaker = s;
                ui.post(() -> {
                    String lastKey = prefs.getString("voice", "s:mei");
                    voices = allVoices();
                    Voices.Voice pick = null;
                    for (Voices.Voice v : voices) if (v.key().equals(lastKey)) pick = v;
                    if (pick == null) for (Voices.Voice v : voices) if (v.name.equals("mei")) pick = v;
                    if (pick == null && !voices.isEmpty()) pick = voices.get(0);
                    busy = false;
                    if (pick != null) selectVoice(pick);
                    else setStatus("没有可用的音色");
                    refreshUi();
                });
            } catch (final Throwable e) {
                ui.post(() -> {
                    busy = false;
                    setStatus("模型加载失败：" + e.getMessage());
                    refreshUi();
                });
            }
        });
    }

    private List<Voices.Voice> allVoices() {
        List<Voices.Voice> all = new ArrayList<>();
        for (Voices.Voice v : Voices.builtin(this)) {
            if (speaker == null || speaker.supports(v.lang)) all.add(v);
        }
        all.addAll(Voices.cloned(this));
        return all;
    }

    private void selectVoice(final Voices.Voice v) {
        current = v;
        tab = v.builtin ? v.lang : "clone";
        prefs.edit().putString("voice", v.key()).apply();
        rebuildTabs();
        rebuildClonedList();
        setStatus("正在打开音色 " + v.display() + " …");
        busy = true;
        refreshUi();
        worker.execute(() -> {
            try {
                if (v.builtin) speaker.useStockVoice(MainActivity.this, v.name + ".mtv", v.transcript, v.lang);
                else speaker.useVoiceFile(v.file, v.transcript, v.lang);
                ui.post(() -> {
                    busy = false;
                    setStatus("就绪 · 音色 " + v.name + "（" + Voices.langName(v.lang) + "）");
                    refreshUi();
                });
            } catch (final Throwable e) {
                ui.post(() -> {
                    busy = false;
                    setStatus("这个音色打不开：" + e.getMessage());
                    refreshUi();
                });
            }
        });
    }

    private void rebuildTabs() {
        langRow.removeAllViews();
        LinkedHashSet<String> langs = new LinkedHashSet<>();
        boolean hasClones = false;
        for (Voices.Voice v : voices) {
            if (v.builtin) langs.add(v.lang);
            else hasClones = true;
        }
        List<String> tabs = new ArrayList<>(langs);
        if (hasClones) tabs.add("clone");
        if (tab == null || !tabs.contains(tab)) tab = tabs.isEmpty() ? null : tabs.get(0);
        for (final String t : tabs) {
            boolean on = t.equals(tab);
            String name = "clone".equals(t) ? "克隆音色" : Voices.langName(t);
            langRow.addView(chip(name, on, () -> {
                tab = t;
                rebuildTabs();
            }), chipLp());
        }
        voiceChips.removeAllViews();
        for (final Voices.Voice v : voices) {
            boolean match = "clone".equals(tab) ? !v.builtin : (v.builtin && v.lang.equals(tab));
            if (!match) continue;
            voiceChips.addView(chip(v.name, v == current, () -> selectVoice(v)), chipLp());
        }
        if (voiceChips.getChildCount() == 0) {
            voiceChips.addView(label("这个语言还没有音色", 12, DIM, false));
        }
    }

    private void rebuildClonedList() {
        clonedList.removeAllViews();
        List<Voices.Voice> clones = Voices.cloned(this);
        if (clones.isEmpty()) {
            TextView t = label("还没有自己的音色。录一段音，就在上面第 ③ 步。", 12, DIM, false);
            clonedList.addView(t);
            return;
        }
        for (final Voices.Voice v : clones) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(dp(12), dp(10), dp(8), dp(10));
            row.setBackground(round(CARD, 12, 0));
            LinearLayout left = new LinearLayout(this);
            left.setOrientation(LinearLayout.VERTICAL);
            TextView name = label(v.name, 15, v == current ? ACCENT : TEXT, true);
            long kb = v.file == null ? 0 : v.file.length() / 1024;
            String date = v.file == null ? "" : new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(v.file.lastModified()));
            TextView meta = label(Voices.langName(v.lang) + " · " + kb + " KB · " + date, 11, DIM, false);
            left.addView(name);
            left.addView(meta);
            row.addView(left, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView use = chip(v == current ? "使用中" : "用这个", v == current, () -> selectVoice(v));
            row.addView(use);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            dlp.leftMargin = dp(6);
            TextView del = chip("删除", false, () -> deleteVoice(v));
            row.addView(del, dlp);
            clonedList.addView(row, gap(8));
        }
    }

    private void deleteVoice(final Voices.Voice v) {
        if (v == current) {
            setStatus("当前正在用这个音色，先换一个再删。");
            return;
        }
        if (v.file != null && v.file.exists()) v.file.delete();
        Voices.deleteMeta(this, v.name);
        voices = allVoices();
        rebuildTabs();
        rebuildClonedList();
        setStatus("已删除音色 " + v.name);
    }

    // ---- status ----------------------------------------------------------------------------------
    private void setStatus(String s) { if (status != null) status.setText(s); }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private void refreshUi() {
        if (speakBtn == null) return;
        boolean ready = speaker != null;
        speakBtn.setEnabled(!busy && ready);
        speakBtn.setAlpha(!busy && ready ? 1f : 0.45f);
        speakBtn.setText(busy && speaking ? "正在朗读…" : (busy ? "请稍等…" : "开始朗读"));
        stopBtn.setVisibility(speaking ? View.VISIBLE : View.GONE);
        saveBtn.setEnabled(!busy && lastAudio != null && lastAudio.length > 0);
        saveBtn.setAlpha(saveBtn.isEnabled() ? 1f : 0.45f);
        busyBar.setVisibility(busy ? View.VISIBLE : View.GONE);
        recordBtn.setEnabled(!busy && !recording);
        recordBtn.setAlpha(recordBtn.isEnabled() ? 1f : 0.45f);
        recordBtn.setText(recording ? "停止录音" : (recorded == null ? "开始录音" : "重录"));
        levelBar.setVisibility(recording ? View.VISIBLE : View.GONE);
        levelBar.setProgress(Math.min(100, (int) (recLevel * 1500)));
        playRecBtn.setEnabled(recorded != null && !recording);
        playRecBtn.setAlpha(playRecBtn.isEnabled() ? 1f : 0.45f);
        boolean canClone = !busy && !recording && recorded != null
                && transcriptInput.getText().toString().trim().length() > 0;
        cloneBtn.setEnabled(canClone);
        cloneBtn.setAlpha(canClone ? 1f : 0.45f);
        if (!recording && recorded == null && recInfo != null) recInfo.setText("还没有录音");
    }

    // ---- speaking --------------------------------------------------------------------------------
    private void speak() {
        if (speaker == null) { toast("模型还在加载，请稍等"); return; }
        if (busy || speaking) { toast("正在朗读，先按停止"); return; }
        final String text = input.getText().toString().trim();
        if (text.isEmpty()) { toast("先输入要朗读的文字"); return; }
        if (current == null) { toast("先选一个音色"); return; }
        prefs.edit().putString("text", text).apply();
        try {
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(input.getWindowToken(), 0);
        } catch (Exception ignored) { }
        final Voices.Voice v = current;
        final List<String> segs = splitSegments(text);
        busy = true;
        speaking = true;
        stopRequested = false;
        lastAudio = null;
        setStatus("正在合成…");
        hlCard.setVisibility(View.VISIBLE);
        highlight.setVisibility(View.VISIBLE);
        partLabel.setVisibility(segs.size() > 1 ? View.VISIBLE : View.GONE);
        highlight.setText(text);
        refreshUi();
        worker.execute(() -> {
            float[] acc = new float[0];
            double firstMs = 0;
            long t0 = SystemClock.uptimeMillis();
            boolean ok = true;
            String err = null;
            int done = 0;
            for (int i = 0; i < segs.size() && !stopRequested; i++) {
                String seg = segs.get(i);
                Speaker.Synth s = speaker.synthesize(seg, v.lang, true, true);
                if (s == null) {
                    ok = false;
                    err = speaker.lastError();
                    break;
                }
                if (i == 0) firstMs = s.firstChunkMs;
                float[] merged = Arrays.copyOf(acc, acc.length + s.audio.length);
                System.arraycopy(s.audio, 0, merged, acc.length, s.audio.length);
                acc = merged;
                done++;
                playSegment(s, seg, i + 1, segs.size());
            }
            final long total = SystemClock.uptimeMillis() - t0;
            final float[] audio = acc;
            final int parts = done;
            final boolean okFinal = ok;
            final String errFinal = err;
            final boolean stoppedFinal = stopRequested;
            final double firstFinal = firstMs;
            ui.post(() -> {
                busy = false;
                speaking = false;
                stopRequested = false;
                if (audio.length > 0) lastAudio = audio;
                if (!okFinal) {
                    setStatus("合成失败：" + friendlyError(errFinal));
                } else if (audio.length == 0) {
                    setStatus("没有产生声音：" + friendlyError(speaker.lastError()));
                } else if (stoppedFinal) {
                    float secs = audio.length / (float) Speaker.SAMPLE_RATE;
                    setStatus(String.format(Locale.CHINA, "已停止（已合成 %.1f 秒语音，%d 句）", secs, parts));
                } else {
                    float secs = audio.length / (float) Speaker.SAMPLE_RATE;
                    String extra = parts > 1 ? ("，" + parts + " 句") : "";
                    setStatus(String.format(Locale.CHINA, "完成：%.1f 秒语音%s · 首声 %d 毫秒 · 共用 %d 毫秒",
                            secs, extra, (long) firstFinal, total));
                }
                refreshUi();
            });
        });
    }

    private void stopSpeaking() {
        stopRequested = true;
        if (speaker != null) speaker.stop();
        AudioTrack tr = curTrack;
        if (tr != null) {
            try { tr.pause(); tr.flush(); } catch (Exception ignored) { }
        }
    }

    private String friendlyError(String err) {
        if (err == null) return "未知错误";
        if (err.contains("nothing to say")) return "这个音色说不了这段文字的语言，换个音色，或改成它对应的语言。";
        if (err.contains("long")) return "这段话太长了，拆成几段试试。";
        return err;
    }

    /** Splits text at sentence ends so each synthesis call stays well under the 30 s limit. */
    static List<String> splitSegments(String text) {
        List<String> rough = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            cur.append(c);
            boolean end = c == '。' || c == '！' || c == '？' || c == '\n' || c == '；'
                    || c == '!' || c == '?' || c == ';';
            if (c == '.') {
                boolean digitNext = i + 1 < text.length() && Character.isDigit(text.charAt(i + 1));
                end = !digitNext;
            }
            if (end) {
                rough.add(cur.toString());
                cur.setLength(0);
            }
        }
        if (cur.toString().trim().length() > 0) rough.add(cur.toString());

        List<String> merged = new ArrayList<>();
        for (String s : rough) {
            String t = s.trim();
            if (t.isEmpty()) continue;
            if (t.length() < 4 && !merged.isEmpty()) {
                merged.set(merged.size() - 1, merged.get(merged.size() - 1) + t);
            } else {
                merged.add(t);
            }
        }
        List<String> out = new ArrayList<>();
        for (String s : merged) {
            String rest = s;
            while (rest.length() > 110) {
                int cut = 110;
                for (int i = 109; i > 50; i--) {
                    char c = rest.charAt(i);
                    if (c == '，' || c == ',' || c == '、' || c == ' ' || c == '：' || c == ':') {
                        cut = i + 1;
                        break;
                    }
                }
                out.add(rest.substring(0, cut).trim());
                rest = rest.substring(cut).trim();
            }
            if (!rest.isEmpty()) out.add(rest);
        }
        return out;
    }

    /** Plays one segment on a static AudioTrack, highlighting the word being spoken. Blocks until done. */
    private void playSegment(Speaker.Synth s, String segText, int part, int total) {
        int n = s.audio.length;
        if (n == 0) return;
        short[] pcm = new short[n];
        for (int i = 0; i < n; i++) {
            int v = (int) (s.audio[i] * 32767f);
            pcm[i] = (short) Math.max(-32768, Math.min(32767, v));
        }
        AudioTrack tr;
        try {
            int bufBytes = Math.max(Speaker.SAMPLE_RATE / 5 * 2, 8192);
            tr = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(Speaker.SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(bufBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM).build();
        } catch (Throwable e) {
            Log.e(TAG, "track build failed", e);
            return;
        }
        if (tr.getState() != AudioTrack.STATE_INITIALIZED) {
            Log.e(TAG, "track not initialised state=" + tr.getState());
            tr.release();
            return;
        }
        curTrack = tr;

        // word offsets inside the segment text (for the highlight)
        int wc = s.words.size();
        int[] starts = new int[wc];
        int[] ends = new int[wc];
        int pos = 0;
        for (int i = 0; i < wc; i++) {
            starts[i] = -1;
            ends[i] = -1;
            String w = s.words.get(i);
            if (w == null || w.isEmpty()) continue;
            int at = segText.indexOf(w, pos);
            if (at < 0) continue;
            starts[i] = at;
            ends[i] = at + w.length();
            pos = ends[i];
        }

        int shown = -2;
        int written = 0;
        long t0 = SystemClock.uptimeMillis();
        try {
            tr.play();
            while (!stopRequested && written < n) {
                int chunk = Math.min(1200, n - written);
                int w = tr.write(pcm, written, chunk, AudioTrack.WRITE_BLOCKING);
                if (w <= 0) break;
                written += w;
                int head = tr.getPlaybackHeadPosition();
                int curWord = wordAt(head / (double) Speaker.SAMPLE_RATE, s.spans);
                if (curWord != shown) {
                    shown = curWord;
                    showHighlight(segText, starts, ends, curWord, part, total);
                }
            }
            // drain what is still in the audio pipeline
            while (!stopRequested && written > 0) {
                int head = tr.getPlaybackHeadPosition();
                if (head >= written) break;
                int curWord = wordAt(head / (double) Speaker.SAMPLE_RATE, s.spans);
                if (curWord != shown) {
                    shown = curWord;
                    showHighlight(segText, starts, ends, curWord, part, total);
                }
                try { Thread.sleep(20); } catch (InterruptedException e) { break; }
            }
            if (shown != -1 && !stopRequested) {
                showHighlight(segText, starts, ends, -1, part, total);
            }
        } catch (Throwable e) {
            Log.e(TAG, "playback failed written=" + written + "/" + n, e);
        } finally {
            try { tr.stop(); } catch (Exception ignored) { }
            tr.release();
            curTrack = null;
        }
        long wall = SystemClock.uptimeMillis() - t0;
        Log.i(TAG, "segment " + part + "/" + total + " samples=" + n + " written=" + written
                + " wall=" + wall + "ms stopped=" + stopRequested);
    }

    private static int wordAt(double t, java.util.List<double[]> spans) {
        for (int i = 0; i < spans.size(); i++) {
            if (t >= spans.get(i)[0] && t < spans.get(i)[1] + 0.04) return i;
        }
        return -1;
    }

    private void showHighlight(final String segText, final int[] starts, final int[] ends,
                               final int wordIdx, final int part, final int total) {
        ui.post(() -> {
            SpannableString ss = new SpannableString(segText);
            if (wordIdx >= 0 && wordIdx < starts.length && starts[wordIdx] >= 0) {
                int a = starts[wordIdx];
                int b = ends[wordIdx];
                ss.setSpan(new BackgroundColorSpan(ACCENT), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ss.setSpan(new ForegroundColorSpan(0xFF0B1218), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ss.setSpan(new StyleSpan(Typeface.BOLD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            highlight.setVisibility(View.VISIBLE);
            highlight.setText(ss);
            if (total > 1) {
                partLabel.setVisibility(View.VISIBLE);
                partLabel.setText("第 " + part + " / " + total + " 句");
            }
        });
    }

    // ---- saving ----------------------------------------------------------------------------------
    private void saveWav() {
        final float[] audio = lastAudio;
        if (audio == null || audio.length == 0) { toast("先朗读一段"); return; }
        busy = true;
        refreshUi();
        worker.execute(() -> {
            String msg;
            try {
                final String name = "neutts-" + new SimpleDateFormat("MMdd-HHmmss", Locale.US).format(new Date()) + ".wav";
                byte[] data = Wav.bytes(audio, Speaker.SAMPLE_RATE);
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                    cv.put(MediaStore.MediaColumns.MIME_TYPE, "audio/x-wav");
                    cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/NeuTTS");
                    Uri uri = getContentResolver().insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv);
                    if (uri == null) throw new java.io.IOException("系统没有给出保存位置");
                    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                        if (os == null) throw new java.io.IOException("无法写入");
                        os.write(data);
                    }
                    msg = "已保存到 音乐/NeuTTS/" + name;
                } else {
                    File dir = new File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "NeuTTS");
                    File f = new File(dir, name);
                    Wav.write(f, audio, Speaker.SAMPLE_RATE);
                    msg = "已保存到 " + f.getAbsolutePath();
                }
            } catch (final Throwable e) {
                msg = "保存失败：" + e.getMessage();
            }
            final String m = msg;
            ui.post(() -> {
                busy = false;
                refreshUi();
                setStatus(m);
                toast(m);
            });
        });
    }

    // ---- recording -------------------------------------------------------------------------------
    private void askAndRecord() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        startRecording();
    }

    private void startRecording() {
        if (recording) return;
        recorded = null;
        recording = true;
        recLevel = 0f;
        recStart = SystemClock.uptimeMillis();
        final int seconds = recSeconds;
        recInfo.setText("录音中… 请正常说一段话");
        refreshUi();
        ui.post(ticker);
        new Thread(() -> {
            int sr = Speaker.SAMPLE_RATE;
            int minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord ar = null;
            float[] pcm = new float[sr * seconds + sr];
            int count = 0;
            try {
                ar = new AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, Math.max(minBuf, sr));
                if (ar.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("麦克风打不开");
                ar.startRecording();
                short[] tmp = new short[1024];
                while (recording && count < pcm.length) {
                    int r = ar.read(tmp, 0, tmp.length);
                    if (r <= 0) continue;
                    double sum = 0;
                    for (int i = 0; i < r && count < pcm.length; i++) {
                        float f = tmp[i] / 32768f;
                        pcm[count++] = f;
                        sum += (double) f * f;
                    }
                    recLevel = (float) Math.sqrt(sum / Math.max(1, r));
                }
            } catch (final Throwable e) {
                ui.post(() -> {
                    recording = false;
                    recInfo.setText("录音失败：" + e.getMessage());
                    refreshUi();
                });
                if (ar != null) { try { ar.release(); } catch (Exception ignored) { } }
                return;
            }
            try { ar.stop(); } catch (Exception ignored) { }
            try { ar.release(); } catch (Exception ignored) { }
            final float[] out = Arrays.copyOf(pcm, count);
            final float secs = count / (float) sr;
            ui.post(() -> {
                recording = false;
                recorded = out;
                recLevel = 0f;
                recInfo.setText(String.format(Locale.CHINA,
                        "已录 %.1f 秒。点『试听录音』确认说的是你，然后填好上面的原话再点『生成音色』。", secs));
                refreshUi();
            });
        }, "neutts-rec").start();
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!recording) { refreshUi(); return; }
            float secs = (SystemClock.uptimeMillis() - recStart) / 1000f;
            recInfo.setText(String.format(Locale.CHINA, "录音中… %.1f / %d 秒", secs, recSeconds));
            refreshUi();
            ui.postDelayed(this, 100);
        }
    };

    private void playRecording() {
        final float[] pcm = recorded;
        if (pcm == null || pcm.length == 0) return;
        new Thread(() -> {
            short[] p16 = new short[pcm.length];
            for (int i = 0; i < p16.length; i++) p16[i] = (short) Math.max(-32768, Math.min(32767, (int) (pcm[i] * 32767f)));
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
                Log.e(TAG, "replay failed", e);
            } finally {
                try { tr.stop(); } catch (Exception ignored) { }
                tr.release();
            }
        }, "neutts-replay").start();
    }

    // ---- cloning ---------------------------------------------------------------------------------
    private void cloneVoice() {
        final float[] pcm = recorded;
        if (speaker == null || pcm == null || pcm.length == 0) { toast("先录一段音"); return; }
        final String transcript = transcriptInput.getText().toString().trim();
        if (transcript.isEmpty()) { toast("把录音里说的原话写下来"); return; }
        String nm = Voices.safeName(nameInput.getText().toString().trim());
        if (nm.isEmpty()) nm = "我的音色";
        for (Voices.Voice v : voices) if (!v.builtin && v.name.equals(nm)) nm = nm + "_" + (SystemClock.uptimeMillis() % 1000);
        final String name = nm;
        final String lang = detectLang(transcript);
        busy = true;
        setStatus("正在用你的录音生成音色（约 2 秒）…");
        refreshUi();
        worker.execute(() -> {
            long t0 = SystemClock.uptimeMillis();
            try {
                if (!speaker.supports(lang)) {
                    ui.post(() -> {
                        busy = false;
                        setStatus("当前模型不支持 " + Voices.langName(lang) + " 的合成");
                        refreshUi();
                    });
                    return;
                }
                Object[] res = speaker.clone(MainActivity.this, pcm, Speaker.SAMPLE_RATE, transcript, lang, name);
                File mtv = (File) res[0];
                int warnings = (Integer) res[1];
                Voices.Voice nv = new Voices.Voice();
                nv.name = name;
                nv.lang = lang;
                nv.transcript = transcript;
                nv.builtin = false;
                nv.file = mtv;
                Voices.saveMeta(MainActivity.this, nv);
                final long ms = SystemClock.uptimeMillis() - t0;
                ui.post(() -> {
                    busy = false;
                    voices = allVoices();
                    current = nv;
                    tab = "clone";
                    prefs.edit().putString("voice", nv.key()).apply();
                    rebuildTabs();
                    rebuildClonedList();
                    setStatus("音色『" + name + "』已保存（" + ms + " 毫秒）" + warningText(warnings) + "。现在用它的声音说一句：");
                    input.setText(sampleFor(lang));
                    refreshUi();
                    ui.postDelayed(this::speak, 350);
                });
            } catch (final Throwable e) {
                ui.post(() -> {
                    busy = false;
                    setStatus("生成音色失败：" + e.getMessage());
                    refreshUi();
                });
            }
        });
    }

    private String warningText(int w) {
        StringBuilder sb = new StringBuilder();
        if ((w & 1) != 0) sb.append("；录音少于 3 秒，听起来会不太像");
        if ((w & 2) != 0) sb.append("；录音超过 15 秒，以后朗读会慢一点");
        if ((w & 4) != 0) sb.append("；录音开头或结尾有杂音，建议前后各留一点安静再录");
        if ((w & 8) != 0) sb.append("；个别字的时长可能略偏");
        return sb.toString();
    }

    private String sampleFor(String lang) {
        switch (lang) {
            case "en": return "Hi, this is my own voice, running entirely on this phone.";
            case "de": return "Hallo, das ist meine eigene Stimme, ganz ohne Internet.";
            case "fr": return "Bonjour, ceci est ma propre voix, sans internet.";
            case "es": return "Hola, esta es mi propia voz, sin conexión.";
            case "it": return "Ciao, questa è la mia voce, senza connessione.";
            case "pt": return "Olá, esta é a minha própria voz, sem internet.";
            case "ja": return "こんにちは、これは私の声です。";
            case "ko": return "안녕하세요, 이것은 제 목소리입니다.";
            default: return "你好，这是我的声音，全部在手机里完成。";
        }
    }

    static String detectLang(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return "zh";
            if (c >= 0x3040 && c <= 0x30FF) return "ja";
            if (c >= 0xAC00 && c <= 0xD7AF) return "ko";
        }
        return "en";
    }
}
