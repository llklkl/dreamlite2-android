package com.llklkl.dreamlite;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Byte-level BPE for the DreamLite2 Mobile Android v1 model pack. */
public final class DreamTokenizer {
    private DreamTokenizer() {}

    private static final int MAX_TOKENS = 300;
    // DreamLite2-mobile/tokenizer/tokenizer.json, split before encoding UTF-8.
    private static final Pattern SPLIT = Pattern.compile(
            "(?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\\r\\n\\p{L}\\p{N}]?[\\p{L}\\p{M}]+|\\p{N}"
            + "| ?[^\\s\\p{L}\\p{M}\\p{N}]+[\\r\\n]*|\\s*[\\r\\n]+|\\s+(?!\\S)|\\s+");

    private static JSONObject template(File dir, boolean edit) throws Exception {
        byte[] json = Files.readAllBytes(new File(dir, "prompt.json").toPath());
        return new JSONObject(new String(json, StandardCharsets.UTF_8))
                .getJSONObject(edit ? "edit" : "t2i");
    }

    public static int drop(File dir, boolean edit) throws Exception {
        return template(dir, edit).getInt("drop");
    }

    public static long[] encode(File dir, String prompt, boolean edit) throws Exception {
        JSONObject config = template(dir, edit);
        JSONArray prefix = config.getJSONArray("pre");
        JSONArray suffix = config.getJSONArray("post");
        int limit = MAX_TOKENS - suffix.length();
        if (prefix.length() >= limit || config.getInt("drop") != prefix.length()) {
            throw new IOException("模型提示词模板损坏");
        }
        long[] result = new long[MAX_TOKENS];
        int count = 0;
        for (int i = 0; i < prefix.length(); i++) result[count++] = prefix.getLong(i);

        Vocabulary vocab = new Vocabulary(new File(dir, "vocab.bin"));
        Matcher words = SPLIT.matcher(Normalizer.normalize(prompt, Normalizer.Form.NFC));
        while (count < limit && words.find()) {
            byte[] word = words.group().getBytes(StandardCharsets.UTF_8);
            count = vocab.append(word, result, count, limit);
        }
        for (int i = 0; i < suffix.length(); i++) result[count++] = suffix.getLong(i);
        return Arrays.copyOf(result, count);
    }

    // Keep one byte array and primitive indexes instead of allocating 248k strings.
    // vocab.bin contains a little-endian u32 count and u16-length-prefixed byte strings.
    private static final class Vocabulary {
        private final byte[] data;
        private final int[] offset;
        private final int[] table;

        Vocabulary(File file) throws IOException {
            data = Files.readAllBytes(file.toPath());
            if (data.length < 4) throw invalid();
            int count = length(0) | (length(2) << 16);
            if (count != 248044) throw invalid();
            offset = new int[count];
            table = new int[1 << 19];
            int cursor = 4;
            for (int id = 0; id < count; id++) {
                if (cursor + 2 > data.length) throw invalid();
                int size = length(cursor);
                if (size == 0 || cursor + 2 + size > data.length) throw invalid();
                offset[id] = cursor;
                int slot = hash(data, cursor + 2, size);
                while (table[slot] != 0) slot = (slot + 1) & (table.length - 1);
                table[slot] = id + 1;
                cursor += 2 + size;
            }
            if (cursor != data.length) throw invalid();
        }

        private static IOException invalid() {
            return new IOException("模型词表损坏或版本不兼容");
        }

        private int length(int pos) {
            return (data[pos] & 255) | ((data[pos + 1] & 255) << 8);
        }

        private int hash(byte[] bytes, int start, int size) {
            int h = 1;
            for (int i = start; i < start + size; i++) h = 31 * h + bytes[i];
            return (h ^ (h >>> 16)) & (table.length - 1);
        }

        private int lookup(byte[] bytes, int start, int size) {
            int slot = hash(bytes, start, size);
            while (table[slot] != 0) {
                int id = table[slot] - 1;
                int pos = offset[id];
                if (length(pos) == size) {
                    int i = 0;
                    while (i < size && data[pos + 2 + i] == bytes[start + i]) i++;
                    if (i == size) return id;
                }
                slot = (slot + 1) & (table.length - 1);
            }
            return -1;
        }

        int append(byte[] word, long[] out, int count, int limit) throws IOException {
            // Each token starts as a single byte. Merge the leftmost pair of
            // lowest rank until none remain. IDs are merge ranks in this pack.
            int n = word.length;
            int[] boundaries = new int[n + 1];
            for (int i = 0; i <= n; i++) boundaries[i] = i;
            while (n > 1) {
                int best = Integer.MAX_VALUE;
                int cut = -1;
                for (int i = 1; i < n; i++) {
                    int start = boundaries[i - 1];
                    int rank = lookup(word, start, boundaries[i + 1] - start);
                    if (rank >= 0 && rank < best) {
                        best = rank;
                        cut = i;
                    }
                }
                if (cut < 0) break;
                System.arraycopy(boundaries, cut + 1, boundaries, cut, n - cut);
                n--;
            }
            for (int i = 0; i < n && count < limit; i++) {
                int id = lookup(word, boundaries[i], boundaries[i + 1] - boundaries[i]);
                if (id < 0) throw invalid();
                out[count++] = id;
            }
            return count;
        }
    }
}
