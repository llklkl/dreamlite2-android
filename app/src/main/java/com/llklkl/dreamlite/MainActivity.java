package com.llklkl.dreamlite;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ThreadLocalRandom;

public final class MainActivity extends Activity {
    private static final int PHOTO = 10, MODEL = 11, NOTIFICATIONS = 13;
    private static final int PAPER = 0xfff6f7f3, INK = 0xff192e2a, PINE = 0xff124e47,
            SUBTLE = 0xff526863, MINT = 0xffdfefe7, PALE = 0xffe9ede8, WHITE = Color.WHITE;
    private static final int FILL = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int[] SIZES = {512, 768, 1024};
    private static final String CREDITS = "DreamLite2 Mobile  ·  ByteDance\n"
            + "社区 ONNX 8 位转换  ·  Tommyksjw82\n模型许可 CC BY-NC 4.0，仅限非商业使用。";
    private static final String[][] EXAMPLES = {
            {"雪山湖泊", "日出时分，宁静的高山湖泊，远处是连绵的雪峰，湖面飘着薄雾，电影感风光摄影"},
            {"柯基宇航员", "A corgi astronaut looking out of a spaceship window at a glowing blue planet, soft light, detailed fur"},
            {"海边小屋", "A little white cottage by the sea, wildflowers in the foreground, sunny summer day, gouache painting"},
            {"改成水彩", "将这张照片改成细腻的水彩画，保留原有构图，突出水彩纸的纹理"},
            {"换成黄昏", "Change the lighting to warm golden hour at sunset. Keep the subjects and composition unchanged."},
            {"铅笔素描", "Turn this image into a detailed graphite pencil sketch on white paper."}
    };

