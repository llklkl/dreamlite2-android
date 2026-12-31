package com.llklkl.dreamlite;

import ai.onnxruntime.OnnxJavaType;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtProvider;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.OrtSession.Result;
import ai.onnxruntime.OrtSession.SessionOptions;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.logging.Logger;
import static java.util.Collections.singletonMap;

/**
 * Local WebGPU or CPU inference for Tommyksjw82/DreamLite2-mobile-android-onnx, DLPK v1.
 * All image arrays are square, row-major ARGB. No Android or network dependencies.
 */
final class DreamPipeline {
    interface Progress {
        void update(String message, int percent) throws InterruptedException;
    }

    interface Attempt {
        int[] run(boolean webGpu) throws Exception;
    }

    static final class Output {
        final int[] pixels;
        // WebGPU was enabled for this run. ORT may still place individual nodes on CPU.
        final boolean webGpu;

        private Output(int[] pixels, boolean webGpu) {
            this.pixels = pixels;
            this.webGpu = webGpu;
        }
    }

    private static final int TEXT_WIDTH = 1024;
    private static final int STEPS = 4;
    private static final int STRIP = 256; // Output rows per VAE invocation, excluding overlap.
    private static final Set<String> SKIPS = new LinkedHashSet<>(
            Arrays.asList("a0", "a1", "a2", "b0", "b1", "b2"));

    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final SessionOptions options;
    private final File dir;
    private final Progress progress;
    private final int side;
    private final int latentSide;

    private DreamPipeline(File dir, int side, SessionOptions options, Progress progress) {
        this.dir = dir;
        this.side = side;
        this.latentSide = side / 8;
        this.options = options;
        this.progress = progress;
    }

    static void checkSize(int size) {
        if (size != 512 && size != 768 && size != 1024)
            throw new IllegalArgumentException("仅支持 512、768 和 1024 像素");
    }

    static int[] render(File dir, String prompt, int[] reference, int size, long seed,
                        Progress progress) throws Exception {
        return render(dir, prompt, reference, size, seed, false, progress).pixels;
    }

    static Output render(File dir, String prompt, int[] reference, int size, long seed,
                         boolean preferGpu, Progress progress) throws Exception {
        checkSize(size);
        if (reference != null && reference.length != size * size)
            throw new IllegalArgumentException("参考图尺寸不匹配");
        if (prompt == null || prompt.trim().isEmpty())
            throw new IllegalArgumentException("请输入提示词");
        return runWithFallback(preferGpu, progress, webGpu -> {
            if (webGpu && !OrtEnvironment.getAvailableProviders().contains(OrtProvider.WEBGPU))
                throw new UnsupportedOperationException("WebGPU 不可用");
            // All sessions and options are closed before a retry. Start from the same
            // seed and original image so no partial GPU output can leak into the CPU run.
            try (SessionOptions options = new SessionOptions()) {
                options.setCPUArenaAllocator(false);
                options.setMemoryPatternOptimization(false);
                options.setIntraOpNumThreads(Math.min(6, Runtime.getRuntime().availableProcessors()));
                if (webGpu) options.addWebGPU(Collections.emptyMap());
                DreamPipeline pipeline = new DreamPipeline(dir, size, options, progress);
                return pipeline.run(prompt, reference, seed);
            }
        });
    }

    static Output runWithFallback(boolean preferGpu, Progress progress, Attempt attempt)
            throws Exception {
        checkCancellation();
        if (!preferGpu) return new Output(attempt.run(false), false);
        try {
            return new Output(attempt.run(true), true);
        } catch (OrtException | UnsupportedOperationException | IllegalStateException
                 | ArithmeticException | LinkageError gpuFailure) {
            checkCancellation();
            String reason = gpuFailure.getClass().getSimpleName();
            if (gpuFailure instanceof OrtException) {
                OrtException.OrtErrorCode code = ((OrtException) gpuFailure).getCode();
                switch (code) {
                    case ORT_MODEL_LOAD_CANCELED:
                    case ORT_NO_SUCHFILE:
                    case ORT_NO_MODEL:
                    case ORT_INVALID_PROTOBUF:
                        throw gpuFailure;
                    default:
                        reason = code.name();
                }
            }
            // Do not log prompts, paths or tensor data from native exceptions.
            Logger.getLogger(DreamPipeline.class.getName()).warning("WebGPU -> CPU: " + reason);
            progress.update("GPU 加速不可用，已切换到 CPU", 0);
            checkCancellation();
            try {
                return new Output(attempt.run(false), false);
            } catch (Exception | LinkageError cpuFailure) {
                if (cpuFailure != gpuFailure) cpuFailure.addSuppressed(gpuFailure);
                throw cpuFailure;
            }
        }
    }

