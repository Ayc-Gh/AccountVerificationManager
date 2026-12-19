package cn.local.accountmanager.core;

import java.util.*;

/** Ordered catalog. Mutate a private copy, publish only after the encrypted write commits. */
public final class Catalog {
    private final List<Category> items = new ArrayList<>();
    public List<Category> items() { return Collections.unmodifiableList(items); }
    public List<Category> items(boolean groups) {
        List<Category> result = new ArrayList<>();
        for (Category c : items) if (c.group() == groups) result.add(c);
        return result;
    }
    public Catalog copy() { Catalog c = new Catalog(); c.items.addAll(items); return c; }
    public Category find(String id) {
        for (Category c : items) if (c.id().equals(id)) return c;
        return null;
    }
    public Category require(String id, boolean group) {
        Category c = find(id);
        if (c == null || c.group() != group) throw new IllegalArgumentException("分类已变更或引用无效，请刷新后重试。");
        return c;
    }
    private Category named(Category item) {
        String key = Category.key(item.name());
        for (Category c : items) if (c.group() == item.group() && key.equals(Category.key(c.name()))) return c;
        return null;
    }
    public Category create(boolean group, String name) {
        Category c = new Category(UUID.randomUUID().toString(), name, group ? -1 : items(false).size() % Category.COLORS);
        add(c);
        return c;
    }
    public void add(Category c) {
        if (find(c.id()) != null || named(c) != null) throw new IllegalArgumentException("分类标识或名称重复。");
        if (items(c.group()).size() >= (c.group() ? Category.GROUP_LIMIT : Category.TAG_LIMIT))
            throw new IllegalArgumentException(c.group() ? "最多创建 8 个分组。" : "最多创建 20 个标签。");
        items.add(c);
    }
    public void change(Category expected, String name) {
        int index = items.indexOf(expected);
        if (index < 0) throw new IllegalArgumentException("分类已变更，请刷新后重试。");
        if (name == null) { items.remove(index); return; }
        Category updated = new Category(expected.id(), name, expected.color());
        Category other = named(updated);
        if (other != null && !other.id().equals(expected.id())) throw new IllegalArgumentException("已有同名分类，请换一个名称。");
        items.set(index, updated);
    }
    private Category merge(Category item) {
        if (item == null) return null;
        Category existing = named(item);
        if (existing != null) return existing;
        Category result = new Category(UUID.randomUUID().toString(), item.name(), item.color());
        add(result);
        return result;
    }
    public Placement importPlacement(Placement incoming) {
        Category group = merge(incoming.group());
        List<Category> tags = new ArrayList<>();
        for (Category t : incoming.tags()) tags.add(merge(t));
        return new Placement(group, tags);
    }
    public static Catalog referenced(List<HistoryEntry> entries) {
        Catalog catalog = new Catalog();
        for (HistoryEntry e : entries) {
            Placement p = e.placement;
            if (p.group() != null && catalog.find(p.groupId()) == null) catalog.add(p.group());
            for (Category tag : p.tags()) if (catalog.find(tag.id()) == null) catalog.add(tag);
            if (!p.equals(p.resolve(catalog, null))) throw new IllegalArgumentException("所选记录的分类状态不一致。");
        }
        return catalog;
    }
}