    private StudioSession session;
    private final Runnable renderSession = this::render;
    private ScrollView scroll;
    private LinearLayout setup, modelCard, editor, reference, output, working, footer;
    private TextView status, update, generate, save, progressLabel, cancel, pick, info, download, importModel;
    private ProgressBar progress;
    private ImageView original, preview;
    private EditText prompt, seed;
    private TextView[] modes, sizes, backends;
    private final TextView[] examples = new TextView[3];
    private boolean notificationPermissionChecked;
    private boolean wasBusy;
    private Dialog dialog;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        session = (StudioSession) getLastNonConfigurationInstance();
        if (session == null) session = StudioSession.obtain(getApplicationContext());
        if (state != null) {
            session.drafts[0] = state.getString("create", "");
            session.drafts[1] = state.getString("edit", "");
            session.seedText = state.getString("seed", "");
            session.editing = state.getBoolean("editing");
            session.size = state.getInt("size", 512);
        }
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(PAPER);
        fitSystemBars(frame);
        LinearLayout page = new LinearLayout(this) {
            @Override protected void onMeasure(int width, int height) {
                int available = Math.min(dp(640), MeasureSpec.getSize(width));
                super.onMeasure(MeasureSpec.makeMeasureSpec(available, MeasureSpec.EXACTLY), height);
            }
        };
        page.setOrientation(LinearLayout.VERTICAL);
        frame.addView(page, new FrameLayout.LayoutParams(FILL, FILL, Gravity.CENTER_HORIZONTAL));
        page.addView(header());
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = column();
        body.setPadding(dp(18), dp(4), dp(18), dp(24));
        scroll.addView(body, new ScrollView.LayoutParams(FILL, WRAP));
        page.addView(scroll, new LinearLayout.LayoutParams(FILL, 0, 1));
        createSetup(body);
        createOutput(body);
        createEditor(body);
        createFooter(page);
        setContentView(frame);
        // Focus the container first, so a new install always opens on the model card.
        page.setFocusableInTouchMode(true);
        page.requestFocus();
        prompt.setText(session.drafts[session.editing ? 1 : 0]);
        seed.setText(session.seedText);
        if (state != null) {
            scroll.post(() -> scroll.scrollTo(0, state.getInt("scroll")));
        }
    }

    private void fitSystemBars(View frame) {
        if (Build.VERSION.SDK_INT < 30) {
            frame.setFitsSystemWindows(true);
            return;
        }
        getWindow().setDecorFitsSystemWindows(false);
        frame.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return WindowInsets.CONSUMED;
        });
    }

    private void rememberInputs() {
        session.drafts[session.editing ? 1 : 0] = prompt.getText().toString();
        session.seedText = seed.getText().toString();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        rememberInputs();
        state.putString("create", session.drafts[0]);
        state.putString("edit", session.drafts[1]);
        state.putString("seed", session.seedText);
        state.putBoolean("editing", session.editing);
        state.putInt("size", session.size);
        state.putInt("scroll", scroll.getScrollY());
        super.onSaveInstanceState(state);
    }

    @Override public Object onRetainNonConfigurationInstance() { return session; }

    @Override protected void onResume() {
        super.onResume();
        session.updates.onDownloadStarted = this::requestTaskNotifications;
        session.updates.attach(this);
        session.attach(renderSession);
    }

    @Override protected void onPause() {
        if (session.listener == renderSession) {
            rememberInputs();
            session.updates.onDownloadStarted = null;
            session.updates.detach();
            session.detach();
        }
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (!isChangingConfigurations()) session.destroy();
        if (dialog != null) dialog.dismiss();
        super.onDestroy();
    }

    private void requestTaskNotifications() {
        if (Build.VERSION.SDK_INT < 33 || notificationPermissionChecked || isFinishing()) return;
        notificationPermissionChecked = true;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        SharedPreferences preferences = getSharedPreferences("notifications", MODE_PRIVATE);
        if (preferences.getBoolean("asked", false)) return;
        preferences.edit().putBoolean("asked", true).apply();
        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(requestCode, permissions, grants);
        if (requestCode == NOTIFICATIONS && (grants.length == 0 || grants[0] != PackageManager.PERMISSION_GRANTED)) {
            Toast.makeText(this, "任务仍可继续。如需在通知栏查看进度，请在系统设置中允许绘光发送通知。",
                    Toast.LENGTH_LONG).show();
        }
    }

    private View header() {
        LinearLayout bar = row();
        bar.setPadding(dp(18), dp(12), dp(18), dp(12));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.mark);
        logo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        logo.setBackground(round(PINE, 12));
        bar.addView(logo, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout title = column();
        title.setPadding(dp(10), 0, 0, 0);
        title.addView(text("绘光", 20, INK, true));
        title.addView(text("DreamLite2", 11, SUBTLE, false));
        bar.addView(title, weight());
        status = action("", 12, PINE, MINT, v -> about());
        status.setContentDescription("模型信息与使用说明");
        update = action("检查更新", 12, PINE, PAPER, v -> session.updates.check());
        android.content.res.Configuration config = getResources().getConfiguration();
        if (config.screenWidthDp < 340 || config.fontScale > 1.2f) {
            LinearLayout header = column();
            header.addView(bar);
            LinearLayout actions = row();
            actions.setPadding(dp(18), 0, dp(18), dp(8));
            actions.addView(status, weight());
            actions.addView(update, spaced());
            header.addView(actions);
            return header;
        }
        bar.addView(status);
        bar.addView(update);
        return bar;
    }

    private void createSetup(LinearLayout body) {
        setup = column();
        setup.setBackground(round(WHITE, 22));
        setup.setClipToOutline(true);
        FrameLayout scene = new FrameLayout(this);
        ImageView dawn = new ImageView(this);
        dawn.setImageResource(R.drawable.dawn);
        dawn.setScaleType(ImageView.ScaleType.FIT_XY);
        scene.addView(dawn, new FrameLayout.LayoutParams(FILL, FILL));
        TextView headline = text("把灵感画出来", 21, PINE, true);
        headline.setPadding(dp(18), dp(18), 0, dp(50));
        scene.addView(headline);
        scene.setMinimumHeight(dp(118));
        setup.addView(scene);
        modelCard = column();
        modelCard.setPadding(dp(17), dp(16), dp(17), dp(10));
        modelCard.addView(text("模型未下载", 17, INK, true));
        add(modelCard, text("下载模型或从本地导入 .bin 模型包，即可离线创作。建议连接 Wi-Fi，并预留 1.6 GB 空间。", 14, SUBTLE, false), 7);
        add(modelCard, text(CREDITS, 12, SUBTLE, false), 12);
        download = action("下载模型   ·   1.39 GB", 16, WHITE, PINE, v -> session.download());
        add(modelCard, download, 16);
        importModel = action("从文件导入模型包 (.bin)", 14, PINE, WHITE, v -> choose(MODEL));
        add(modelCard, importModel, 3);
        setup.addView(modelCard);
        body.addView(setup, section());
    }

    private void createOutput(LinearLayout body) {
        output = column();
        output.setBackground(round(WHITE, 20));
        output.setPadding(dp(12), dp(12), dp(12), dp(10));
        preview = new SquareImage();
        preview.setContentDescription("查看大图");
        preview.setOnClickListener(v -> enlarge());
        output.addView(preview, new LinearLayout.LayoutParams(FILL, WRAP));
        info = text("", 12, SUBTLE, false);
        info.setGravity(Gravity.CENTER);
        add(output, info, 10);
        LinearLayout buttons = row();
        buttons.addView(action("继续编辑", 14, PINE, MINT, v -> {
            session.source = session.result;
            changeMode(true);
            scroll.post(() -> scroll.smoothScrollTo(0, editor.getTop()));
        }), weight());
        save = action("保存到相册", 14, WHITE, PINE, v -> session.save());
        buttons.addView(save, spaced());
        add(output, buttons, 10);
        body.addView(output, section());
    }

    private void createEditor(LinearLayout body) {
        editor = column();
        modes = segment(editor, new String[]{"文生图", "单图编辑"}, i -> changeMode(i == 1));
        reference = row();
        reference.setBackground(round(WHITE, 16));
        reference.setPadding(dp(10), dp(10), dp(10), dp(10));
        original = new ImageView(this);
        original.setScaleType(ImageView.ScaleType.CENTER_CROP);
        original.setBackground(round(PALE, 10));
        original.setClipToOutline(true);
        reference.addView(original, new LinearLayout.LayoutParams(dp(86), dp(86)));
        LinearLayout picker = column();
        pick = action("", 14, PINE, MINT, v -> choose(PHOTO));
        picker.addView(pick);
        TextView note = text("原图将居中裁剪为正方形", 12, SUBTLE, false);
        note.setGravity(Gravity.CENTER);
        add(picker, note, 6);
        reference.addView(picker, spaced());
        reference.setOnClickListener(v -> choose(PHOTO));
        add(editor, reference, 14);

        LinearLayout promptBox = column();
        promptBox.setBackground(round(WHITE, 18));
        promptBox.setPadding(dp(14), dp(14), dp(14), dp(12));
        LinearLayout title = row();
        title.addView(text("提示词", 16, INK, true), weight());
        title.addView(text("中文 / English", 12, SUBTLE, false));
        promptBox.addView(title);
        prompt = field(16, 1000);
        prompt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        prompt.setGravity(Gravity.TOP);
        prompt.setMinLines(4);
        prompt.setLineSpacing(dp(3), 1);
        add(promptBox, prompt, 4);
        LinearLayout suggestions = row();
        for (int i = 0; i < examples.length; i++) {
            int index = i;
            examples[i] = action("", 12, PINE, PALE, v -> {
                String sample = EXAMPLES[index + (session.editing ? 3 : 0)][1];
                prompt.setText(sample);
                prompt.setSelection(sample.length());
            });
            examples[i].setPadding(dp(3), dp(6), dp(3), dp(6));
            suggestions.addView(examples[i], i == 0 ? weight() : spaced());
        }
        add(promptBox, suggestions, 4);
        add(editor, promptBox, 14);

        LinearLayout controls = column();
        controls.setBackground(round(WHITE, 18));
        controls.setPadding(dp(14), dp(14), dp(14), dp(10));
        LinearLayout dimensions = row();
        dimensions.addView(text("画布尺寸", 15, INK, true), weight());
        dimensions.addView(text("尺寸越大，耗时越长", 12, SUBTLE, false));
        controls.addView(dimensions);
        LinearLayout sizing = column();
        sizes = segment(sizing, new String[]{"512", "768", "1024"}, i -> {
            session.size = SIZES[i];
            render();
        });
        add(controls, sizing, 10);
        LinearLayout seedRow = row();
        seedRow.addView(text("随机种子", 15, INK, true));
        seed = field(14, 9);
        seed.setSingleLine(true);
        seed.setInputType(InputType.TYPE_CLASS_NUMBER);
        seed.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        seed.setHint("留空随机");
        seedRow.addView(seed, spaced());
        seedRow.addView(action("清空", 13, PINE, WHITE, v -> seed.setText("")));
        add(controls, seedRow, 9);
        add(controls, text("推理方式", 15, INK, true), 10);
        LinearLayout inference = column();
        backends = segment(inference, new String[]{"GPU 优先", "仅 CPU"}, i -> session.setPreferGpu(i == 0));
        add(controls, inference, 10);
        add(controls, text("GPU 加速失败时会自动切换到 CPU。", 12, SUBTLE, false), 8);
        add(editor, controls, 14);
        body.addView(editor);
    }

    private void createFooter(LinearLayout page) {
        footer = column();
        footer.setPadding(dp(18), dp(6), dp(18), dp(12));
        generate = action("", 16, WHITE, PINE, v -> generate());
        generate.setMinimumHeight(dp(54));
        footer.addView(generate);
        android.content.res.Configuration config = getResources().getConfiguration();
        boolean stacked = config.screenWidthDp < 310
                || (config.screenWidthDp < 420 && config.fontScale > 1.45f);
        working = stacked ? column() : row();
        LinearLayout details = column();
        progressLabel = text("", 14, INK, true);
        details.addView(progressLabel);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        details.addView(progress);
        working.addView(details, stacked ? new LinearLayout.LayoutParams(FILL, WRAP) : weight());
        cancel = cancelButton();
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(WRAP, WRAP);
        if (stacked) {
            params.gravity = Gravity.END;
            params.topMargin = dp(12);
        } else {
            params.setMarginStart(dp(14));
        }
        working.addView(cancel, params);
        footer.addView(working);
        page.addView(footer);
    }

    private Button cancelButton() {
        Button button = new Button(this, null, 0);
        button.setText("取消");
        button.setContentDescription("取消当前任务");
        button.setTextSize(15);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setGravity(Gravity.CENTER);
        button.setMinimumWidth(dp(88));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(18), dp(6), dp(18), dp(6));
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_cancel, 0, 0, 0);
        button.setCompoundDrawablePadding(dp(6));
        ColorStateList colors = new ColorStateList(
                new int[][]{{-android.R.attr.state_enabled}, {}}, new int[]{0xff606865, PINE});
        button.setTextColor(colors);
        button.setCompoundDrawableTintList(colors);
        GradientDrawable capsule = round(WHITE, 32);
        capsule.setStroke(dp(1), 0xffa1bdb4);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22124e47), capsule, null));
        button.setFocusable(true);
        button.setOnClickListener(v -> session.cancel());
        return button;
    }

    private void render() {
        if (session.foreground()) requestTaskNotifications();
        boolean busy = session.busy();
        getWindow().getDecorView().setKeepScreenOn(busy);
        if (busy) {
            boolean stopping = session.stopping();
            int percent = stopping ? 0 : session.percent;
            progressLabel.setText(session.message + (percent > 0 ? "  " + percent + "%" : ""));
            progress.setIndeterminate(percent == 0);
            progress.setProgress(percent);
            enable(cancel, !stopping);
            if (wasBusy) return;
        }
        wasBusy = busy;
        status.setText(session.ready ? "●  本地就绪" : "模型说明");
        enable(update, !busy);
        boolean compact = getResources().getConfiguration().screenHeightDp < 720;
        setup.setVisibility(session.ready && (session.result != null || compact) ? View.GONE : View.VISIBLE);
        modelCard.setVisibility(session.ready ? View.GONE : View.VISIBLE);
        footer.setVisibility(busy || session.ready ? View.VISIBLE : View.GONE);
        working.setVisibility(busy ? View.VISIBLE : View.GONE);
        generate.setVisibility(busy ? View.GONE : View.VISIBLE);
        generate.setText(session.editing ? "开始编辑" : "生成图片");
        enable(download, !busy);
        enable(importModel, !busy);
        enable(editor, !busy);
        enable(output, !busy);
        select(modes, session.editing ? 1 : 0);
        select(backends, session.preferGpu() ? 0 : 1);
        for (int i = 0; i < SIZES.length; i++) if (SIZES[i] == session.size) select(sizes, i);
        reference.setVisibility(session.editing ? View.VISIBLE : View.GONE);
        original.setImageBitmap(session.source);
        original.setVisibility(session.source == null ? View.GONE : View.VISIBLE);
        pick.setText(session.source == null ? "＋  选择照片" : "更换照片");
        prompt.setHint(session.editing ? "描述想修改的内容，或点选下方示例" : "描绘你想象的画面，或点选下方示例");
        for (int i = 0; i < examples.length; i++) examples[i].setText(EXAMPLES[i + (session.editing ? 3 : 0)][0]);
        output.setVisibility(session.result == null ? View.GONE : View.VISIBLE);
        preview.setImageBitmap(session.result);
        info.setText(session.resultInfo);
        save.setText(session.saved ? "已保存到相册" : "保存到相册");
        enable(save, !busy && !session.saved);
        if (session.revealResult || session.showEditor) {
            session.revealResult = false;
            session.showEditor = false;
            scroll.post(() -> scroll.smoothScrollTo(0, 0));
        }
        if (session.error != null && !isFinishing()) {
            String message = session.error;
            Runnable retry = session.retry;
            session.error = null;
            session.retry = null;
            AlertDialog.Builder error = new AlertDialog.Builder(this)
                    .setTitle("操作未完成").setMessage(message).setNegativeButton("返回", null);
            if (retry != null) error.setPositiveButton("重试", (d, which) -> retry.run());
            show(error.create());
        }
    }

    private void changeMode(boolean editing) {
        if (editing != session.editing) {
            session.drafts[session.editing ? 1 : 0] = prompt.getText().toString();
            session.editing = editing;
            prompt.setText(session.drafts[editing ? 1 : 0]);
        }
        render();
    }

    static boolean isValidPrompt(String value) {
        return value != null && value.codePoints().anyMatch(Character::isLetterOrDigit);
    }

    private void generate() {
        String value = prompt.getText().toString().trim();
        if (session.editing && session.source == null) {
            choose(PHOTO);
            return;
        }
        if (!isValidPrompt(value)) {
            prompt.requestFocus();
            prompt.setError("请输入中文或英文提示词，也可以点选示例");
            return;
        }
        String number = seed.getText().toString().trim();
        if (!number.isEmpty() && !number.matches("[0-9]{1,9}")) {
            seed.requestFocus();
            seed.setError("请输入 1 到 9 位数字，留空则随机");
            return;
        }
        long random = number.isEmpty() ? ThreadLocalRandom.current().nextInt(1_000_000_000) : Long.parseLong(number);
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(prompt.getWindowToken(), 0);
        session.generate(value, random);
    }

    private void choose(int request) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                .setType(request == PHOTO ? "image/*" : "*/*");
        try {
            startActivityForResult(intent, request);
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, "未找到系统文件选择器", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int request, int resultCode, Intent data) {
        super.onActivityResult(request, resultCode, data);
        if (resultCode != RESULT_OK || data == null || session.busy()) return;
        Uri uri = data.getData();
        if (uri == null || !"content".equals(uri.getScheme())) return;
        if (request == PHOTO) session.importPhoto(uri);
        if (request == MODEL) session.install(uri);
    }

    private void about() {
        String details = "模型就绪后可离线使用。生成和编辑只在本机进行。\n\n"
                + "可直接输入中文、英文或中英混合提示词。中文效果不理想时，可以试试英文。"
                + "点选示例可直接填入。单图编辑会居中裁剪原图。"
                + "建议先用 512 尺寸测试，生成速度取决于设备性能。\n\n"
                + "默认优先使用 WebGPU，部分运算可能由 CPU 完成。加速失败时会用相同种子在 CPU 上重试。"
                + "若遇到兼容性问题，可在「推理方式」中选择「仅 CPU」。\n\n"
                + "离线导入需选择完整的 DreamLite2-android-model-v1.bin。\n\n" + CREDITS;
        show(new AlertDialog.Builder(this).setTitle("绘光  ·  模型说明").setMessage(details)
                .setPositiveButton("知道了", null).create());
    }

    private void enlarge() {
        Dialog full = new Dialog(this, android.R.style.Theme_Material_NoActionBar_Fullscreen);
        ImageView image = new ImageView(this);
        image.setBackgroundColor(Color.BLACK);
        image.setImageBitmap(session.result);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setOnClickListener(v -> full.dismiss());
        image.setContentDescription("点击返回");
        full.setContentView(image);
        show(full);
    }

    private void show(Dialog next) {
        if (dialog != null) dialog.dismiss();
        dialog = next;
        next.show();
    }

    private interface Choice { void choose(int index); }

    private TextView[] segment(LinearLayout parent, String[] labels, Choice choice) {
        TextView[] buttons = new TextView[labels.length];
        LinearLayout group = row();
        group.setPadding(dp(4), dp(4), dp(4), dp(4));
        group.setBackground(round(PALE, 15));
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            buttons[i] = action(labels[i], labels.length == 2 ? 15 : 14, PINE, PALE, v -> choice.choose(index));
            group.addView(buttons[i], weight());
        }
        parent.addView(group);
        return buttons;
    }

    private void select(TextView[] buttons, int selected) {
        for (int i = 0; i < buttons.length; i++) {
            boolean active = i == selected;
            TextView button = buttons[i];
            button.setSelected(active);
            button.setTextColor(active ? WHITE : SUBTLE);
            ripple(button, active ? PINE : PALE, 12);
        }
    }

    private static void enable(View view, boolean enabled) {
        view.setEnabled(enabled);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) enable(group.getChildAt(i), enabled);
        } else if (view.isClickable()) view.setAlpha(enabled ? 1f : 0.55f);
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextColor(color);
        label.setTextSize(size);
        label.setIncludeFontPadding(false);
        label.setLineSpacing(dp(3), 1);
        if (bold) label.setTypeface(Typeface.DEFAULT_BOLD);
        return label;
    }

    private EditText field(int size, int length) {
        EditText entry = new EditText(this);
        entry.setTextColor(INK);
        entry.setHintTextColor(0xff667b76);
        entry.setTextSize(size);
        entry.setBackground(null);
        entry.setPadding(0, dp(7), 0, dp(7));
        entry.setFilters(new InputFilter[]{new InputFilter.LengthFilter(length)});
        entry.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        return entry;
    }

    private TextView action(String label, int size, int color, int fill, View.OnClickListener listener) {
        TextView button = text(label, size, color, true);
        button.setGravity(Gravity.CENTER);
        button.setMinimumHeight(dp(size >= 16 ? 50 : 44));
        button.setPadding(dp(10), dp(6), dp(10), dp(6));
        ripple(button, fill, 15);
        button.setOnClickListener(listener);
        button.setFocusable(true);
        return button;
    }

    private void ripple(View view, int color, int radius) {
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(
                color == PINE ? 0x32ffffff : 0x19043633), round(color, radius), null));
    }

    private GradientDrawable round(int fill, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setCornerRadius(dp(radius));
        background.setColor(fill);
        return background;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private void add(LinearLayout parent, View child, int gap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(FILL, WRAP);
        params.topMargin = dp(gap);
        parent.addView(child, params);
    }

    private LinearLayout.LayoutParams section() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(FILL, WRAP);
        params.bottomMargin = dp(16);
        return params;
    }

    private LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, WRAP, 1); }

    private LinearLayout.LayoutParams spaced() {
        LinearLayout.LayoutParams params = weight();
        params.setMarginStart(dp(8));
        return params;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private final class SquareImage extends ImageView {
        SquareImage() {
            super(MainActivity.this);
            setBackground(round(PALE, 13));
            setClipToOutline(true);
            setScaleType(ScaleType.CENTER_CROP);
        }

        @Override protected void onMeasure(int width, int height) {
            int edge = MeasureSpec.getSize(width);
            setMeasuredDimension(edge, edge);
        }
    }
}