    private int[] run(String prompt, int[] reference, long seed) throws Exception {
        env.setTelemetry(false);
        report("正在解析提示词", 1);
        FloatBuffer latent;
        try (OnnxTensor condition = encodeText(prompt, reference != null);
             OnnxTensor image = reference == null ? null : encodeReference(reference)) {
            report("正在加载绘图模型", 18);
            latent = sample(condition, image, seed);
        }
        report("正在解码图像", 88);
        int[] result = decode(latent);
        report("图像已生成", 100);
        return result;
    }

    private static void checkCancellation() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }

    private void report(String message, int percent) throws InterruptedException {
        checkCancellation();
        progress.update(message, percent);
    }

    private OrtSession open(String graph) throws OrtException, InterruptedException {
        checkCancellation();
        return env.createSession(new File(dir, graph + ".onnx").getAbsolutePath(), options);
    }

    private static FloatBuffer allocate(int count) {
        return ByteBuffer.allocateDirect(count * Float.BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    private OnnxTensor tensor(FloatBuffer data, long... shape) throws OrtException {
        return OnnxTensor.createTensor(env, data, shape);
    }

    private OnnxTensor rgbTensor(ByteBuffer bytes, int rows) throws OrtException {
        return OnnxTensor.createTensor(env, bytes, new long[]{1, rows, side, 3}, OnnxJavaType.UINT8);
    }

    private OnnxTensor latentTensor(FloatBuffer data) throws OrtException {
        return tensor(data, 1, 32, latentSide, latentSide);
    }

    private OnnxTensor encodeText(String prompt, boolean edit) throws Exception {
        long[] ids = DreamTokenizer.encode(dir, prompt, edit);
        int skip = DreamTokenizer.drop(dir, edit);
        if (skip < 0 || skip >= ids.length || ids.length > 300)
            throw new IllegalArgumentException("模型提示词模板不匹配");
        FloatBuffer embeddings = allocate(ids.length * TEXT_WIDTH);
        // embed.bin contains one little-endian float scale and 1024 signed bytes per token.
        ByteBuffer row = ByteBuffer.allocate(Float.BYTES + TEXT_WIDTH).order(ByteOrder.LITTLE_ENDIAN);
        try (RandomAccessFile table = new RandomAccessFile(new File(dir, "embed.bin"), "r")) {
            for (long id : ids) {
                table.seek(id * row.capacity());
                table.readFully(row.array());
                float scale = row.getFloat(0);
                for (int i = Float.BYTES; i < row.capacity(); i++) embeddings.put(scale * row.get(i));
            }
        }
        embeddings.flip();
        report("正在编码提示词", 4);
        FloatBuffer hidden = allocate(embeddings.remaining());
        try (OrtSession text = open("text");
             OnnxTensor input = tensor(embeddings, 1, ids.length, TEXT_WIDTH);
             OnnxTensor output = tensor(hidden, 1, ids.length, TEXT_WIDTH)) {
            text.run(singletonMap("emb", input), singletonMap("h", output)).close();
        }
        hidden.position(skip * TEXT_WIDTH);
        return tensor(hidden.slice(), 1, ids.length - skip, TEXT_WIDTH);
    }

    // Copy a band of a [1, 64, height, width] feature map without transposing channels.
    private static void copyRows(FloatBuffer src, int srcRow, FloatBuffer dst, int dstRow,
                                 int width, int rows) {
        int inPlane = src.remaining() / 64;
        int outPlane = dst.remaining() / 64;
        FloatBuffer in = src.duplicate(), out = dst.duplicate();
        for (int channel = 0; channel < 64; channel++) {
            int start = channel * inPlane + srcRow * width;
            in.limit(start + rows * width);
            in.position(start);
            out.position(channel * outPlane + dstRow * width);
            out.put(in);
        }
    }

    private OnnxTensor encodeReference(int[] argb) throws Exception {
        // Run the high-resolution convolutions in overlapping strips. Only the
        // interior of each strip is valid; discard its convolution boundaries.
        final int border = 80;
        FloatBuffer features = allocate(64 * latentSide * latentSide);
        FloatBuffer tile = allocate(64 * latentSide * ((STRIP + 2 * border) / 8));
        ByteBuffer rgb = ByteBuffer.allocateDirect(side * (STRIP + 2 * border) * 3);
        report("正在读取参考图", 9);
        try (OrtSession encoder = open("enc0")) {
            for (int y = 0; y < side; y += STRIP) {
                report("正在编码参考图", 10 + 7 * y / side);
                int top = Math.max(0, y - border);
                int bottom = Math.min(side, y + STRIP + border);
                int height = bottom - top;
                rgb.clear();
                for (int i = top * side; i < bottom * side; i++) {
                    int color = argb[i];
                    rgb.put((byte) (color >>> 16)).put((byte) (color >>> 8)).put((byte) color);
                }
                rgb.flip();
                tile.limit(64 * latentSide * (height / 8));
                try (OnnxTensor input = rgbTensor(rgb, height);
                     OnnxTensor output = tensor(tile, 1, 64, height / 8, latentSide)) {
                    encoder.run(singletonMap("rgb", input), singletonMap("f", output)).close();
                }
                copyRows(tile, (y - top) / 8, features, y / 8, latentSide, STRIP / 8);
            }
        }
        FloatBuffer encoded = allocate(32 * latentSide * latentSide);
        try (OrtSession project = open("enc1");
             OnnxTensor input = tensor(features, 1, 64, latentSide, latentSide);
             OnnxTensor output = latentTensor(encoded)) {
            project.run(singletonMap("f", input), singletonMap("lat", output)).close();
        }
        return latentTensor(encoded);
    }

    // Flow-matching schedule: shift depends on the number of 16x16 patches.
    private float sigma(int step) {
        int patches = (side / 16) * (side / 16);
        double shift = 0.5 + 0.65 * (patches - 256) / 3840;
        return (float) ((STEPS - step) / (STEPS - step + step * Math.exp(-shift)));
    }

    private FloatBuffer sample(OnnxTensor condition, OnnxTensor reference, long seed)
            throws Exception {
        Random random = new Random(seed);
        FloatBuffer state = allocate(32 * latentSide * latentSide);
        for (int i = 0; i < state.capacity(); i++) state.put(i, (float) random.nextGaussian());
        FloatBuffer velocity = allocate(state.capacity());
        Tokens tokens = new Tokens(reference != null);
        try (OrtSession down = open("down");
             OrtSession mid = open("mid");
             OrtSession up = open("up");
             OnnxTensor current = latentTensor(state);
             OnnxTensor derivative = latentTensor(velocity)) {
            for (int i = 0; i < STEPS; i++) {
                int percent = 20 + 17 * i;
                String status = "正在绘制 · " + (i + 1) + " / " + STEPS;
                report(status, percent);
                float sigma = sigma(i);
                try (OnnxTensor time = tensor(FloatBuffer.wrap(new float[]{1000 * sigma}), 1);
                     Result skips = tokens.write(down, current, time, 0)) {
                    if (reference != null) {
                        report(status, percent + 2);
                        tokens.write(down, reference, time, 1).close();
                    }
                    report(status, percent + 4);
                    try (Result mixed = tokens.mix(mid, condition, time)) {
                        report(status, percent + 14);
                        Map<String, OnnxTensor> inputs = new HashMap<>();
                        inputs.put("x", (OnnxTensor) mixed.get("y").get());
                        inputs.put("t", time);
                        for (String name : SKIPS) inputs.put(name, (OnnxTensor) skips.get(name).get());
                        up.run(inputs, singletonMap("v", derivative)).close();
                    }
                }
                float dt = sigma(i + 1) - sigma;
                for (int j = 0; j < state.capacity(); j++) {
                    float next = state.get(j) + dt * velocity.get(j);
                    if (!Float.isFinite(next)) throw new ArithmeticException("推理结果出现非有限值");
                    state.put(j, next);
                }
            }
        }
        return state;
    }

    /**
     * Write the two down-projections directly into consecutive regions of the
     * same buffers. The transformer sees one sequence, target before reference.
     */
    private final class Tokens {
        final int perImage = (side / 32) * (side / 32);
        final int count;
        final FloatBuffer vectors, cos, sin;

        Tokens(boolean editing) {
            count = perImage * (editing ? 2 : 1);
            vectors = allocate(count * 1152);
            cos = allocate(count * 32);
            sin = allocate(count * 32);
        }

        FloatBuffer region(FloatBuffer data, int slot, int width) {
            int length = perImage * width;
            FloatBuffer view = data.duplicate();
            view.position(slot * length);
            view.limit((slot + 1) * length);
            return view.slice();
        }

        Result write(OrtSession down, OnnxTensor image, OnnxTensor time, int slot)
                throws OrtException {
            try (OnnxTensor index = OnnxTensor.createTensor(env,
                        LongBuffer.wrap(new long[]{slot}), new long[]{1});
                 OnnxTensor x = tensor(region(vectors, slot, 1152), 1, perImage, 1152);
                 OnnxTensor rc = tensor(region(cos, slot, 32), perImage, 32);
                 OnnxTensor rs = tensor(region(sin, slot, 32), perImage, 32)) {
                Map<String, OnnxTensor> inputs = new HashMap<>();
                inputs.put("lat", image);
                inputs.put("t", time);
                inputs.put("slot", index);
                Map<String, OnnxTensor> pinned = new HashMap<>();
                pinned.put("x", x);
                pinned.put("rc", rc);
                pinned.put("rs", rs);
                return down.run(inputs, slot == 0 ? SKIPS : Collections.emptySet(), pinned);
            }
        }

        Result mix(OrtSession mid, OnnxTensor condition, OnnxTensor time) throws OrtException {
            try (OnnxTensor x = tensor(vectors, 1, count, 1152);
                 OnnxTensor rc = tensor(cos, count, 32);
                 OnnxTensor rs = tensor(sin, count, 32)) {
                Map<String, OnnxTensor> inputs = new HashMap<>();
                inputs.put("x", x);
                inputs.put("cos", rc);
                inputs.put("sin", rs);
                inputs.put("cond", condition);
                inputs.put("t", time);
                return mid.run(inputs);
            }
        }
    }

    private int[] decode(FloatBuffer state) throws Exception {
        final int width = side / 4;
        final int border = 64;
        FloatBuffer features = allocate(64 * width * width);
        try (OrtSession project = open("dec0");
             OnnxTensor input = latentTensor(state);
             OnnxTensor output = tensor(features, 1, 64, width, width)) {
            project.run(singletonMap("lat", input), singletonMap("f", output)).close();
        }
        FloatBuffer tile = allocate(64 * width * ((STRIP + 2 * border) / 4));
        ByteBuffer rgb = ByteBuffer.allocateDirect(side * (STRIP + 2 * border) * 3);
        int[] pixels = new int[side * side];
        try (OrtSession decoder = open("dec1")) {
            for (int y = 0; y < side; y += STRIP) {
                report("正在还原像素", 90 + 10 * y / side);
                int top = Math.max(0, y - border);
                int height = Math.min(side, y + STRIP + border) - top;
                tile.limit(64 * width * (height / 4));
                copyRows(features, top / 4, tile, 0, width, height / 4);
                rgb.clear();
                rgb.limit(side * height * 3);
                try (OnnxTensor input = tensor(tile, 1, 64, height / 4, width);
                     OnnxTensor output = rgbTensor(rgb, height)) {
                    decoder.run(singletonMap("f", input), singletonMap("rgb", output)).close();
                }
                rgb.position((y - top) * side * 3);
                for (int i = y * side; i < (y + STRIP) * side; i++) {
                    pixels[i] = 0xff000000 | (rgb.get() & 255) << 16
                            | (rgb.get() & 255) << 8 | (rgb.get() & 255);
                }
            }
        }
        return pixels;
    }
}
