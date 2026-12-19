package cn.local.accountmanager.core;

import java.text.Normalizer;
import java.util.UUID;

/** Immutable item. A color of -1 is a group, 0 to 4 are tag palette indices. */
public record Category(String id, String name, int color) {
    public static final int GROUP_LIMIT = 8, TAG_LIMIT = 20, PER_RECORD = 5, COLORS = 5;
    public Category {
        if (id == null || !UUID.fromString(id).toString().equals(id) || id.equals(new UUID(0, 0).toString())
                || color < -1 || color >= COLORS) throw new IllegalArgumentException("分类标识或颜色无效。");
        boolean group = color < 0;
        int limit = group ? 16 : 12;
        if (name == null || name.codePoints().anyMatch(c -> Character.isISOControl(c) || c == 0x2028 || c == 0x2029
                || (c >= 0xd800 && c <= 0xdfff))) throw new IllegalArgumentException("分类名称不能包含控制字符或无效字符。");
        name = trim(name);
        if (name.isEmpty() || name.length() > limit)
            throw new IllegalArgumentException((group ? "分组" : "标签") + "名称需为 1 至 " + limit + " 个字符。");
        String key = key(name);
        if (key.isEmpty() || (group ? key.equals("全部") || key.equals("未分组") : key.equals("无标签")))
            throw new IllegalArgumentException("该名称用于系统分类，请换一个名称。");
    }
    public boolean group() { return color < 0; }
    private static String trim(String value) {
        int a = 0, b = value.length();
        while (a < b && Base32.whitespace(value.charAt(a))) a++;
        while (a < b && Base32.whitespace(value.charAt(b - 1))) b--;
        return value.substring(a, b);
    }
    static String key(String text) {
        // Simple uppercase per code point, matching .NET's invariant, non-expanding casing.
        String s = trim(Normalizer.normalize(text, Normalizer.Form.NFKC));
        StringBuilder result = new StringBuilder();
        s.codePoints().forEach(c -> result.appendCodePoint(c == 0x131 ? c : Character.toUpperCase(c)));
        return result.toString();
    }
}
