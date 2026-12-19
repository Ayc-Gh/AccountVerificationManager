package cn.local.accountmanager.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public final class HistoryModel {
    public static final int LIMIT = 10;
    private HistoryModel() {}
    public static List<HistoryEntry> record(List<HistoryEntry> old, AccountData data, boolean auto, long time) {
        return record(old, data, auto, time, 0);
    }
    public static boolean matches(HistoryEntry e, AccountData data) {
        return e.account.equals(data.account) && e.password.equals(data.password) && e.secret.equals(data.secret)
                && e.kind == data.kind && e.issuer.equals(data.issuer) && Objects.equals(e.otp, data.otp);
    }
    public static List<HistoryEntry> active(List<HistoryEntry> old, long now) {
        List<HistoryEntry> next = new ArrayList<>();
        for (HistoryEntry e : old) if (!e.expired(now)) next.add(e);
        return ordered(next);
    }
    private static List<HistoryEntry> ordered(List<HistoryEntry> old) {
        List<HistoryEntry> next = new ArrayList<>();
        for (HistoryEntry e : old) if (e.pinned) next.add(e);
        for (HistoryEntry e : old) if (!e.pinned) next.add(e);
        return next;
    }
    public static List<HistoryEntry> record(List<HistoryEntry> old, AccountData data, boolean auto, long time, long expires) {
        return record(old, data, auto, time, expires, "");
    }
    public static List<HistoryEntry> record(List<HistoryEntry> old, AccountData data, boolean auto, long time,
                                            long expires, String initialName) {
        return confirmedRecord(old, data, auto, time, expires, initialName, null, null, null);
    }
    private static List<HistoryEntry> save(List<HistoryEntry> old, AccountData data, boolean auto, long time,
                                           long expires, String initialName, HistoryEntry victim) {
        List<HistoryEntry> next = new ArrayList<>();
        boolean pinned = false;
        Placement placement = Placement.EMPTY;
        String id = UUID.randomUUID().toString();
        String name = HistoryEntry.normalizeName(initialName);
        for (HistoryEntry e : active(old, time)) {
            if (matches(e, data)) { id = e.id; placement = e.placement; name = e.name; expires = e.expiresAt; pinned = e.pinned; }
            else if (e != victim) next.add(e);
        }
        if (next.size() >= LIMIT) throw new IllegalArgumentException("已存满 10 条，请重新确认替换。");
        validateExpiry(expires, time);
        next.add(0, HistoryEntry.fromData(id, data, auto, time).withName(name).withManagement(expires, pinned).withPlacement(placement));
        return ordered(next);
    }
    public static HistoryEntry replacement(List<HistoryEntry> old, AccountData data, long now) {
        List<HistoryEntry> current = active(old, now);
        if (current.size() < LIMIT || current.stream().anyMatch(e -> matches(e, data))) return null;
        HistoryEntry last = current.get(current.size() - 1);
        if (last.pinned) throw new IllegalArgumentException("十条记录均已置顶，请先取消置顶或删除一条记录。");
        return last;
    }
    public static List<HistoryEntry> confirmedRecord(List<HistoryEntry> old, AccountData data, boolean automatic,
            long now, long expires, String name, Catalog catalog, Category group, HistoryEntry confirmed) {
        HistoryEntry last = replacement(old, data, now);
        if (last != null && !last.sameForExport(confirmed))
            throw new IllegalArgumentException("替换目标已变化，请重新确认。");
        boolean duplicate = active(old, now).stream().anyMatch(e -> matches(e, data));
        List<HistoryEntry> next = save(old, data, automatic, now, expires, name, last);
        if (!duplicate && group != null) {
            if (!group.equals(catalog.require(group.id(), true))) throw new IllegalArgumentException("分组已变更，请重新选择。");
            for (int i = 0; i < next.size(); i++) if (matches(next.get(i), data)) {
                next.set(i, next.get(i).withPlacement(new Placement(group, new ArrayList<>())));
                break;
            }
        }
        return next;
    }
    public static void validateExpiry(long expires, long now) {
        if (expires < 0 || (expires != 0 && expires <= now)) throw new IllegalArgumentException("到期时间必须晚于当前时间。");
    }
    public static List<HistoryEntry> delete(List<HistoryEntry> old, String id, long now) {
        List<HistoryEntry> next = active(old, now); next.removeIf(e -> e.id.equals(id)); return next;
    }
    public static List<HistoryEntry> manage(List<HistoryEntry> old, String id, Long expires, Boolean pinned, long now) {
        List<HistoryEntry> next = active(old, now);
        if (expires != null) validateExpiry(expires, now);
        for (int i = 0; i < next.size(); i++) if (next.get(i).id.equals(id)) {
            HistoryEntry e = next.get(i);
            next.set(i, e.withManagement(expires == null ? e.expiresAt : expires, pinned == null ? e.pinned : pinned));
            return ordered(next);
        }
        throw new IllegalArgumentException("记录已到期或被移除，请刷新历史。");
    }

    public static List<HistoryEntry> syncSubscriptionExpiry(List<HistoryEntry> current, HistoryEntry expected,
                                                            long expires, long now) {
        if (expires <= now || expires == expected.expiresAt) return current;
        for (int index = 0; index < current.size(); index++) {
            HistoryEntry entry = current.get(index);
            if (entry.id.equals(expected.id) && !entry.expired(now) && entry.expiresAt == expected.expiresAt
                    && entry.authorizationBinding().equals(expected.authorizationBinding())) {
                List<HistoryEntry> next = new ArrayList<>(current);
                next.set(index, entry.withManagement(expires, entry.pinned));
                return next;
            }
        }
        return current;
    }
    public static List<HistoryEntry> rename(List<HistoryEntry> old, String id, String value) {
        String name = HistoryEntry.normalizeName(value);
        List<HistoryEntry> next = new ArrayList<>(old);
        for (int i = 0; i < next.size(); i++) if (next.get(i).id.equals(id)) {
            next.set(i, next.get(i).withName(name)); return next;
        }
        throw new IllegalArgumentException("记录已不在最近 10 条历史中，请刷新后重试。");
    }

    public static List<HistoryEntry> importEntries(List<HistoryEntry> old, List<HistoryEntry> incoming, long now) {
        return importEntries(old, incoming, now, Catalog.referenced(old));
    }
    public static List<HistoryEntry> importEntries(List<HistoryEntry> old, List<HistoryEntry> incoming, long now, Catalog draft) {
        List<HistoryEntry> next = active(old, now);
        for (HistoryEntry e : incoming) {
            if (e.expired(now)) continue;
            try (AccountData data = e.open()) {
                if (next.stream().anyMatch(x -> matches(x, data))) continue;
                if (next.size() >= LIMIT) throw new IllegalArgumentException("导入后超过 10 条，请减少选择或先删除历史；本次未导入任何记录。");
                next.add(HistoryEntry.fromData(UUID.randomUUID().toString(), data, e.automatic, e.recognizedAt).withName(e.name).withManagement(e.expiresAt, e.pinned).withPlacement(draft.importPlacement(e.placement)));
            }
        }
        return ordered(next);
    }

    public static List<HistoryEntry> classify(List<HistoryEntry> old, HistoryEntry expected, Placement selected,
            List<Category> additions, Catalog draft, long now) {
        List<HistoryEntry> next = active(old, now);
        for (int i = 0; i < next.size(); i++) {
            HistoryEntry latest = next.get(i);
            if (!latest.id.equals(expected.id)) continue;
            if (!latest.placement.equals(expected.placement))
                throw new IllegalArgumentException("此账号的分类已更改，请重新打开编辑。");
            for (Category c : additions) draft.add(c);
            if (!selected.equals(selected.resolve(draft, null))) throw new IllegalArgumentException("所选分类已更改。");
            next.set(i, latest.withPlacement(selected));
            return next;
        }
        throw new IllegalArgumentException("记录已删除或到期，请刷新后重试。");
    }

    public static List<HistoryEntry> changeCategory(List<HistoryEntry> old, Category expected, String name,
            java.util.Set<String> confirmed, Catalog draft, long now) {
        List<HistoryEntry> next = active(old, now);
        if (name == null) {
            java.util.Set<String> affected = new java.util.HashSet<>();
            for (HistoryEntry e : next) if (e.placement.has(expected.id())) affected.add(e.id);
            if (!affected.equals(confirmed)) throw new IllegalArgumentException("关联账号已变化，请重新确认删除。");
        }
        draft.change(expected, name);
        String removed = name == null ? expected.id() : null;
        for (int i = 0; i < next.size(); i++) {
            HistoryEntry e = next.get(i);
            next.set(i, e.withPlacement(e.placement.resolve(draft, removed)));
        }
        return next;
    }

    public static List<HistoryEntry> verifyExport(List<HistoryEntry> entries, List<HistoryEntry> selected,
            AccountFilter filter, long now) {
        List<HistoryEntry> visible = filter.select(entries, now);
        List<HistoryEntry> result = new ArrayList<>();
        for (HistoryEntry expected : selected) {
            HistoryEntry e = visible.stream().filter(expected::sameForExport).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("导出范围或记录已变更，请重新选择。"));
            if (result.contains(e)) throw new IllegalArgumentException("导出的记录重复。");
            result.add(e);
        }
        return result;
    }

    public static List<HistoryEntry> replaceOtp(List<HistoryEntry> old, HistoryEntry expected, String text) {
        List<HistoryEntry> next = new ArrayList<>(old);
        for (int i = 0; i < next.size(); i++) if (next.get(i).id.equals(expected.id)) {
            HistoryEntry current = next.get(i);
            if (!current.hasOtp()) throw new IllegalArgumentException("这条账号记录通过服务方获取验证码。");
            if (!current.authorizationBinding().equals(expected.authorizationBinding()))
                throw new IllegalArgumentException("原记录已更新，请重新打开更换窗口。");
            try (AccountData original = current.open(); AccountData changed = original.replaceOtp(text)) {
                for (HistoryEntry other : next) if (!other.id.equals(current.id) && matches(other, changed))
                    throw new IllegalArgumentException("更换结果与另一条历史记录相同，请直接使用那条记录。");
                next.set(i, HistoryEntry.fromData(current.id, changed, current.automatic, current.recognizedAt).withName(current.name).withManagement(current.expiresAt, current.pinned).withPlacement(current.placement));
                return next;
            }
        }
        throw new IllegalArgumentException("原记录已被移除，请刷新历史后重试。");
    }
}
