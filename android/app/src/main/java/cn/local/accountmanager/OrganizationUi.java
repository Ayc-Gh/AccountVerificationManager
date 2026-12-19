package cn.local.accountmanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Build;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;

import cn.local.accountmanager.core.*;
import cn.local.accountmanager.storage.HistoryRepository;

/** View state only. Never put a query, result, or edit draft in the saved instance state. */
final class OrganizationUi {
    final MainActivity host;
    final HistoryRepository history;
    final AppPalette palette;
    final OrganizationSheets sheets;
    AccountFilter filter = new AccountFilter();
    private final EditText search;
    private final TextView clearQuery, filters, summary, clear;
    private final LinearLayout groups, chips, notice;
    private final HorizontalScrollView chipRow, groupRow;
    private final ScrollView page;
    private boolean updating;
    private long nextChange = Long.MAX_VALUE, renderedAt;
    private HistoryEntry undoBefore, undoAfter;
    private String revealId;
    private static final int[] TAG_LIGHT = {0xffdceee4, 0xffe1ebff, 0xfff7e8cd, 0xfff6e2ed, 0xffe9e3fa};
    private static final int[] TAG_DARK = {0xff224535, 0xff263c56, 0xff4b3e26, 0xff503347, 0xff3d3657};

    OrganizationUi(MainActivity host, HistoryRepository history, AppPalette colors, LinearLayout content, ScrollView page) {
        this.host = host; this.history = history; palette = colors; this.page = page;
        sheets = new OrganizationSheets(this);
        LinearLayout bar = host.horizontal();
        search = input(host, colors, "搜索名称、账号、服务或分类", 256);
        search.setId(R.id.organization_search);
        search.setContentDescription("搜索名称、账号、服务、分组或标签");
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        search.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            defocus(); return true;
        });
        search.addTextChangedListener(host.watcher(() -> {
            if (updating) return;
            filter.query = search.getText().toString();
            refresh(false);
        }));
        bar.addView(search, host.weight());
        clearQuery = action("×", false, () -> search.setText(""));
        clearQuery.setContentDescription("清空搜索文字");
        bar.addView(clearQuery, host.size(48, 48));
        filters = action("筛选", false, this::showFilter);
        filters.setId(R.id.organization_filter);
        LinearLayout.LayoutParams filterParams = host.size(74, -2); filterParams.setMarginStart(host.dp(6));
        bar.addView(filters, filterParams);
        content.addView(bar, host.spaced(10));

        groups = host.horizontal();
        groups.setId(R.id.organization_groups);
        groupRow = scroll(groups);
        content.addView(groupRow, host.spaced(8));
        chips = host.horizontal(); chipRow = scroll(chips);
        content.addView(chipRow, host.spaced(6));
        LinearLayout result = host.horizontal();
        summary = host.text("", 13, colors.muted, true);
        summary.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        result.addView(summary, host.weight());
        clear = action("清除条件", false, this::clearConditions);
        clear.setTag("clear-conditions");
        result.addView(clear);
        TextView manage = action("管理分类", false, () -> { defocus(); sheets.manage(); });
        manage.setId(R.id.organization_manage);
        LinearLayout.LayoutParams lp = host.size(-2, -2); lp.setMarginStart(host.dp(6)); result.addView(manage, lp);
        content.addView(result, host.spaced(6));
        notice = host.horizontal(); notice.setVisibility(View.GONE);
        content.addView(notice, host.spaced(6));
    }

    static EditText input(Activity activity, AppPalette palette, String hint, int max) {
        EditText field = new EditText(activity);
        field.setTextSize(14);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        if (Build.VERSION.SDK_INT >= 30) field.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO);
        field.setSaveEnabled(false);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
        field.setHint(hint); TransferDialogs.styleField(field, palette);
        return field;
    }

    void defocus() { host.hideKeyboard(); search.clearFocus(); }

    private HorizontalScrollView scroll(LinearLayout row) {
        HorizontalScrollView scroll = new HorizontalScrollView(host);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setSaveEnabled(false);
        scroll.addView(row); return scroll;
    }
    TextView action(String label, boolean selected, Runnable click) {
        TextView item = host.button(label, selected ? palette.accent : palette.subtle,
                selected ? palette.onAccent : palette.ink, 13, click);
        item.setMinWidth(host.dp(48)); item.setMinHeight(host.dp(48));
        item.setSelected(selected);
        return item;
    }
    private TextView pill(LinearLayout row, String label, boolean selected, Runnable click) {
        TextView view = action(label, selected, click);
        view.setPaddingRelative(host.dp(12), host.dp(6), host.dp(12), host.dp(6));
        view.setSingleLine(true); view.setEllipsize(TextUtils.TruncateAt.END);
        view.setMaxWidth(host.dp(180)); view.setContentDescription(label); view.setTooltipText(label);
        LinearLayout.LayoutParams lp = host.size(-2, -2);
        lp.setMarginEnd(host.dp(6)); row.addView(view, lp); return view;
    }
    private void group(String id, String name, int count) {
        boolean current = Objects.equals(id, filter.groupId);
        TextView tab = pill(groups, name + "  " + count, current, () -> {
            filter.groupId = id; refresh(true);
        });
        tab.setTag("group:" + (id == null ? "all" : id));
        if (current) tab.post(() -> {
            if (tab.getParent() != groups || groupRow.getWidth() <= 0) return;
            if (tab.getLeft() < groupRow.getScrollX()) groupRow.scrollTo(tab.getLeft(), 0);
            else if (tab.getRight() > groupRow.getScrollX() + groupRow.getWidth())
                groupRow.scrollTo(tab.getRight() - groupRow.getWidth(), 0);
        });
    }
    List<HistoryEntry> render(List<HistoryEntry> entries) {
        Catalog catalog = history.catalog();
        if (history.loaded() && !history.failed()) filter.prune(catalog);
        renderedAt = System.currentTimeMillis(); nextChange = Long.MAX_VALUE;
        Map<String, Integer> counts = new HashMap<>();
        for (HistoryEntry e : entries) {
            String id = e.placement.groupId();
            counts.put(id, counts.getOrDefault(id, 0) + 1);
            if (e.expiresAt > 0) {
                nextChange = Math.min(nextChange, e.expiresAt);
                long enters = e.expiresAt - AccountFilter.WEEK;
                if (enters > renderedAt) nextChange = Math.min(nextChange, enters);
            }
        }
        List<HistoryEntry> visible = filter.select(entries, renderedAt);
        groups.removeAllViews();
        group(null, "全部", entries.size());
        for (Category c : catalog.items(true)) group(c.id(), c.name(), counts.getOrDefault(c.id(), 0));
        group("", "未分组", counts.getOrDefault("", 0));
        clearQuery.setVisibility(filter.query.isEmpty() ? View.GONE : View.VISIBLE);
        filters.setText(filter.count() == 0 ? "筛选" : "筛选 " + filter.count());
        filters.setContentDescription("筛选，已启用 " + filter.count() + " 类条件");
        filters.setBackground(palette.button(host, filter.count() > 0 ? palette.tint : palette.subtle, 11));
        filters.setTextColor(filter.count() > 0 ? palette.onTint : palette.ink);
        summary.setText(host.getString(R.string.organization_count, visible.size()));
        clear.setVisibility(filter.count() == 0 && filter.query.isEmpty() ? View.GONE : View.VISIBLE);
        drawChips(catalog);
        drawNotice();
        sheets.changed();
        return visible;
    }

    private void drawChips(Catalog catalog) {
        chips.removeAllViews();
        if (filter.untagged) removable("无标签", () -> filter.untagged = false);
        if (filter.tags.size() >= 3) {
            pill(chips, (filter.matchAll ? "全部" : "任一") + " · " + filter.tags.size() + " 个标签", true, this::showFilter);
        } else {
            for (String id : filter.tags) {
                Category c = catalog.find(id);
                if (c != null) removable(c.name(), () -> filter.toggle(id));
            }
        }
        if (filter.due != AccountFilter.Due.ALL) removable(OrganizationSheets.DUE[filter.due.ordinal()], () -> filter.due = AccountFilter.Due.ALL);
        if (filter.otp != AccountFilter.Otp.ALL) removable("2FA " + OrganizationSheets.OTP[filter.otp.ordinal()], () -> filter.otp = AccountFilter.Otp.ALL);
        if (filter.pinned) removable("仅置顶", () -> filter.pinned = false);
        chipRow.setVisibility(chips.getChildCount() == 0 ? View.GONE : View.VISIBLE);
    }
    private void removable(String label, Runnable remove) {
        pill(chips, label + "  ×", false, () -> { remove.run(); refresh(true); }).setContentDescription("移除条件 " + label);
    }
    private void showFilter() { defocus(); sheets.filter(); }
    void apply(AccountFilter draft) { filter = draft; refresh(true); }
    private void refresh(boolean hideKeyboard) {
        revealId = null; undoBefore = undoAfter = null;
        if (hideKeyboard) defocus();
        host.changed();
        if (hideKeyboard) page.scrollTo(0, 0);
    }
    private void clearConditions() {
        filter.query = ""; filter.resetFilters(); updateField(); refresh(true);
    }
    private void updateField() {
        updating = true;
        try { search.setText(filter.query); search.setSelection(search.length()); }
        finally { updating = false; }
    }
    boolean back() {
        defocus();
        if (!filter.query.isEmpty()) search.setText("");
        else if (filter.count() != 0) clearConditions();
        else if (filter.groupId != null) { filter.groupId = null; refresh(true); }
        else return false;
        return true;
    }
    void reset() {
        filter = new AccountFilter(); undoAfter = undoBefore = null; revealId = null;
        search.clearFocus(); updateField();
        notice.removeAllViews(); notice.setVisibility(View.GONE);
    }
    void restore(AccountFilter snapshot) { filter = snapshot.copy(); updateField(); }
    void close() { sheets.close(); reset(); }
    boolean timeChanged() {
        long now = System.currentTimeMillis();
        return now >= nextChange || now < renderedAt;
    }
    boolean visible(HistoryEntry e) {
        return e != null && !filter.select(Collections.singletonList(e), System.currentTimeMillis()).isEmpty();
    }
    void emptyResults(LinearLayout list) {
        LinearLayout box = host.card();
        box.addView(host.heading("没有符合条件的账号", 16));
        AccountFilter all = filter.copy(); all.groupId = null;
        int others = all.select(history.entries(), System.currentTimeMillis()).size();
        if (filter.groupId != null && others > 0) {
            box.addView(host.text("其他分组还有 " + others + " 条匹配记录。", 13, palette.muted, false), host.spaced(6));
            TextView find = action("在全部分组查找", true, () -> apply(all)); find.setTag("find-all");
            box.addView(find, host.spaced(10));
        } else if (filter.count() > 0 || !filter.query.isEmpty()) {
            box.addView(action("清除条件", true, this::clearConditions), host.spaced(10));
        } else {
            box.addView(host.text("可以在这里添加账号，或在其他分组中点「分类」移入。", 13, palette.muted, false), host.spaced(8));
            box.addView(action("查看全部分组", false, () -> apply(all)), host.spaced(10));
        }
        list.addView(box, host.spaced(12));
    }

    void labels(LinearLayout card, HistoryEntry entry) {
        Placement placement = entry.placement;
        LinearLayout line = host.horizontal();
        TextView name = host.text(placement.groupName(), 13, palette.muted, true);
        name.setSingleLine(true); name.setEllipsize(TextUtils.TruncateAt.END);
        name.setTooltipText(placement.groupName()); line.addView(name, host.weight());
        if (entry.expiresAt > 0 && entry.expiresAt - renderedAt <= AccountFilter.WEEK)
            line.addView(host.text("7 天内到期", 12, palette.danger, true));
        TextView edit = action("分类", false, () -> edit(entry));
        edit.setTag("classify:" + entry.id); edit.setContentDescription("编辑分类 " + entry.displayName());
        LinearLayout.LayoutParams lp = host.size(58, -2); lp.setMarginStart(host.dp(6)); line.addView(edit, lp);
        card.addView(line);
        if (!placement.tags().isEmpty()) {
            LinearLayout row = host.horizontal();
            for (int i = 0; i < Math.min(2, placement.tags().size()); i++) {
                Category tag = placement.tags().get(i);
                boolean active = filter.tags.contains(tag.id());
                TextView chip = pill(row, tag.name(), active, () -> {
                    if (history.catalog().find(tag.id()) == null) { host.changed(); return; }
                    filter.toggle(tag.id()); refresh(true);
                });
                chip.setTag("tag:" + tag.id()); chip.setMaxWidth(host.dp(100));
                chip.setContentDescription((active ? "移除标签筛选 " : "筛选标签 ") + tag.name());
                if (!active) chip.setBackground(palette.button(host, (palette.dark ? TAG_DARK : TAG_LIGHT)[tag.color()], 12));
            }
            if (placement.tags().size() > 2)
                pill(row, "+" + (placement.tags().size() - 2), false, () -> edit(entry)).setContentDescription("查看全部标签");
            card.addView(scroll(row), host.spaced(4));
        }
        card.addView(new View(host), host.size(-1, 8));
    }
    private void edit(HistoryEntry expected) {
        defocus();
        HistoryEntry latest = history.find(expected.id);
        if (visible(latest)) sheets.edit(latest);
        else host.changed();
    }
    void savedAccount(String id) {
        revealId = id; undoBefore = undoAfter = null;
        host.setStatus(host.getString(R.string.account_add_saved), false); host.changed();
        page.scrollTo(0, 0);
    }
    void classified(HistoryEntry before, Placement placement) {
        HistoryEntry current = history.find(before.id);
        if (current == null || !current.placement.equals(placement)) { host.changed(); return; }
        undoBefore = before; undoAfter = current; revealId = current.id;
        host.changed(); page.scrollTo(0, 0);
    }
    private void drawNotice() {
        notice.removeAllViews(); notice.setVisibility(View.GONE);
        if (revealId == null) return;
        HistoryEntry e = history.find(revealId);
        if (e == null || (undoAfter != null && !undoAfter.placement.equals(e.placement))) {
            revealId = null; undoBefore = undoAfter = null; return;
        }
        boolean hidden = !visible(e);
        if (!hidden && undoBefore == null) return;
        notice.setVisibility(View.VISIBLE);
        notice.addView(host.text(hidden ? "已保存，当前条件下不可见。" : "分类已保存。", 13, palette.onTint, true), host.weight());
        if (hidden) {
            TextView reveal = action("查看", true, () -> {
                filter = new AccountFilter(); updateField(); host.changed();
                page.post(() -> {
                    View found = page.findViewWithTag("entry:" + e.id);
                    if (found != null) page.smoothScrollTo(0, ((View)found.getParent()).getTop() + found.getTop());
                });
            });
            reveal.setTag("reveal-entry"); notice.addView(reveal);
        }
        if (undoBefore != null) {
            HistoryEntry expected = undoAfter;
            Placement previous = undoBefore.placement;
            TextView undo = action("撤销", false, () -> {
                history.classify(expected, previous, Collections.emptyList(), ok -> {
                    if (host.isDestroyed()) return;
                    if (expected == undoAfter) { undoBefore = undoAfter = null; revealId = null; }
                    host.changed();
                    host.setStatus(ok ? "已撤销分类更改。" : "分类已变更或账号已失效，无法撤销。", !ok);
                });
            });
            undo.setTag("undo-entry"); notice.addView(undo);
        }
    }
    static AlertDialog confirmReplacement(Activity activity, HistoryEntry victim, Consumer<HistoryEntry> accepted) {
        if (victim == null) { accepted.accept(null); return null; }
        AlertDialog dialog = PrivacyProtection.show(new AlertDialog.Builder(activity)
                .setTitle("已存满 10 条，确认替换？")
                .setMessage("将移除「" + victim.placement.groupName() + "」中的「" + victim.displayName()
                        + "」及其本机登录信息。取消不会更改已保存的账号。")
                .setNegativeButton("取消", null).setPositiveButton("替换并保存", (d, w) -> accepted.accept(victim)));
        TransferDialogs.styleActions(dialog, AppPalette.from(activity)); return dialog;
    }
}
