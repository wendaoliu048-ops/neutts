package com.example.neuttsdemo;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.PlaybackParams;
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
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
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
    static final int ON_ACCENT = 0xFF08131F;
    static final int TEXT = 0xFFE9EEF3;
    static final int TEXT2 = 0xFFB4C0CC;
    static final int DIM = 0xFF8A98A8;
    static final int WARN = 0xFFE3B341;
    static final int OK = 0xFF57D39B;
    static final int DANGER_BG = 0xFF4A2B2F;
    static final int DANGER_FG = 0xFFFFC4C4;

    private static final int REQ_MIC = 7;
    private static final String TAG = "neuttsdemo";
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    private static final int MATCH = LinearLayout.LayoutParams.MATCH_PARENT;

    private static final String REC_IDLE = "还没有录音。点『开始录音』，正常说 5～8 秒；说出来再点一下停止。";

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
    private float speed = 1f;
    private boolean cloneOpen = false;
    private float[] recorded = null;
    private float[] lastAudio = null;
    private Uri lastSavedUri = null;
    private String pendingSpeak = null;
    private AudioTrack curTrack = null;

    // ---- views -----------------------------------------------------------------------------------
    private TextView status, highlight, partLabel, recInfo, voiceInfo, countLabel, cloneToggle;
    private View statusDot;
    private LinearLayout hlCard, speedRow, durationRow, clonedList, cloneBody, myVoicesBox;
    private FlowLayout langFlow, voiceFlow, presetFlow;
    private ProgressBar busyBar, levelBar;
    private EditText input, transcriptInput, nameInput;
    private TextView speakBtn, stopBtn, saveBtn, shareBtn, previewBtn, recordBtn, playRecBtn, cloneBtn;
    private TextView clearBtn, pasteBtn;
    private String recText = REC_IDLE;

    // ---- lifecycle -------------------------------------------------------------------------------
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        prefs = getSharedPreferences("app", MODE_PRIVATE);
        if (getIntent() != null && getIntent().hasExtra("text")) {
            final Intent in = getIntent();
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
    protected void onPause() {
        super.onPause();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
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
                setStatus("没有麦克风权限。到「系统设置 → 应用 → 小讯朗读 → 权限」里打开后再试。", WARN);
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

    private GradientDrawable dot(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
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
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private LinearLayout.LayoutParams sideLp(int rightDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, WRAP);
        lp.rightMargin = dp(rightDp);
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

    /** Soft highlight on press so every tappable thing feels tappable. */
    private TextView pressable(final TextView t) {
        t.setOnTouchListener((view, ev) -> {
            if (!view.isEnabled()) return false;
            int a = ev.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) view.setAlpha(0.6f);
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) view.setAlpha(1f);
            return false;
        });
        return t;
    }

    private TextView chip(String text, boolean on, Runnable click) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(14);
        t.setTextColor(on ? ON_ACCENT : TEXT2);
        t.setPadding(dp(14), dp(9), dp(14), dp(9));
        t.setBackground(round(on ? ACCENT : CARD2, 18, 0));
        t.setOnClickListener(v -> click.run());
        pressable(t);
        return t;
    }

    private ViewGroup.MarginLayoutParams chipFlowLp() {
        ViewGroup.MarginLayoutParams lp = new ViewGroup.MarginLayoutParams(WRAP, WRAP);
        lp.rightMargin = dp(8);
        lp.bottomMargin = dp(8);
        return lp;
    }

    private LinearLayout.LayoutParams chipRowLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, WRAP);
        lp.rightMargin = dp(8);
        return lp;
    }

    private TextView button(String text, int bg, int fg) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(fg);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(10), dp(14), dp(10), dp(14));
        t.setBackground(round(bg, 14, 0));
        t.setClickable(true);
        t.setFocusable(true);
        pressable(t);
        return t;
    }

    private TextView primaryButton(String text) { return button(text, ACCENT, ON_ACCENT); }

    private TextView secondaryButton(String text) { return button(text, CARD2, TEXT); }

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

    private LinearLayout rowBox() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    // ---- UI --------------------------------------------------------------------------------------
    private View buildUi() {
        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(BG);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(14), dp(16), dp(28));
        sv.addView(root);
        shell.addView(sv, new LinearLayout.LayoutParams(MATCH, 0, 1f));

        // header
        LinearLayout header = rowBox();
        header.addView(label("小讯朗读", 22, TEXT, true), new LinearLayout.LayoutParams(0, WRAP, 1f));
        TextView badge = label("完全离线", 11, OK, true);
        badge.setPadding(dp(9), dp(4), dp(9), dp(4));
        badge.setBackground(round(0x2257D39B, 20, 0));
        header.addView(badge);
        root.addView(header);
        root.addView(label("NeuTTS 本地合成 · 录音和声音只留在这台手机", 12, DIM, false), gap(4));

        // status card
        LinearLayout st = cardBox();
        LinearLayout stRow = rowBox();
        statusDot = new View(this);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(9), dp(9));
        dotLp.rightMargin = dp(10);
        statusDot.setBackground(dot(ACCENT));
        stRow.addView(statusDot, dotLp);
        status = label("正在准备模型…", 14, TEXT, false);
        stRow.addView(status, new LinearLayout.LayoutParams(0, WRAP, 1f));
        st.addView(stRow);
        busyBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        busyBar.setIndeterminate(true);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(MATCH, dp(5));
        bp.topMargin = dp(10);
        st.addView(busyBar, bp);
        root.addView(st, gap(14));

        // ① voice
        root.addView(sectionTitle("① 选择音色"), gap(14));
        langFlow = new FlowLayout(this);
        root.addView(langFlow, gap(8));
        voiceFlow = new FlowLayout(this);
        root.addView(voiceFlow, gap(0));
        LinearLayout vInfoRow = rowBox();
        voiceInfo = label("", 12, DIM, false);
        vInfoRow.addView(voiceInfo, new LinearLayout.LayoutParams(0, WRAP, 1f));
        previewBtn = chip("试听", false, () -> speakPreview());
        vInfoRow.addView(previewBtn);
        root.addView(vInfoRow, gap(2));

        // ② text
        root.addView(sectionTitle("② 输入文字"), gap(16));
        input = field("输入要朗读的文字，可长可短（长文会自动分句接着读）", 3);
        root.addView(input, gap(8));
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable s) { updateCount(); refreshUi(); }
        });
        LinearLayout metaRow = rowBox();
        countLabel = label("", 12, DIM, false);
        metaRow.addView(countLabel, new LinearLayout.LayoutParams(0, WRAP, 1f));
        pasteBtn = chip("粘贴", false, () -> pasteFromClipboard());
        LinearLayout.LayoutParams plp = chipRowLp();
        plp.leftMargin = dp(8);
        metaRow.addView(pasteBtn, plp);
        clearBtn = chip("清空", false, () -> input.setText(""));
        metaRow.addView(clearBtn, chipRowLp());
        root.addView(metaRow, gap(4));

        presetFlow = new FlowLayout(this);
        addPreset("打个招呼", "你好，我是小讯。不用联网，也能把文字读出来。");
        addPreset("绕口令", "四是四，十是十，十四是十四，四十是四十，谁能说准四十、十四、四十四。");
        addPreset("数字与日期", "12 月 23 日气温 3 到 8 度，订单金额 128.50 元，约好下午 2 点 30 分见面。");
        addPreset("English", "It is part of the National Underground Railroad Network, founded in eighteen fifty.");
        addPreset("长段落", "冬天的傍晚，城里的灯一盏一盏亮起来。公交车沿着河走，玻璃上有一层薄薄的雾。有人低头看手机，有人提着刚买的菜，谁也没有说话。车到站了，门一开，冷风灌进来，几个人同时打了个哆嗦，又各自匆匆走进夜色里。");
        root.addView(presetFlow, gap(4));

        // actions live in the pinned bottom bar (built at the end), so 开始朗读 never scrolls away
        speakBtn = primaryButton("开始朗读");
        stopBtn = button("停止", DANGER_BG, DANGER_FG);

        speedRow = rowBox();
        root.addView(speedRow, gap(4));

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
        saveBtn = secondaryButton("保存到音乐");
        saveRow.addView(saveBtn, new LinearLayout.LayoutParams(0, WRAP, 1f));
        shareBtn = secondaryButton("分享");
        LinearLayout.LayoutParams shlp = new LinearLayout.LayoutParams(WRAP, WRAP);
        shlp.leftMargin = dp(10);
        saveRow.addView(shareBtn, shlp);
        root.addView(saveRow, gap(10));

        // ③ clone (collapsible)
        final LinearLayout cloneHead = rowBox();
        TextView ct = sectionTitle("③ 克隆自己的音色");
        cloneHead.addView(ct, new LinearLayout.LayoutParams(0, WRAP, 1f));
        cloneToggle = chip("展开", false, () -> setCloneOpen(!cloneOpen));
        cloneHead.addView(cloneToggle);
        cloneHead.setOnClickListener(v -> setCloneOpen(!cloneOpen));
        root.addView(cloneHead, gap(22));

        cloneBody = new LinearLayout(this);
        cloneBody.setOrientation(LinearLayout.VERTICAL);
        TextView hint = label("对着手机正常说 5～8 秒，再把你说的每个字写在下面，模型就能用你的声音朗读。录音只留在本机。", 12, TEXT2, false);
        hint.setLineSpacing(dp(3), 1f);
        cloneBody.addView(hint);

        durationRow = rowBox();
        cloneBody.addView(durationRow, gap(10));

        LinearLayout recRow = rowBox();
        recordBtn = primaryButton("开始录音");
        recRow.addView(recordBtn, new LinearLayout.LayoutParams(0, WRAP, 1f));
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(WRAP, WRAP);
        p2.leftMargin = dp(10);
        playRecBtn = secondaryButton("听录音");
        recRow.addView(playRecBtn, p2);
        cloneBody.addView(recRow, gap(8));

        levelBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        levelBar.setMax(100);
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(MATCH, dp(6));
        lp3.topMargin = dp(8);
        cloneBody.addView(levelBar, lp3);
        levelBar.setVisibility(View.GONE);

        recInfo = label(recText, 12, DIM, false);
        cloneBody.addView(recInfo, gap(6));

        transcriptInput = field("你刚才说的原话（逐字写下，写得越准越像）", 2);
        cloneBody.addView(transcriptInput, gap(8));
        transcriptInput.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable s) { refreshUi(); }
        });

        nameInput = field("给这个音色起个名字，例如 我的声音", 1);
        nameInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        nameInput.setSingleLine(true);
        cloneBody.addView(nameInput, gap(8));

        cloneBtn = primaryButton("生成音色");
        cloneBody.addView(cloneBtn, gap(10));
        root.addView(cloneBody, gap(10));

        // ④ my voices
        myVoicesBox = new LinearLayout(this);
        myVoicesBox.setOrientation(LinearLayout.VERTICAL);
        myVoicesBox.addView(sectionTitle("④ 我的音色"));
        clonedList = new LinearLayout(this);
        clonedList.setOrientation(LinearLayout.VERTICAL);
        myVoicesBox.addView(clonedList, gap(10));
        root.addView(myVoicesBox, gap(22));

        // wiring
        speakBtn.setOnClickListener(v -> speak());
        stopBtn.setOnClickListener(v -> stopSpeaking());
        saveBtn.setOnClickListener(v -> {
            boolean hasAudio = lastAudio != null && lastAudio.length > 0;
            if (!hasAudio) { toast("先点「开始朗读」生成声音，再保存"); return; }
            saveWav();
        });
        shareBtn.setOnClickListener(v -> shareWav());
        recordBtn.setOnClickListener(v -> {
            if (recording) recording = false;
            else askAndRecord();
        });
        playRecBtn.setOnClickListener(v -> playRecording());
        cloneBtn.setOnClickListener(v -> cloneVoice());

        refreshUi();
        restoreSettings();

        // pinned bottom bar: the primary action and 停止 are always on screen, whatever the scroll position
        LinearLayout barWrap = new LinearLayout(this);
        barWrap.setOrientation(LinearLayout.VERTICAL);
        barWrap.setBackgroundColor(0xFF141B24);
        View divider = new View(this);
        divider.setBackgroundColor(0xFF243040);
        barWrap.addView(divider, new LinearLayout.LayoutParams(MATCH, dp(1)));
        LinearLayout bar = rowBox();
        bar.setPadding(dp(16), dp(10), dp(16), dp(10));
        barWrap.addView(bar, new LinearLayout.LayoutParams(MATCH, WRAP));
        bar.addView(speakBtn, new LinearLayout.LayoutParams(0, WRAP, 1f));
        LinearLayout.LayoutParams sp2 = new LinearLayout.LayoutParams(WRAP, WRAP);
        sp2.leftMargin = dp(10);
        bar.addView(stopBtn, sp2);
        shell.addView(barWrap, new LinearLayout.LayoutParams(MATCH, WRAP));
        return shell;
    }

    private void addPreset(String name, final String text) {
        TextView c = chip(name, false, () -> {
            input.setText(text);
            input.setSelection(input.getText().length());
        });
        presetFlow.addView(c, chipFlowLp());
    }

    private void restoreSettings() {
        String t = prefs.getString("text", null);
        if (t != null && input.getText().length() == 0) input.setText(t);
        speed = prefs.getFloat("speed", 1f);
        if (speed < 0.5f || speed > 2f) speed = 1f;
        recSeconds = prefs.getInt("recSec", 6);
        if (recSeconds != 5 && recSeconds != 6 && recSeconds != 8) recSeconds = 6;
        cloneOpen = prefs.getBoolean("cloneOpen", false);
        rebuildSpeed();
        rebuildDuration();
        applyCloneOpen();
        updateCount();
    }

    private void setCloneOpen(boolean open) {
        cloneOpen = open;
        prefs.edit().putBoolean("cloneOpen", open).apply();
        applyCloneOpen();
    }

    private void applyCloneOpen() {
        cloneBody.setVisibility(cloneOpen ? View.VISIBLE : View.GONE);
        cloneToggle.setText(cloneOpen ? "收起" : "展开");
        cloneToggle.setBackground(round(CARD2, 18, 0));
        cloneToggle.setTextColor(TEXT2);
    }

    private void rebuildDuration() {
        durationRow.removeAllViews();
        durationRow.addView(label("录音长度", 12, DIM, false), sideLp(10));
        for (int sec : new int[]{5, 6, 8}) {
            final int s = sec;
            durationRow.addView(chip(sec + " 秒", sec == recSeconds, () -> {
                if (recording) return;
                recSeconds = s;
                prefs.edit().putInt("recSec", s).apply();
                rebuildDuration();
            }), chipRowLp());
        }
    }

    private void applySpeed(float s) {
        speed = s;
        prefs.edit().putFloat("speed", s).apply();
        rebuildSpeed();
    }

    private void rebuildSpeed() {
        speedRow.removeAllViews();
        speedRow.addView(label("语速", 12, DIM, false), sideLp(10));
        speedRow.addView(chip("慢 0.8×", Math.abs(speed - 0.8f) < 0.01f, () -> applySpeed(0.8f)), chipRowLp());
        speedRow.addView(chip("正常", Math.abs(speed - 1f) < 0.01f, () -> applySpeed(1f)), chipRowLp());
        speedRow.addView(chip("快 1.2×", Math.abs(speed - 1.25f) < 0.01f, () -> applySpeed(1.25f)), chipRowLp());
    }

    private void updateCount() {
        if (countLabel == null) return;
        String t = input.getText().toString().trim();
        int cjk = 0, other = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isWhitespace(c)) continue;
            if (c >= 0x2E80) cjk++; else other++;
        }
        float secs = cjk / 5.0f + other / 15.0f;
        if (!t.isEmpty() && secs < 0.5f) secs = 0.5f;
        if (t.isEmpty()) countLabel.setText("还没有文字，点示例试试");
        else countLabel.setText(String.format(Locale.CHINA, "%d 字 · 预计读 %.0f 秒", t.length(), secs));
    }

    // ---- model / voices --------------------------------------------------------------------------
    private void loadModel() {
        setStatus("正在准备模型（第一次启动要复制约 180 MB，稍等几秒）…", ACCENT);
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
                    else setStatus("没有可用的音色", WARN);
                    refreshUi();
                });
            } catch (final Throwable e) {
                ui.post(() -> {
                    busy = false;
                    setStatus("模型加载失败：" + e.getMessage(), WARN);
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
        selectVoice(v, false);
    }

    private void selectVoice(final Voices.Voice v, final boolean thenPreview) {
        current = v;
        tab = v.builtin ? v.lang : "clone";
        prefs.edit().putString("voice", v.key()).apply();
        rebuildTabs();
        rebuildClonedList();
        setStatus("正在打开音色 " + v.display() + " …", ACCENT);
        busy = true;
        refreshUi();
        worker.execute(() -> {
            try {
                if (v.builtin) speaker.useStockVoice(MainActivity.this, v.name + ".mtv", v.transcript, v.lang);
                else speaker.useVoiceFile(v.file, v.transcript, v.lang);
                ui.post(() -> {
                    busy = false;
                    setStatus("音色已就绪，可点「试听」", OK);
                    refreshUi();
                    if (thenPreview && !speaking) startSpeak(previewSample(v.lang), true);
                    else if (pendingSpeak != null) {
                        String t = pendingSpeak;
                        pendingSpeak = null;
                        startSpeak(t, false);
                    }
                });
            } catch (final Throwable e) {
                ui.post(() -> {
                    busy = false;
                    setStatus("这个音色打不开：" + e.getMessage(), WARN);
                    refreshUi();
                });
            }
        });
    }

    private void previewVoice(final Voices.Voice v) {
        if (busy || speaking) { toast("先等现在这句读完"); return; }
        if (v == current) speakPreview();
        else selectVoice(v, true);
    }

    private void rebuildTabs() {
        langFlow.removeAllViews();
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
            langFlow.addView(chip(name, on, () -> {
                tab = t;
                rebuildTabs();
            }), chipFlowLp());
        }
        voiceFlow.removeAllViews();
        for (final Voices.Voice v : voices) {
            boolean match = "clone".equals(tab) ? !v.builtin : (v.builtin && v.lang.equals(tab));
            if (!match) continue;
            voiceFlow.addView(chip(v.name, v == current, () -> selectVoice(v)), chipFlowLp());
        }
        if (voiceFlow.getChildCount() == 0) {
            voiceFlow.addView(label("这个语言还没有音色", 12, DIM, false), chipFlowLp());
        }
        voiceInfo.setText(current == null ? "还没有选音色"
                : "现在用：" + current.name + " · " + Voices.langName(current.lang) + (current.builtin ? "" : " · 克隆"));
    }

    private void rebuildClonedList() {
        clonedList.removeAllViews();
        List<Voices.Voice> clones = Voices.cloned(this);
        myVoicesBox.setVisibility(clones.isEmpty() ? View.GONE : View.VISIBLE);
        if (clones.isEmpty()) return;
        for (final Voices.Voice v : clones) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(12), dp(10), dp(12), dp(10));
            card.setBackground(round(CARD, 12, 0));
            card.addView(label(v.name, 15, v == current ? ACCENT : TEXT, true));
            long kb = v.file == null ? 0 : v.file.length() / 1024;
            String date = v.file == null ? "" : new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(v.file.lastModified()));
            card.addView(label(Voices.langName(v.lang) + " · " + kb + " KB · " + date, 11, DIM, false));

            LinearLayout acts = rowBox();
            acts.addView(chip(v == current ? "使用中" : "用这个", v == current, () -> selectVoice(v)), chipRowLp());
            acts.addView(chip("试听", false, () -> previewVoice(v)), chipRowLp());
            View spacer = new View(this);
            acts.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
            acts.addView(chip("删除", false, () -> deleteVoice(v)));
            card.addView(acts, gap(8));
            clonedList.addView(card, gap(8));
        }
    }

    private void deleteVoice(final Voices.Voice v) {
        if (v == current) {
            setStatus("这个音色正在用，先在「① 选择音色」里换一个，再回来删。", WARN);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("删除音色「" + v.name + "」？")
                .setMessage("删除后要重新录音才能再克隆。")
                .setPositiveButton("删除", (d, w) -> {
                    if (v.file != null && v.file.exists()) v.file.delete();
                    Voices.deleteMeta(this, v.name);
                    voices = allVoices();
                    rebuildTabs();
                    rebuildClonedList();
                    setStatus("已删除音色 " + v.name, OK);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---- status ----------------------------------------------------------------------------------
    private void setStatus(String s) { setStatus(s, ACCENT); }

    private void setStatus(String s, int dotColor) {
        if (status != null) status.setText(s);
        if (statusDot != null) statusDot.setBackground(dot(dotColor));
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private void refreshUi() {
        if (speakBtn == null) return;
        boolean ready = speaker != null;
        boolean canSpeak = !busy && !speaking && ready && current != null;
        speakBtn.setEnabled(canSpeak);
        speakBtn.setAlpha(canSpeak ? 1f : 0.45f);
        speakBtn.setText(speaking ? "正在朗读…" : (busy ? "请稍等…" : "开始朗读"));
        stopBtn.setVisibility(speaking ? View.VISIBLE : View.GONE);
        previewBtn.setEnabled(canSpeak);
        previewBtn.setAlpha(canSpeak ? 1f : 0.45f);

        // Keep the two buttons tappable so a tap can explain what is missing instead of doing nothing.
        boolean hasAudio = lastAudio != null && lastAudio.length > 0;
        saveBtn.setEnabled(!busy);
        saveBtn.setAlpha(hasAudio && !busy ? 1f : 0.5f);
        saveBtn.setText(hasAudio ? "保存到音乐" : "保存到音乐（先朗读）");
        shareBtn.setEnabled(!busy);
        shareBtn.setAlpha(lastSavedUri != null && !busy ? 1f : 0.5f);

        boolean hasText = input != null && input.getText().toString().trim().length() > 0;
        if (clearBtn != null) {
            clearBtn.setEnabled(hasText);
            clearBtn.setAlpha(hasText ? 1f : 0.35f);
        }
        if (pasteBtn != null) {
            pasteBtn.setEnabled(!busy);
            pasteBtn.setAlpha(busy ? 0.35f : 1f);
        }

        busyBar.setVisibility(busy ? View.VISIBLE : View.GONE);

        recordBtn.setEnabled(!busy);
        recordBtn.setAlpha(recordBtn.isEnabled() ? 1f : 0.45f);
        recordBtn.setText(recording ? "停止录音" : (recorded == null ? "开始录音" : "重录"));
        levelBar.setVisibility(recording ? View.VISIBLE : View.GONE);
        levelBar.setProgress(Math.min(100, (int) (recLevel * 1500)));
        playRecBtn.setEnabled(recorded != null && !recording && !busy);
        playRecBtn.setAlpha(playRecBtn.isEnabled() ? 1f : 0.45f);
        recInfo.setText(recText);

        boolean canClone = !busy && !recording && recorded != null
                && transcriptInput.getText().toString().trim().length() > 0;
        cloneBtn.setEnabled(canClone);
        cloneBtn.setAlpha(canClone ? 1f : 0.45f);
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
            hideKeyboard();
        } catch (Exception ignored) { }
        // Catch a text/voice language mismatch before the model does, so nobody has to debug a failure.
        if (current.builtin) {
            String guess = detectLang(text);
            if (!guess.equals(current.lang)) {
                final Voices.Voice alt = firstVoiceFor(guess);
                if (alt != null) {
                    AlertDialog dlg = new AlertDialog.Builder(this)
                            .setTitle("文字和音色对不上")
                            .setMessage("这段文字看起来是" + Voices.langName(guess) + "，现在选的「" + current.name
                                    + "」是" + Voices.langName(current.lang) + "音色，读出来可能是错的或干脆不发声。换成「"
                                    + alt.name + "」试试吗？")
                            .setPositiveButton("换成 " + alt.name, (d, w) -> {
                                pendingSpeak = text;
                                selectVoice(alt);
                            })
                            .setNegativeButton("就用现在这个", (d, w) -> startSpeak(text, false))
                            .create();
                    dlg.show();
                    // keep the voice name as typed instead of the theme's ALL CAPS button style
                    android.widget.Button pb = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
                    if (pb != null) pb.setAllCaps(false);
                    return;
                }
            }
        }
        startSpeak(text, false);
    }

    /** First built-in voice that speaks {@code lang}, or null when the model has none. */
    private Voices.Voice firstVoiceFor(String lang) {
        for (Voices.Voice v : voices) if (v.builtin && lang.equals(v.lang)) return v;
        return null;
    }

    private void speakPreview() {
        if (speaker == null) { toast("模型还在加载，请稍等"); return; }
        if (busy || speaking) { toast("正在朗读，先按停止"); return; }
        if (current == null) { toast("先选一个音色"); return; }
        startSpeak(previewSample(current.lang), true);
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        View f = getCurrentFocus();
        if (imm != null && f != null) imm.hideSoftInputFromWindow(f.getWindowToken(), 0);
    }

    /** Pulls whatever the user last copied into the text box, so long text needn't be typed here. */
    private void pasteFromClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            ClipData clip = cm == null ? null : cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) { toast("剪贴板是空的，先复制一段文字"); return; }
            CharSequence cs = clip.getItemAt(0).coerceToText(this);
            String s = cs == null ? "" : cs.toString().trim();
            if (s.isEmpty()) { toast("剪贴板里没有文字"); return; }
            String old = input.getText().toString();
            input.setText(old.isEmpty() || old.endsWith("\n") ? old + s : old + "\n" + s);
            input.setSelection(input.getText().length());
        } catch (Throwable e) {
            toast("粘贴失败：" + e.getMessage());
        }
    }

    /**
     * Speaks {@code text} with the current voice. When {@code preview} is true the result is an
     * audition: the typed text, the last audio and the save state are left untouched.
     */
    private void startSpeak(final String text, final boolean preview) {
        final Voices.Voice v = current;
        final List<String> segs = splitSegments(text);
        busy = true;
        speaking = true;
        stopRequested = false;
        if (!preview) {
            lastAudio = null;
            lastSavedUri = null;
        }
        setStatus(preview ? ("正在试听「" + v.name + "」…") : "正在合成…", ACCENT);
        hlCard.setVisibility(View.VISIBLE);
        highlight.setVisibility(View.VISIBLE);
        partLabel.setVisibility(segs.size() > 1 ? View.VISIBLE : View.GONE);
        highlight.setText(text);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        refreshUi();
        worker.execute(() -> {
            float[] acc = new float[0];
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
                float[] merged = Arrays.copyOf(acc, acc.length + s.audio.length);
                System.arraycopy(s.audio, 0, merged, acc.length, s.audio.length);
                acc = merged;
                done++;
                playSegment(s, seg, i + 1, segs.size());
            }
            final float[] audio = acc;
            final int parts = done;
            final boolean okFinal = ok;
            final String errFinal = err;
            final boolean stoppedFinal = stopRequested;
            ui.post(() -> {
                busy = false;
                speaking = false;
                stopRequested = false;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (audio.length > 0 && !preview) lastAudio = audio;
                if (!okFinal) {
                    setStatus("合成失败：" + friendlyError(errFinal), WARN);
                } else if (audio.length == 0) {
                    setStatus("没有产生声音：" + friendlyError(speaker == null ? null : speaker.lastError()), WARN);
                } else if (stoppedFinal) {
                    float secs = audio.length / (float) Speaker.SAMPLE_RATE;
                    setStatus(String.format(Locale.CHINA, "已停止（已合成 %.1f 秒语音，%d 句）", secs, parts), WARN);
                } else {
                    float secs = audio.length / (float) Speaker.SAMPLE_RATE;
                    if (preview) {
                        setStatus(String.format(Locale.CHINA, "试听完成 · %.1f 秒", secs), OK);
                    } else {
                        String extra = parts > 1 ? ("（" + parts + " 句）") : "";
                        setStatus(String.format(Locale.CHINA, "读完了 %.1f 秒%s · 可保存或分享", secs, extra), OK);
                    }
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
        final float sp = speed;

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
            if (sp != 1f) {
                try {
                    PlaybackParams pp = new PlaybackParams();
                    pp.setSpeed(sp).setPitch(1f);
                    tr.setPlaybackParams(pp);
                } catch (Throwable e) {
                    Log.w(TAG, "speed not supported: " + e.getMessage());
                }
            }
            tr.play();
            while (!stopRequested && written < n) {
                int chunk = Math.min(1200, n - written);
                int w = tr.write(pcm, written, chunk, AudioTrack.WRITE_BLOCKING);
                if (w <= 0) break;
                written += w;
                int head = tr.getPlaybackHeadPosition();
                int curWord = wordAt(head * sp / (double) Speaker.SAMPLE_RATE, s.spans);
                if (curWord != shown) {
                    shown = curWord;
                    showHighlight(segText, starts, ends, curWord, part, total);
                }
            }
            // drain what is still in the audio pipeline
            while (!stopRequested && written > 0) {
                int head = tr.getPlaybackHeadPosition();
                if (head >= written) break;
                int curWord = wordAt(head * sp / (double) Speaker.SAMPLE_RATE, s.spans);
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
                + " speed=" + sp + " wall=" + wall + "ms stopped=" + stopRequested);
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
                ss.setSpan(new ForegroundColorSpan(ON_ACCENT), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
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
            boolean okSave = true;
            Uri savedUri = null;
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
                    savedUri = uri;
                    msg = "已保存到 音乐/NeuTTS/" + name + "，点『分享』可以发给朋友";
                } else {
                    File dir = new File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "NeuTTS");
                    File f = new File(dir, name);
                    Wav.write(f, audio, Speaker.SAMPLE_RATE);
                    msg = "已保存到 " + f.getAbsolutePath();
                }
                if (speed != 1f) msg += "（存的是原始语速）";
            } catch (final Throwable e) {
                okSave = false;
                msg = "保存失败：" + e.getMessage();
            }
            final String m = msg;
            final boolean okf = okSave;
            final Uri uriFinal = savedUri;
            ui.post(() -> {
                busy = false;
                if (uriFinal != null) lastSavedUri = uriFinal;
                refreshUi();
                setStatus(m, okf ? OK : WARN);
                toast(okf ? "已保存到 音乐/NeuTTS" : "保存失败");
            });
        });
    }

    private void shareWav() {
        final Uri uri = lastSavedUri;
        if (uri == null) { toast("先点『保存到音乐』，再分享"); return; }
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("audio/x-wav");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "分享录音"));
        } catch (Throwable e) {
            toast("没有能分享的应用：" + e.getMessage());
        }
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
        recText = "录音中… 正常说一段话，说完了再点一下『停止录音』";
        refreshUi();
        ui.removeCallbacks(ticker);
        ui.post(ticker);
        new Thread(() -> {
            int sr = Speaker.SAMPLE_RATE;
            int minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord ar = null;
            float[] pcm = new float[sr * seconds];
            int count = 0;
            float peak = 0f;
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
                    float rms = (float) Math.sqrt(sum / Math.max(1, r));
                    recLevel = rms;
                    if (rms > peak) peak = rms;
                }
            } catch (final Throwable e) {
                ui.post(() -> {
                    recording = false;
                    recLevel = 0f;
                    recText = "录音失败：" + e.getMessage();
                    refreshUi();
                });
                if (ar != null) { try { ar.release(); } catch (Exception ignored) { } }
                return;
            }
            try { ar.stop(); } catch (Exception ignored) { }
            try { ar.release(); } catch (Exception ignored) { }
            final int nCount = count;
            final float[] out = Arrays.copyOf(pcm, nCount);
            final float secs = nCount / (float) sr;
            final float peakFinal = peak;
            ui.post(() -> {
                recording = false;
                recorded = nCount > 0 ? out : null;
                recLevel = 0f;
                if (nCount == 0) {
                    recText = "没录到声音，再点『开始录音』试一次。";
                } else if (secs < 2f) {
                    recText = String.format(Locale.CHINA,
                            "只录到 %.1f 秒，太短了；点『重录』说满 5 秒以上更像。", secs);
                } else if (peakFinal < 0.004f) {
                    recText = String.format(Locale.CHINA,
                            "已录 %.1f 秒，但几乎没听到声音：看看麦克风有没有被别的应用占用，靠近一点再重录。", secs);
                } else {
                    recText = String.format(Locale.CHINA,
                            "已录 %.1f 秒。点『听录音』确认是你的声音，再把刚才说的话写进下面，点『生成音色』。", secs);
                }
                refreshUi();
            });
        }, "neutts-rec").start();
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!recording) { refreshUi(); return; }
            float secs = (SystemClock.uptimeMillis() - recStart) / 1000f;
            if (secs > recSeconds) secs = recSeconds;
            recText = String.format(Locale.CHINA, "录音中… %.1f / %d 秒（提前说完了也可以点停止）", secs, recSeconds);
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
        setStatus("正在用你的录音生成音色（约 2 秒）…", ACCENT);
        frontClone();
        refreshUi();
        worker.execute(() -> {
            try {
                if (!speaker.supports(lang)) {
                    ui.post(() -> {
                        busy = false;
                        setStatus("当前模型不支持 " + Voices.langName(lang) + " 的合成", WARN);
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
                ui.post(() -> {
                    busy = false;
                    voices = allVoices();
                    current = nv;
                    tab = "clone";
                    prefs.edit().putString("voice", nv.key()).apply();
                    rebuildTabs();
                    rebuildClonedList();
                    setStatus("音色「" + name + "」已生成" + warningText(warnings) + "。正在试听…", OK);
                    refreshUi();
                    ui.postDelayed(() -> {
                        if (!busy && !speaking && current != null) startSpeak(sampleFor(lang), true);
                    }, 300);
                });
            } catch (final Throwable e) {
                ui.post(() -> {
                    busy = false;
                    setStatus("生成音色失败：" + e.getMessage(), WARN);
                    refreshUi();
                });
            }
        });
    }

    /** Makes sure the clone section is open when something is happening inside it. */
    private void frontClone() {
        if (!cloneOpen) setCloneOpen(true);
    }

    private String warningText(int w) {
        StringBuilder sb = new StringBuilder();
        if ((w & 1) != 0) sb.append("；录音偏短，可能不太像");
        if ((w & 2) != 0) sb.append("；录音偏长，以后朗读会慢");
        if ((w & 4) != 0) sb.append("；录音边缘有杂音，下次前后留点安静");
        if ((w & 8) != 0) sb.append("；个别字时长略偏");
        return sb.toString();
    }

    private String previewSample(String lang) {
        switch (lang == null ? "zh" : lang) {
            case "en": return "Hi, this is how I sound.";
            case "de": return "Hallo, so klinge ich.";
            case "fr": return "Bonjour, voici ma voix.";
            case "es": return "Hola, esta es mi voz.";
            case "it": return "Ciao, questa è la mia voce.";
            case "pt": return "Olá, esta é a minha voz.";
            case "ja": return "こんにちは、これは私の声です。";
            case "ko": return "안녕하세요, 이것은 제 목소리입니다.";
            default: return "你好，我是小讯，这是这个音色的声音。";
        }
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
