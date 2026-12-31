package com.llklkl.dreamlite;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import javax.imageio.ImageIO;

/** Real, offline, CPU integration test. Requires a verified, unpacked DLPK v1 directory. */
public final class PipelineSmoke {
    public static void main(String[] args) throws Exception {
        File model = new File(args[0]);
        File output = new File(args[1]);
        int size = Integer.parseInt(args[2]);
        Files.createDirectories(output.toPath());

        try {
            DreamPipeline.render(model, "a cup", null, size, 1L,
                    (message, percent) -> { throw new InterruptedException(); });
            throw new AssertionError("Cancellation was ignored");
        } catch (InterruptedException expected) {
            System.out.println("Cancellation OK");
        }
        boolean chinese = "zh".equalsIgnoreCase(System.getenv("DREAMLITE_PROMPT_LANG"));
        String prompt = chinese ? "木桌上有一个红色陶瓷马克杯，阳光从窗户照进来，特写照片"
                : "A red ceramic mug on a wooden table, sunlight from a window, close-up photograph";
        String edit = chinese ? "把杯子的颜色改成蓝色。" : "Change the color of the mug to blue.";
        int[] original = render(model, prompt, null, size, new File(output, "original.png"));
        int[] edited = render(model, edit, original, size, new File(output, "edited.png"));
        if (Arrays.equals(original, edited)) throw new AssertionError("Editing had no effect");
        System.out.println("Both inference modes completed. Inspect original.png and edited.png for quality.");
    }

    private static int[] render(File model, String prompt, int[] reference, int size, File target)
            throws Exception {
        int[] lastProgress = {-1};
        long start = System.nanoTime();
        int[] pixels = DreamPipeline.render(model, prompt, reference, size, 462L, (message, value) -> {
            if (value < lastProgress[0] || value > 100) throw new AssertionError("Bad progress");
            lastProgress[0] = value;
            System.out.printf("%5.1fs %3d%% %s%n", (System.nanoTime() - start) * 1e-9, value, message);
        });
        if (lastProgress[0] != 100 || pixels.length != size * size)
            throw new AssertionError("Incomplete output");
        int min = 255, max = 0;
        for (int argb : pixels) {
            if ((argb >>> 24) != 255) throw new AssertionError("Unexpected transparency");
            int brightness = ((argb & 255) + (argb >>> 8 & 255) + (argb >>> 16 & 255)) / 3;
            min = Math.min(min, brightness);
            max = Math.max(max, brightness);
        }
        if (max - min < 20) throw new AssertionError("Image has too little contrast");
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, size, size, pixels, 0, size);
        if (!ImageIO.write(image, "png", target)) throw new AssertionError("Cannot encode PNG");
        return pixels;
    }
}
