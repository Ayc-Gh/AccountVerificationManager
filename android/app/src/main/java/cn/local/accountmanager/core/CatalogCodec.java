package cn.local.accountmanager.core;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** v5 / AVMX0002 suffix. Counts, colors, UTF-8 byte lengths and one-based references
 * are unsigned bytes. Zero is reserved for the ungrouped scope. */
final class CatalogCodec {
    private CatalogCodec() {}
    private static void text(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 255) throw new IOException("分类字段过长。");
        out.writeByte(bytes.length);
        out.write(bytes);
    }
    private static String text(DataInputStream in) throws IOException {
        byte[] b = new byte[in.readUnsignedByte()];
        in.readFully(b);
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString();
    }
    static void write(DataOutputStream out, Catalog catalog, List<HistoryEntry> entries) throws IOException {
        List<Category> items = catalog.items();
        out.writeByte(items.size());
        for (Category item : items) {
            out.writeByte(item.group() ? 255 : item.color());
            text(out, item.id());
            text(out, item.name());
        }
        for (HistoryEntry e : entries) {
            Placement p = e.placement;
            if (!p.equals(p.resolve(catalog, null))) throw new IOException("分类已变化，请重新选择。");
            out.writeByte(p.group() == null ? 0 : items.indexOf(p.group()) + 1);
            out.writeByte(p.tags().size());
            for (Category tag : p.tags()) out.writeByte(items.indexOf(tag) + 1);
        }
    }
    private static Category ref(List<Category> items, int n) throws IOException {
        if (n < 1 || n > items.size()) throw new IOException("分类引用无效。");
        return items.get(n - 1);
    }
    static Catalog read(DataInputStream in, List<HistoryEntry> entries, boolean transfer) throws IOException {
        Catalog catalog = new Catalog();
        int count = in.readUnsignedByte();
        if (count > Category.GROUP_LIMIT + Category.TAG_LIMIT) throw new IOException("分类数量过多。");
        for (int i = 0; i < count; i++) {
            int color = in.readUnsignedByte();
            String id = text(in), name = text(in);
            Category c = new Category(id, name, color == 255 ? -1 : color);
            if (!name.equals(c.name())) throw new IOException("分类名称格式无效。");
            catalog.add(c);
        }
        List<Category> items = catalog.items();
        for (int i = 0; i < entries.size(); i++) {
            int g = in.readUnsignedByte(), n = in.readUnsignedByte();
            if (n > Category.PER_RECORD) throw new IOException("单条记录的标签过多。");
            List<Category> tags = new ArrayList<>();
            for (int j = 0; j < n; j++) tags.add(ref(items, in.readUnsignedByte()));
            entries.set(i, entries.get(i).withPlacement(new Placement(g == 0 ? null : ref(items, g), tags)));
        }
        if (transfer && Catalog.referenced(entries).items().size() != count) throw new IOException("文件含未引用的分类。");
        return catalog;
    }
}
