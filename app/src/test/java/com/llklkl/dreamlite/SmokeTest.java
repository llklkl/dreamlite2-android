package com.llklkl.dreamlite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Rect;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

/** UI regression tests without any network access, model weights or native inference. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "zh-rCN-w390dp-h844dp-port-xhdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
public class SmokeTest {
    private ActivityController<MainActivity> controller;
    private MainActivity activity;

    @Before public void launch() {
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        ShadowLooper.idleMainLooper();
    }

    @After public void close() {
        if (controller != null) controller.close();
    }

    @Test public void startsAndExplainsModel() {
        assertEquals("com.llklkl.dreamlite", activity.getPackageName());
        assertTrue(find("绘光").isShown());
        assertEquals("绘光", activity.getApplicationInfo().loadLabel(activity.getPackageManager()));
        assertTrue(find("检查更新").isShown());
        assertTrue(find("模型未下载").isShown());
        assertNull(match(activity.findViewById(android.R.id.content), "首次使用"));
        assertTrue(find("下载模型").isEnabled());
        assertTrue(find("从文件").isEnabled());
        assertTrue(find("1.39 GB").isShown());
        assertTrue(find("CC BY-NC").isShown());
        assertFalse(find("生成图片").isShown());
        assertTrue(find("512").isSelected());
        click("模型说明");
        AlertDialog help = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(help.isShowing());
        help.dismiss();
        click("从文件");
        assertDocumentPicker("*/*");
    }

    @Test public void toggleEditWithDraftsAndRecreate() {
        assertTrue(find("文生图").isSelected());
        click("雪山湖泊");
        assertTrue(find("宁静的高山湖泊").isShown());
        click("单图编辑");
        assertTrue(find("单图编辑").isSelected());
        assertTrue(find("选择照片").isShown());
        click("改成水彩");
        assertTrue(find("细腻的水彩画").isShown());
        click("768");
        assertTrue(find("768").isSelected());
        controller.recreate();
        activity = controller.get();
        ShadowLooper.idleMainLooper();
        assertTrue(find("768").isSelected());
        assertTrue(find("细腻的水彩画").isShown());
        click("文生图");
        assertTrue(find("宁静的高山湖泊").isShown());
        assertFalse(find("选择照片").isShown());
        click("单图编辑");
        click("选择照片");
        assertDocumentPicker("image/*");
    }

    @Test public void acceptsChineseEnglishAndMixedPrompts() {
        assertTrue(MainActivity.isValidPrompt("雪山与湖泊"));
        assertTrue(MainActivity.isValidPrompt("一只戴着 red scarf 的猫"));
        assertTrue(MainActivity.isValidPrompt("A cozy cottage by the sea"));
    }

    @Test public void rejectsEmptyAndPunctuationOnlyPromptsBeforeStartingWorker() {
        StudioSession session = session();
        assertFalse(session.ready);
        session.ready = true; // Expose generation controls without loading a model.
        session.listener.run();
        ShadowLooper.idleMainLooper();
        assertFalse(find("模型未下载").isShown());
        assertTrue(find("检查更新").isShown());
        click("海边小屋");
        EditText prompt = (EditText) find("cottage");
        for (String invalid : new String[]{"", "  \n\t", "！？。", " -- !? "}) {
            prompt.setText(invalid);
            prompt.setError(null);
            click("生成图片");
            assertNotNull(prompt.getError());
            assertFalse(session.busy());
        }
        click("单图编辑");
        click("开始编辑");
        assertDocumentPicker("image/*");
    }

    @Test public void invalidImportShowsErrorWithoutActivatingModel() throws Exception {
        importStream(new ByteArrayInputStream(new byte[4096]));
        awaitSetup();
        AlertDialog error = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(error.isShowing());
        assertTrue(shadowOf(error).getMessage().toString().contains("DreamLite2"));
        error.dismiss();
    }

    @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-xhdpi")
    @Test public void cancelActiveImportReturnsToSetup() throws Exception {
        verifyCancelImport(false);
    }

    @Config(qualifiers = "zh-rCN-w280dp-h640dp-port-xhdpi")
    @Test public void cancelBelowProgressOnNarrowScreen() throws Exception {
        verifyCancelImport(true);
    }

    private void verifyCancelImport(boolean stacked) throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            importStream(new InputStream() {
                @Override public int read() throws InterruptedIOException {
                    entered.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        throw new InterruptedIOException();
                    }
                    return -1;
                }
            });
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertFalse(find("从文件").isEnabled());
            StudioSession session = session();
            session.percent = 67;
            session.listener.run();
            ShadowLooper.idleMainLooper();
            TextView cancel = find("取消");
            assertTrue(cancel instanceof Button);
            TextView progress = find("67%");
            ProgressBar bar = visibleProgressBar(activity.findViewById(android.R.id.content));
            assertNotNull(bar);
            assertFalse(bar.isIndeterminate());
            Rect button = new Rect(), label = new Rect(), track = new Rect();
            assertTrue(cancel.getGlobalVisibleRect(button));
            assertTrue(progress.getGlobalVisibleRect(label));
            assertTrue(bar.getGlobalVisibleRect(track));
            float density = activity.getResources().getDisplayMetrics().density;
            assertTrue(button.width() >= Math.round(88 * density));
            assertTrue(button.height() >= Math.round(48 * density));
            int gap = Math.round(12 * density);
            if (stacked) {
                assertTrue(track.bottom + gap <= button.top);
            } else {
                assertTrue(Math.max(label.right, track.right) + gap <= button.left);
                assertTrue(label.top < button.bottom && track.bottom > button.top);
            }

            // Inspect synchronous feedback before draining the worker's completion callback.
            assertTrue(cancel.isEnabled());
            assertTrue(cancel.performClick());
            assertFalse(cancel.isEnabled());
            assertTrue(bar.isIndeterminate());
            assertEquals("正在停止，请稍候", progress.getText().toString());
            awaitSetup();
            assertFalse(cancel.isShown());
            assertTrue(find("1.39 GB").isEnabled());
        } finally {
            release.countDown();
        }
    }

    private static ProgressBar visibleProgressBar(View view) {
        if (view instanceof ProgressBar && view.isShown()) return (ProgressBar) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                ProgressBar bar = visibleProgressBar(group.getChildAt(i));
                if (bar != null) return bar;
            }
        }
        return null;
    }

    private StudioSession session() {
        return (StudioSession) activity.onRetainNonConfigurationInstance();
    }

    private void assertDocumentPicker(String type) {
        Intent intent = shadowOf(activity).getNextStartedActivity();
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.getAction());
        assertTrue(intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false));
        assertEquals(type, intent.getType());
    }

    private void importStream(InputStream stream) {
        Uri uri = Uri.parse("content://qa.local/model.bin");
        shadowOf(activity.getContentResolver()).registerInputStreamSupplier(uri, () -> stream);
        click("从文件");
        int request = shadowOf(activity).getNextStartedActivityForResult().requestCode;
        activity.onActivityResult(request, Activity.RESULT_OK, new Intent().setData(uri));
    }

    private void awaitSetup() throws InterruptedException {
        StudioSession session = session();
        for (int i = 0; i < 300 && session.busy(); i++) {
            Thread.sleep(10);
            ShadowLooper.idleMainLooper();
        }
        assertFalse(session.busy());
        assertFalse(session.ready);
        assertTrue(find("从文件").isEnabled());
        assertFalse(find("生成图片").isShown());
    }

    private void click(String label) {
        TextView view = find(label);
        assertTrue(label, view.isShown());
        assertTrue(label, view.isEnabled());
        assertTrue(label, view.performClick());
        ShadowLooper.idleMainLooper();
    }

    private TextView find(String label) {
        TextView found = match(activity.findViewById(android.R.id.content), label);
        assertNotNull(label, found);
        return found;
    }

    private static TextView match(View view, String label) {
        if (view instanceof TextView) {
            TextView text = (TextView) view;
            if (text.getText().toString().contains(label)) return text;
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = match(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }
}
