package com.llklkl.dreamlite;

import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtException.OrtErrorCode;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/** Exercise backend selection without loading native libraries or a model. */
public class DreamPipelineTest {
    private final List<String> attempts = new ArrayList<>();
    private final List<String> messages = new ArrayList<>();
    private final int[] pixels = {0xffabcdef};

    private DreamPipeline.Output run(boolean preferGpu, DreamPipeline.Attempt attempt) throws Exception {
        return DreamPipeline.runWithFallback(preferGpu, (message, percent) -> messages.add(message),
                webGpu -> {
                    attempts.add(webGpu ? "GPU" : "CPU");
                    return attempt.run(webGpu);
                });
    }

    @Test public void gpuSuccessSkipsCpu() throws Exception {
        DreamPipeline.Output result = run(true, gpu -> pixels);
        assertEquals(List.of("GPU"), attempts);
        assertTrue(result.webGpu);
        assertSame(pixels, result.pixels);
    }

    @Test public void disabledGpuUsesOnlyCpu() throws Exception {
        DreamPipeline.Output result = run(false, gpu -> pixels);
        assertEquals(List.of("CPU"), attempts);
        assertFalse(result.webGpu);
        assertSame(pixels, result.pixels);
    }

    private void assertFallback(Exception failure) throws Exception {
        DreamPipeline.Output result = run(true, gpu -> {
            if (gpu) throw failure;
            return pixels;
        });
        assertEquals(List.of("GPU", "CPU"), attempts);
        assertTrue(messages.stream().anyMatch(text -> text.contains("CPU")));
        assertFalse(result.webGpu);
        assertSame(pixels, result.pixels);
    }

    @Test public void unavailableGpuFallsBack() throws Exception {
        assertFallback(new UnsupportedOperationException("WebGPU unavailable"));
    }

    @Test public void gpuInitializationFailureFallsBack() throws Exception {
        assertFallback(new OrtException(OrtErrorCode.ORT_EP_FAIL, "Could not initialize adapter"));
    }

    @Test public void missingGpuNativeLibraryFallsBack() throws Exception {
        DreamPipeline.Output result = run(true, gpu -> {
            if (gpu) throw new UnsatisfiedLinkError("Missing GPU library");
            return pixels;
        });
        assertEquals(List.of("GPU", "CPU"), attempts);
        assertFalse(result.webGpu);
        assertSame(pixels, result.pixels);
    }

    @Test public void deviceLossDuringInferenceFallsBack() throws Exception {
        assertFallback(new OrtException(OrtErrorCode.ORT_DEVICE_RESET, "Device lost"));
    }

    @Test public void nonFiniteGpuOutputFallsBack() throws Exception {
        assertFallback(new ArithmeticException("Non-finite output"));
    }

    private void assertNoRetry(Exception failure) {
        Exception actual = assertThrows(Exception.class, () -> run(true, gpu -> { throw failure; }));
        assertSame(failure, actual);
        assertEquals(List.of("GPU"), attempts);
    }

    @Test public void cancellationDoesNotRetry() {
        assertNoRetry(new InterruptedException());
    }

    @Test public void nativeLoadCancellationDoesNotRetry() {
        assertNoRetry(new OrtException(OrtErrorCode.ORT_MODEL_LOAD_CANCELED, "Canceled"));
    }

    @Test public void modelReadFailureDoesNotRetry() {
        assertNoRetry(new IOException("Cannot read vocabulary"));
    }

    @Test public void missingGraphDoesNotRetry() {
        assertNoRetry(new OrtException(OrtErrorCode.ORT_NO_SUCHFILE, "Missing graph"));
    }

    @Test public void vmMemoryExhaustionDoesNotRetry() {
        OutOfMemoryError failure = new OutOfMemoryError("Insufficient memory");
        assertSame(failure, assertThrows(OutOfMemoryError.class,
                () -> run(true, gpu -> { throw failure; })));
        assertEquals(List.of("GPU"), attempts);
    }

    @Test public void cancellationDuringGpuFailureTakesPriority() {
        try {
            assertThrows(InterruptedException.class, () -> run(true, gpu -> {
                Thread.currentThread().interrupt();
                throw new OrtException("Device lost");
            }));
            assertEquals(List.of("GPU"), attempts);
        } finally {
            Thread.interrupted();
        }
    }

    @Test public void cpuFailureStopsRetryingAndPreservesBothErrors() {
        OrtException device = new OrtException("Device lost");
        OrtException cpu = new OrtException("CPU failed");
        OrtException actual = assertThrows(OrtException.class, () -> run(true, gpu -> {
            throw gpu ? device : cpu;
        }));
        assertEquals(List.of("GPU", "CPU"), attempts);
        assertSame(cpu, actual);
        assertArrayEquals(new Throwable[]{device}, actual.getSuppressed());
    }
}
