import com.llklkl.dreamlite.DreamTokenizer;

import java.io.File;
import java.util.Arrays;

/**
 * Run on a JVM with org.json on the classpath. The argument is the directory
 * containing the unpacked Android v1 prompt.json and vocab.bin.
 */
public final class DreamTokenizerTest {
    private static final long[] SUFFIX = {248046, 198, 248045, 74455, 198};

    private static void verify(File dir, boolean edit, String text, long... expected)
            throws Exception {
        long[] ids = DreamTokenizer.encode(dir, text, edit);
        int skip = DreamTokenizer.drop(dir, edit);
        if (skip != (edit ? 64 : 34) || ids[0] != 248045 || ids[skip - 2] != 846) {
            throw new AssertionError("Wrong prompt prefix");
        }
        int end = ids.length - SUFFIX.length;
        if (!Arrays.equals(SUFFIX, Arrays.copyOfRange(ids, end, ids.length))) {
            throw new AssertionError("Lost prompt suffix");
        }
        if (!Arrays.equals(expected, Arrays.copyOfRange(ids, skip, end))) {
            throw new AssertionError("Unexpected token IDs for " + text + ": " + Arrays.toString(ids));
        }
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        // Expected body IDs from ByteDance/DreamLite2, DreamLite2-mobile/tokenizer.
        verify(dir, false, "A red kite above a quiet lake, watercolor.",
                32, 2438, 94736, 3294, 264, 11012, 21128, 11, 2919, 3313, 13);
        verify(dir, true, "Change the wooden door to blue.", 3936, 279, 21664, 5817, 310, 6105, 13);
        verify(dir, false, "It's 2026!  Café\ncat 🐈",
                2064, 579, 220, 17, 15, 17, 21, 0, 220, 63457, 198, 4466, 10838, 238, 230);
        verify(dir, true, "cafe\u0301", 895, 56868);
        for (boolean edit : new boolean[]{false, true}) {
            long[] digits = new long[edit ? 231 : 261];
            Arrays.fill(digits, 16);
            verify(dir, edit, "1".repeat(350), digits);
        }
        System.out.println("DreamTokenizer tests passed");
    }
}
