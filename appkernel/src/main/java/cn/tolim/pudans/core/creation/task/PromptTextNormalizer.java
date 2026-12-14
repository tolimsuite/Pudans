package cn.tolim.pudans.core.creation.task;

import java.util.Locale;

// 归一化大小写、全半角和空白标点，并保留原文索引供风险片段定位。
final class PromptTextNormalizer {

    private PromptTextNormalizer() {}

    static Normalized normalize(String value) {
        var source = value == null ? "" : value;
        var normalized = new StringBuilder(source.length());
        var indexes = new int[source.length()];
        var length = 0;
        for (var index = 0; index < source.length(); index++) {
            var character = source.charAt(index);
            if (character >= 0xFF01 && character <= 0xFF5E) {
                character = (char) (character - 0xFEE0);
            } else if (character == 0x3000) {
                character = ' ';
            }
            character = Character.toLowerCase(character);
            if (!Character.isLetterOrDigit(character)) {
                continue;
            }
            normalized.append(character);
            indexes[length++] = index;
        }
        var trimmedIndexes = new int[length];
        System.arraycopy(indexes, 0, trimmedIndexes, 0, length);
        return new Normalized(normalized.toString(), trimmedIndexes);
    }

    static String normalizeToken(String value) {
        return normalize(value).text();
    }

    static String lower(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    record Normalized(String text, int[] originalIndexes) {}
}
