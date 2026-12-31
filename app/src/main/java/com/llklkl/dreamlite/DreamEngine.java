package com.llklkl.dreamlite;

import android.graphics.Bitmap;
import android.system.Os;
import java.io.File;

/** Android adapter. Input ownership stays with the caller. Run on a worker thread. */
public final class DreamEngine {
    private DreamEngine() {}

    public interface Progress {
        void update(String message, int percent) throws InterruptedException;
    }

    public static Bitmap generate(File dir, String prompt, Bitmap reference, int size,
                                  long seed, Progress progress) throws Exception {
        // Disable telemetry before the first native library initialization.
        Os.setenv("ORT_DISABLE_TELEMETRY", "1", true);
        DreamPipeline.checkSize(size);
        int[] source = reference == null ? null : squarePixels(reference, size);
        int[] pixels = DreamPipeline.render(dir, prompt, source, size, seed, progress::update);
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888);
    }

    private static int[] squarePixels(Bitmap source, int size) {
        int w = source.getWidth(), h = source.getHeight();
        int edge = Math.min(w, h);
        Bitmap square = Bitmap.createBitmap(source, (w - edge) / 2, (h - edge) / 2, edge, edge);
        try {
            Bitmap scaled = Bitmap.createScaledBitmap(square, size, size, true);
            try {
                int[] pixels = new int[size * size];
                scaled.getPixels(pixels, 0, size, 0, 0, size, size);
                return pixels;
            } finally {
                if (scaled != square) scaled.recycle();
            }
        } finally {
            if (square != source) square.recycle();
        }
    }
}
