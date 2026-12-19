package cn.local.accountmanager.core;

import java.util.*;
import java.util.concurrent.TimeUnit;

/** A short-lived query. Never serialize it to preferences, bundles or the history. */
public final class AccountFilter {
    public enum Due { ALL, SOON, TIMED, FOREVER }
    public enum Otp { ALL, CONFIGURED, MISSING }
    public static final long WEEK = TimeUnit.DAYS.toMillis(7);
    public String groupId; // null = all, "" = ungrouped
    public String query = "";
    public final Set<String> tags = new LinkedHashSet<>();
    public boolean matchAll, untagged, pinned;
    public Due due = Due.ALL;
    public Otp otp = Otp.ALL;
    public int count() {
        return (untagged || !tags.isEmpty() ? 1 : 0) + (due == Due.ALL ? 0 : 1)
                + (otp == Otp.ALL ? 0 : 1) + (pinned ? 1 : 0);
    }
    public AccountFilter copy() {
        AccountFilter result = new AccountFilter();
        result.groupId = groupId;
        result.query = query;
        result.tags.addAll(tags);
        result.matchAll = matchAll;
        result.untagged = untagged;
        result.due = due;
        result.otp = otp;
        result.pinned = pinned;
        return result;
    }
    public void prune(Catalog catalog) {
        if (groupId != null && !groupId.isEmpty() && catalog.find(groupId) == null) groupId = null;
        tags.removeIf(id -> catalog.find(id) == null);
    }
    public void resetFilters() {
        tags.clear(); matchAll = untagged = pinned = false; due = Due.ALL; otp = Otp.ALL;
    }
    public void toggle(String tag) {
        untagged = false;
        if (!tags.remove(tag)) tags.add(tag);
    }
    public List<HistoryEntry> select(List<HistoryEntry> source, long now) {
        List<HistoryEntry> result = new ArrayList<>();
        String key = Category.key(query);
        String[] words = key.isEmpty() ? new String[0] : key.split("[\\p{javaWhitespace}\\p{Z}\\u0085]+");
        for (HistoryEntry e : HistoryModel.active(source, now)) {
            Placement p = e.placement;
            if ((groupId != null && !p.groupId().equals(groupId)) || (pinned && !e.pinned)
                    || (otp == Otp.CONFIGURED && !e.hasOtp()) || (otp == Otp.MISSING && e.hasOtp())) continue;
            if ((due == Due.FOREVER && e.expiresAt != 0) || (due == Due.TIMED && e.expiresAt == 0)
                    || (due == Due.SOON && (e.expiresAt == 0 || e.expiresAt - now > WEEK))) continue;
            if (untagged ? !p.tags().isEmpty() : !tags.isEmpty() &&
                    !(matchAll ? tags.stream().allMatch(p::has) : tags.stream().anyMatch(p::has))) continue;
            if (words.length != 0 && !matches(words, e.name, e.account, e.issuer, p)) continue;
            result.add(e);
        }
        return result;
    }
    // Only public-facing fields enter the text matcher. displayName() can contain a key fingerprint.
    private static boolean matches(String[] words, String name, String account, String issuer, Placement p) {
        List<String> fields = new ArrayList<>();
        for (String s : new String[]{name, account, issuer, p.groupName()}) fields.add(Category.key(s));
        for (Category tag : p.tags()) fields.add(Category.key(tag.name()));
        for (String word : words) if (fields.stream().noneMatch(s -> s.contains(word))) return false;
        return true;
    }
}
