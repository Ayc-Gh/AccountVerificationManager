package cn.local.accountmanager;

import android.app.AlertDialog;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;

import cn.local.accountmanager.core.*;
import cn.local.accountmanager.storage.HistoryRepository;

/** Protected, scrollable sheets. Only the primary action commits an edit. */
final class OrganizationSheets {
    static final String[] DUE = {"不限", "7 天内到期", "有期限", "永久保留"};
    static final String[] OTP = {"不限", "已设置", "未设置"};
    private final OrganizationUi ui;
    private final MainActivity host;
    private final HistoryRepository history;
    private final AppPalette colors;
    private Sheet open;
    private AlertDialog prompt;
    private HistoryEntry editing;
    private AccountFilter draft;
    private Catalog choices;
    private Category group;
    private final List<Category> selected = new ArrayList<>();
    private final List<Category> additions = new ArrayList<>();

    OrganizationSheets(OrganizationUi ui) {
        this.ui = ui; host = ui.host; history = ui.history; colors = ui.palette;
    }
    private final class Sheet {
        final LinearLayout body = host.vertical(), commands = host.horizontal(), panel = host.vertical();
        final TextView error, apply;
        final ScrollView scroll = new ScrollView(host);
        final AlertDialog dialog;
        boolean busy;

        Sheet(String title, String submit, Runnable save) {
            int pad = host.dp(18);
            panel.setPadding(pad, pad, pad, host.dp(12));
            panel.setBackground(colors.shape(host, colors.surface, 20, false));
            LinearLayout header = host.horizontal();
            header.addView(host.heading(title, 19), host.weight());
            TextView cancel = ui.action("取消", false, OrganizationSheets.this::close);
            cancel.setTag("sheet-cancel"); header.addView(cancel);
            panel.addView(header);
            scroll.setSaveEnabled(false); scroll.addView(body);
            panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
            error = host.text("", 13, colors.danger, false);
            error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            error.setVisibility(View.GONE); panel.addView(error, host.spaced(6));
            apply = ui.action(submit, true, save);
            apply.setId(R.id.organization_apply);
            commands.addView(apply, host.weight()); panel.addView(commands, host.spaced(10));
            dialog = PrivacyProtection.show(new AlertDialog.Builder(host).setView(panel));
            Window window = dialog.getWindow();
            window.setGravity(Gravity.BOTTOM);
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            int height = host.getResources().getDisplayMetrics().heightPixels;
            int width = host.getResources().getDisplayMetrics().widthPixels;
            window.setLayout(Math.min(host.dp(560), width), Math.min(host.dp(670), Math.round(height * .88f)));
            dialog.setOnDismissListener(d -> { if (open == this) reset(); });
        }
        void running(boolean value) {
            busy = value;
            dialog.setCancelable(!value); apply.setEnabled(!value);
            apply.setAlpha(value ? .5f : 1f);
            enable(panel, !value);
        }
        private void enable(View v, boolean enabled) {
            v.setEnabled(enabled);
            if (v instanceof android.view.ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) enable(group.getChildAt(i), enabled);
            }
        }
        void fail(String message) { error.setVisibility(View.VISIBLE); error.setText(message); }
        void clearError() { error.setVisibility(View.GONE); }
    }
    private void reset() {
        open = null; draft = null; editing = null; choices = null;
        group = null; selected.clear(); additions.clear();
    }
    void close() {
        if (prompt != null) { prompt.dismiss(); prompt = null; }
        if (open != null) open.dialog.dismiss();
        reset();
    }
    void changed() {
        if (open == null || open.busy) return;
        if (editing != null) {
            HistoryEntry e = history.find(editing.id);
            if (e == null || !editing.placement.equals(e.placement)) {
                close();
                host.setStatus("账号已失效或分类已变更，请重新选择。", true);
            }
        } else if (draft != null) {
            draft.prune(history.catalog()); drawFilter();
        } else drawCatalog();
    }
    private void section(String title) {
        open.body.addView(host.heading(title, 15), host.spaced(14));
    }
    private void hint(String note) {
        open.body.addView(host.text(note, 12, colors.muted, false), host.spaced(6));
    }
    private void grid(List<TextView> buttons, int columns) {
        LinearLayout row = null;
        for (int i = 0; i < buttons.size(); i++) {
            if (i % columns == 0) {
                row = host.horizontal(); open.body.addView(row, host.spaced(6));
            }
            LinearLayout.LayoutParams lp = host.weight();
            if (i % columns != 0) lp.setMarginStart(host.dp(6));
            row.addView(buttons.get(i), lp);
        }
        if (row != null) while (row.getChildCount() < columns) row.addView(new View(host), host.weight());
    }
    private TextView choice(String label, String key, boolean active, Runnable click) {
        TextView v = ui.action(label, active, click);
        v.setTag(key); v.setContentDescription(label);
        v.setTooltipText(label); v.setMaxLines(4);
        return v;
    }

    void filter() {
        close(); draft = ui.filter.copy();
        open = new Sheet("筛选账号", "应用", () -> {
            AccountFilter applied = draft;
            close(); ui.apply(applied);
        });
        TextView reset = ui.action("重置筛选", false, () -> { draft.resetFilters(); drawFilter(); });
        reset.setTag("reset-filters");
        LinearLayout.LayoutParams lp = host.weight(); lp.setMarginEnd(host.dp(8));
        open.commands.addView(reset, 0, lp);
        drawFilter();
    }
    private void drawFilter() {
        open.body.removeAllViews();
        section("标签");
        List<TextView> items = new ArrayList<>();
        items.add(choice("任一匹配", "filter-any", !draft.matchAll, () -> { draft.matchAll = false; drawFilter(); }));
        items.add(choice("全部匹配", "filter-all", draft.matchAll, () -> { draft.matchAll = true; drawFilter(); }));
        grid(items, 2);
        items.clear();
        items.add(choice("无标签", "filter-untagged", draft.untagged, () -> {
            draft.tags.clear(); draft.untagged = !draft.untagged; drawFilter();
        }));
        for (Category tag : history.catalog().items(false)) {
            items.add(choice(tag.name(), "filter-tag:" + tag.id(), draft.tags.contains(tag.id()), () -> {
                draft.toggle(tag.id()); drawFilter();
            }));
        }
        grid(items, 2);
        section("保存期限");
        items.clear();
        for (AccountFilter.Due due : AccountFilter.Due.values()) {
            items.add(choice(DUE[due.ordinal()], "filter-due:" + due, draft.due == due, () -> {
                draft.due = due; drawFilter();
            }));
        }
        grid(items, 2);
        section("本机 2FA");
        items.clear();
        for (AccountFilter.Otp otp : AccountFilter.Otp.values()) {
            items.add(choice(OTP[otp.ordinal()], "filter-otp:" + otp, draft.otp == otp, () -> {
                draft.otp = otp; drawFilter();
            }));
        }
        grid(items, 3);
        hint("仅判断本机是否保存了 OTP 参数。");
        section("置顶");
        open.body.addView(choice((draft.pinned ? "✓  " : "") + "仅看置顶账号", "filter-pinned", draft.pinned,
                () -> { draft.pinned = !draft.pinned; drawFilter(); }), host.spaced(6));
        int n = draft.select(history.entries(), System.currentTimeMillis()).size();
        open.apply.setText(host.getString(R.string.organization_apply_count, n));
    }

    void edit(HistoryEntry entry) {
        close(); editing = entry; choices = history.catalog();
        group = entry.placement.group(); selected.addAll(entry.placement.tags());
        open = new Sheet("编辑分类", "保存分类", this::savePlacement);
        drawEdit();
    }
    private void drawEdit() {
        open.body.removeAllViews();
        hint(editing.displayName());
        section("分组 · 单选");
        List<TextView> items = new ArrayList<>();
        items.add(choice("未分组", "move:", group == null, () -> { group = null; drawEdit(); }));
        for (Category c : choices.items(true)) {
            items.add(choice(c.name(), "move:" + c.id(), c.equals(group), () -> { group = c; drawEdit(); }));
        }
        items.add(choice("＋ 新建分组", "new-group", false, () -> addChoice(true)));
        grid(items, 2);
        section("标签 · 已选 " + selected.size() + " / 5");
        items.clear();
        for (Category c : choices.items(false)) {
            items.add(choice(c.name(), "pick:" + c.id(), selected.contains(c), () -> {
                open.clearError();
                if (!selected.remove(c)) {
                    if (selected.size() == Category.PER_RECORD) { open.fail("每个账号最多选择 5 个标签。"); return; }
                    selected.add(c);
                }
                drawEdit();
            }));
        }
        items.add(choice("＋ 新建标签", "new-tag", false, () -> addChoice(false)));
        grid(items, 2);
        hint("新建的分类在保存时生效。取消不会留下空分类。");
    }
    private void addChoice(boolean folder) {
        if (!folder && selected.size() == Category.PER_RECORD) {
            open.fail("请先取消一个标签，再新建标签。"); return;
        }
        nameDialog(folder, null, name -> {
            Category item = choices.create(folder, name);
            additions.add(item);
            if (folder) group = item; else selected.add(item);
            open.clearError(); drawEdit();
        });
    }
    private void savePlacement() {
        Sheet sheet = open;
        HistoryEntry expected = editing;
        Placement placement = new Placement(group, selected);
        List<Category> added = new ArrayList<>();
        for (Category c : additions) if (placement.has(c.id())) added.add(c);
        if (placement.equals(expected.placement)) { close(); return; }
        sheet.running(true);
        history.classify(expected, placement, added, ok -> {
            if (host.isDestroyed() || open != sheet) return;
            sheet.running(false);
            if (ok) { close(); ui.classified(expected, placement); }
            else { changed(); if (open == sheet) sheet.fail("未保存。账号或分类可能已变更，请重新打开后重试。"); }
        });
    }

    void manage() {
        close();
        open = new Sheet("管理分类", "完成", this::close);
        drawCatalog();
    }
    private void drawCatalog() {
        open.body.removeAllViews();
        Catalog catalog = history.catalog();
        for (boolean folder : new boolean[]{true, false}) {
            List<Category> categories = catalog.items(folder);
            String kind = folder ? "分组" : "标签";
            section(kind + "  " + categories.size() + " / " + (folder ? Category.GROUP_LIMIT : Category.TAG_LIMIT));
            open.body.addView(choice("＋ 新建" + kind, folder ? "create-group" : "create-tag", false,
                    () -> nameDialog(folder, null, name -> saveCategory(folder, null, name, null))), host.spaced(6));
            for (Category c : categories) {
                LinearLayout row = host.horizontal();
                TextView label = host.text(c.name() + "  ·  " + affected(c).size(), 14, colors.ink, false);
                label.setTooltipText(c.name()); row.addView(label, host.weight());
                row.addView(choice("改名", "rename:" + c.id(), false, () ->
                        nameDialog(folder, c, name -> saveCategory(folder, c, name, null))), host.size(58, -2));
                TextView delete = choice("删除", "delete:" + c.id(), false, () -> confirmDelete(c));
                delete.setTextColor(colors.danger);
                LinearLayout.LayoutParams lp = host.size(58, -2); lp.setMarginStart(host.dp(4));
                row.addView(delete, lp); open.body.addView(row, host.spaced(6));
            }
        }
        hint("删除分组会将其中的账号移至「未分组」。删除标签只解除关联。");
    }
    private Set<String> affected(Category category) {
        Set<String> ids = new HashSet<>();
        for (HistoryEntry e : history.entries()) if (e.placement.has(category.id())) ids.add(e.id);
        return ids;
    }
    private void confirmDelete(Category c) {
        Set<String> affected = affected(c);
        prompt = PrivacyProtection.show(new AlertDialog.Builder(host)
                .setTitle("删除" + (c.group() ? "分组" : "标签") + "「" + c.name() + "」？")
                .setMessage("影响 " + affected.size() + " 个账号。" + (c.group() ?
                        "这些账号将移至「未分组」，保留原有标签。" : "仅解除此标签，保留账号和其他分类。"))
                .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, which) ->
                        saveCategory(c.group(), c, null, affected)));
        TransferDialogs.styleActions(prompt, colors);
    }
    private void saveCategory(boolean folder, Category c, String name, Set<String> affected) {
        Catalog check = history.catalog();
        if (name != null) {
            if (c == null) check.create(folder, name);
            else check.change(c, name);
        }
        Sheet sheet = open;
        sheet.running(true);
        HistoryRepository.Callback complete = ok -> {
            if (host.isDestroyed() || open != sheet) return;
            sheet.running(false);
            if (ok) sheet.clearError();
            else sheet.fail("关联账号或分类已变更，未保存。请刷新后重试。");
            drawCatalog();
        };
        if (c == null) history.createCategory(folder, name, complete);
        else history.changeCategory(c, name, affected, complete);
    }
    private void nameDialog(boolean folder, Category current, Consumer<String> submit) {
        String kind = folder ? "分组" : "标签";
        LinearLayout box = host.vertical(); int pad = host.dp(20);
        box.setPadding(pad, host.dp(8), pad, 0);
        EditText name = OrganizationUi.input(host, colors, kind + "名称，最多 " + (folder ? 16 : 12) + " 个字符", 128);
        name.setId(R.id.organization_name);
        if (current != null) { name.setText(current.name()); name.selectAll(); }
        box.addView(name);
        TextView error = host.text("", 13, colors.danger, false);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        box.addView(error, host.spaced(6));
        AlertDialog dialog = PrivacyProtection.show(new AlertDialog.Builder(host)
                .setTitle((current == null ? "新建" : "重命名") + kind).setView(box)
                .setPositiveButton("确定", null).setNegativeButton("取消", null));
        prompt = dialog;
        TransferDialogs.styleActions(dialog, colors);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try { submit.accept(name.getText().toString()); dialog.dismiss(); }
            catch (IllegalArgumentException e) { error.setText(e.getMessage()); }
        });
        name.requestFocus();
    }
}
