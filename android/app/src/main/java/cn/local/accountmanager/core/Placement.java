package cn.local.accountmanager.core;

import java.util.*;

public record Placement(Category group, List<Category> tags) {
    public static final Placement EMPTY = new Placement(null, Collections.emptyList());
    public Placement {
        tags = Collections.unmodifiableList(new ArrayList<>(tags));
        if ((group != null && !group.group()) || tags.size() > Category.PER_RECORD ||
                tags.stream().anyMatch(t -> t == null || t.group()) ||
                tags.stream().map(Category::id).distinct().count() != tags.size())
            throw new IllegalArgumentException("每个账号可选一个分组和最多 5 个不同的标签。");
    }
    public String groupId() { return group == null ? "" : group.id(); }
    public String groupName() { return group == null ? "未分组" : group.name(); }
    public boolean has(String id) { return groupId().equals(id) || tags.stream().anyMatch(t -> t.id().equals(id)); }
    public boolean empty() { return group == null && tags.isEmpty(); }
    public Placement resolve(Catalog catalog, String removing) {
        Category folder = group == null || group.id().equals(removing) ? null : catalog.require(group.id(), true);
        List<Category> kept = new ArrayList<>();
        for (Category t : tags) if (!t.id().equals(removing)) kept.add(catalog.require(t.id(), false));
        return new Placement(folder, kept);
    }
}
