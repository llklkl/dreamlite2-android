package com.llklkl.dreamlite;

import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.SQLiteMode;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
public class InferenceSettingsTest {
    @Test public void gpuIsDefaultAndBothModesSharePersistentPreference() {
        try (ActivityController<MainActivity> first = Robolectric.buildActivity(MainActivity.class).setup()) {
            assertSelected(first.get(), true);
            assertTrue(button(first.get(), "仅 CPU").performClick());
            assertSelected(first.get(), false);
            assertTrue(button(first.get(), "单图编辑").performClick());
            assertSelected(first.get(), false);
        }
        try (ActivityController<MainActivity> second = Robolectric.buildActivity(MainActivity.class).setup()) {
            assertSelected(second.get(), false);
            assertTrue(button(second.get(), "GPU 优先").performClick());
            second.recreate();
            assertSelected(second.get(), true);
        }
    }

    private static void assertSelected(MainActivity activity, boolean gpu) {
        assertEquals(gpu, button(activity, "GPU 优先").isSelected());
        assertEquals(!gpu, button(activity, "仅 CPU").isSelected());
        assertEquals(gpu, ((StudioSession) activity.onRetainNonConfigurationInstance()).preferGpu());
    }

    private static View button(MainActivity activity, String label) {
        View button = find(activity.findViewById(android.R.id.content), label);
        assertNotNull(label, button);
        assertTrue(button.isShown());
        assertTrue(button.isEnabled());
        return button;
    }

    private static View find(View view, String label) {
        if (view instanceof TextView && label.contentEquals(((TextView) view).getText())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = find(group.getChildAt(i), label);
                if (child != null) return child;
            }
        }
        return null;
    }
}
