package cn.local.accountmanager;

import android.app.AlertDialog;
import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import cn.local.accountmanager.core.*;
import cn.local.accountmanager.storage.HistoryRepository;

/** Works entirely inside the QA application. No system or clipboard interaction. */
final class OrganizationAcceptance {
    private final Instrumentation runner;
    private final MainActivity host;
    private final HistoryRepository history;
    private int checks;

    OrganizationAcceptance(Instrumentation runner, MainActivity host, HistoryRepository history) {
        this.runner = runner; this.host = host; this.history = history;
    }
    private void check(boolean value, String label) {
        if (!value) throw new AssertionError("Organization check " + (checks + 1) + ": " + label);
        checks++;
    }
    private void main(Runnable work) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        runner.runOnMainSync(() -> {
            try { work.run(); } catch (Throwable t) { failure.set(t); }
        });
        if (failure.get() != null) throw new AssertionError("Organization UI after " + checks + " checks", failure.get());
        runner.waitForIdleSync();
    }
    private void until(BooleanSupplier state, String label) {
        long deadline = SystemClock.elapsedRealtime() + 25000;
        AtomicBoolean ready = new AtomicBoolean();
        do {
            main(() -> ready.set(state.getAsBoolean()));
            if (ready.get()) { check(true, label); return; }
            SystemClock.sleep(60);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Timed out at " + label + " after " + checks);
    }
    private static <T> T field(Object instance, String name) {
        try {
            var f = instance.getClass().getDeclaredField(name);
            f.setAccessible(true);
            @SuppressWarnings("unchecked") T result = (T)f.get(instance);
            return result;
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
    private OrganizationUi ui() { return field(host, "organization"); }
    private AlertDialog sheet() { return field(field(ui().sheets, "open"), "dialog"); }
    private AlertDialog prompt() { return field(ui().sheets, "prompt"); }
    private View page() { return host.getWindow().getDecorView(); }
    private EditText search() { return host.findViewById(R.id.organization_search); }
    private void click(View target) {
        check(target != null && target.isEnabled() && target.performClick(), "click enabled control");
    }
    private void press(int id) { main(() -> click(host.findViewById(id))); }
    private void page(String tag) { main(() -> click(page().findViewWithTag(tag))); }
    private void inSheet(String tag) { main(() -> click(sheet().getWindow().getDecorView().findViewWithTag(tag))); }
    private void apply() { main(() -> click(sheet().findViewById(R.id.organization_apply))); }
    private void secure(AlertDialog dialog) {
        check(dialog.isShowing() && (dialog.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0,
                "dialog has capture protection");
    }
    private void name(String value) {
        main(() -> {
            AlertDialog dialog = prompt(); secure(dialog);
            EditText edit = dialog.findViewById(R.id.organization_name);
            check(!edit.isSaveEnabled() && edit.getImportantForAutofill() == View.IMPORTANT_FOR_AUTOFILL_NO, "private category input");
            edit.setText(value); click(dialog.getButton(AlertDialog.BUTTON_POSITIVE));
        });
    }
    private void hasRow(String id, boolean expected) {
        main(() -> check((page().findViewWithTag("entry:" + id) != null) == expected, "visible row by stable ID"));
    }
    private void add(String address, String expectedGroup) {
        press(R.id.add_account);
        main(() -> {
            AddAccountEditor editor = field(host, "accountEditor"); secure(editor.dialog);
            TextView group = editor.dialog.findViewById(R.id.add_account_group);
            check(group.getText().toString().endsWith(expectedGroup), "default group");
            ((EditText)editor.dialog.findViewById(R.id.add_account_account)).setText(address);
            ((EditText)editor.dialog.findViewById(R.id.add_account_password)).setText("Synthetic-NoSearch");
            click(editor.dialog.getButton(AlertDialog.BUTTON_POSITIVE));
        });
    }
    private void seed(String address, int count) {
        main(() -> history.recordAccountOnly(address, "QA-only", "", null, id -> {}));
        until(() -> history.entries().size() == count, "seed account");
    }
    int run() {
        check("cn.local.accountmanager.qa".equals(host.getPackageName()), "QA package only");
        check(history.entries().isEmpty() && history.catalog().items().isEmpty(), "isolated empty store");
        press(R.id.nav_history);
        until(() -> search().getHeight() > 0, "search layout");
        main(() -> {
            check(!search().isSaveEnabled() && search().getImportantForAutofill() == View.IMPORTANT_FOR_AUTOFILL_NO
                    && (search().getImeOptions() & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0, "private search");
            int min = AppPalette.dp(host, 48);
            check(search().getHeight() >= min && host.findViewById(R.id.organization_filter).getHeight() >= min, "touch target size");
        });
        press(R.id.organization_manage);
        until(() -> sheet().findViewById(R.id.organization_apply).getHeight() > 0, "manager layout");
        main(() -> secure(sheet()));
        inSheet("create-group"); name("工作");
        until(() -> history.catalog().items(true).size() == 1, "create group");
        Category work = history.catalog().items(true).get(0);
        inSheet("create-group"); name(" 工作 ");
        main(() -> { check(prompt().isShowing(), "duplicate stays in dialog"); prompt().dismiss(); });
        inSheet("create-tag"); name("开发");
        until(() -> history.catalog().items(false).size() == 1, "create tag");
        Category dev = history.catalog().items(false).get(0);
        apply();
        page("group:" + work.id());
        add("desk@example.com", "工作");
        until(() -> history.entries().size() == 1, "group-aware save");
        String first = history.entries().get(0).id;
        check(history.find(first).placement.group().equals(work), "saved into selected group");
        page("classify:" + first); inSheet("new-tag"); name("草稿");
        inSheet("sheet-cancel");
        check(history.catalog().items(false).size() == 1 && history.find(first).placement.tags().isEmpty(), "cancel leaves no category");
        page("classify:" + first); inSheet("pick:" + dev.id()); inSheet("new-tag"); name("常用"); apply();
        until(() -> history.find(first).placement.tags().size() == 2, "save two tags");
        Category common = history.catalog().items(false).get(1);
        main(() -> history.load());
        until(() -> history.find(first).placement.has(common.id()), "encrypted catalog reload");
        page("group:all"); add("second@example.com", "未分组");
        until(() -> history.entries().size() == 2, "second account");
        String second = history.entries().get(0).id;
        page("classify:" + second); inSheet("pick:" + dev.id()); apply();
        until(() -> history.find(second).placement.has(dev.id()), "shared tag");
        main(() -> search().setText("ＤＥＳＫ　工作 开发")); hasRow(first, true); hasRow(second, false);
        main(() -> search().setText("Synthetic-NoSearch")); hasRow(first, false); hasRow(second, false);
        main(() -> search().setText("second"));
        page("group:" + work.id()); hasRow(second, false); page("find-all"); hasRow(second, true);
        main(() -> { check("second".equals(search().getText().toString()), "keep query"); search().setText(""); });
        page("tag:" + dev.id()); hasRow(first, true); hasRow(second, true);
        press(R.id.organization_filter);
        until(() -> sheet().findViewById(R.id.organization_apply).getHeight() > 0, "filter layout");
        main(() -> {
            secure(sheet());
            TextView submit = sheet().findViewById(R.id.organization_apply);
            check(submit.isShown() && submit.getHeight() >= AppPalette.dp(host, 48), "visible fixed submit");
        });
        inSheet("filter-tag:" + common.id()); inSheet("filter-all");
        main(() -> {
            TextView apply = sheet().findViewById(R.id.organization_apply);
            check(apply.getText().toString().contains("1"), "draft AND preview");
        });
        inSheet("sheet-cancel"); hasRow(second, true);
        press(R.id.organization_filter); inSheet("filter-tag:" + common.id()); inSheet("filter-all");
        inSheet("filter-otp:MISSING"); inSheet("filter-due:FOREVER"); apply();
        hasRow(first, true); hasRow(second, false);
        main(() -> check(ui().filter.count() == 3, "active dimensions"));
        press(R.id.organization_filter); inSheet("reset-filters"); inSheet("sheet-cancel"); hasRow(second, false);
        press(R.id.organization_filter); inSheet("reset-filters"); apply(); hasRow(second, true);
        page("group:" + work.id());
        page("classify:" + first); inSheet("move:"); apply();
        until(() -> page().findViewWithTag("undo-entry") != null && history.find(first).placement.group() == null, "moved out of view");
        hasRow(first, false); page("reveal-entry"); hasRow(first, true); page("undo-entry");
        until(() -> history.find(first).placement.has(work.id()), "undo classification only");
        page("group:" + work.id());
        AtomicReference<AlertDialog> export = new AtomicReference<>();
        main(() -> {
            List<HistoryEntry> results = ui().filter.select(history.entries(), System.currentTimeMillis());
            export.set(TransferDialogs.export(host, results, (selected, legacy) -> {}));
        });
        until(() -> export.get().getButton(AlertDialog.BUTTON_NEUTRAL).getWidth() > 0, "export actions laid out");
        main(() -> {
            AlertDialog dialog = export.get();
            secure(dialog);
            check(dialog.getListView().getCount() == 1 && dialog.getListView().getCheckedItemCount() == 0, "scoped unchecked export");
            CheckBox legacy = dialog.findViewById(R.id.legacy_export);
            check(!legacy.isChecked(), "keeps categories by default");
            click(dialog.getButton(AlertDialog.BUTTON_NEUTRAL));
            check(dialog.getListView().getCheckedItemCount() == 1, "select visible only");
            dialog.dismiss();
        });
        press(R.id.organization_manage); inSheet("rename:" + work.id()); name("研发");
        until(() -> history.find(first).placement.groupName().equals("研发"), "rename keeps stable group");
        inSheet("delete:" + work.id());
        main(() -> {
            secure(prompt());
            TextView message = prompt().findViewById(android.R.id.message);
            check(message.getText().toString().contains("1"), "delete impact count");
            click(prompt().getButton(AlertDialog.BUTTON_POSITIVE));
        });
        until(() -> history.catalog().items(true).isEmpty() && ui().filter.groupId == null, "delete scope returns to all");
        apply(); hasRow(first, true); hasRow(second, true);
        page("tag:" + dev.id()); press(R.id.organization_manage); inSheet("delete:" + dev.id());
        main(() -> click(prompt().getButton(AlertDialog.BUTTON_POSITIVE)));
        until(() -> ui().filter.tags.isEmpty() && !history.find(first).placement.has(dev.id()), "deleted tag removed everywhere");
        apply();
        main(() -> search().setText("desk")); press(R.id.nav_parse); press(R.id.nav_history);
        main(() -> check(search().length() == 0 && ui().filter.count() == 0, "navigation forgets query"));
        for (int i = 3; i <= 10; i++) seed("qa" + i + "@example.com", i);
        add("extra@example.com", "未分组");
        main(() -> {
            AddAccountEditor editor = field(host, "accountEditor");
            AlertDialog confirm = field(editor, "confirm"); secure(confirm);
            click(confirm.getButton(AlertDialog.BUTTON_NEGATIVE));
            check(history.find(first) != null && history.entries().size() == 10, "cancel replacement preserves all");
            click(editor.dialog.getButton(AlertDialog.BUTTON_NEGATIVE));
        });
        press(R.id.nav_parse);
        main(() -> {
            ((EditText)host.findViewById(R.id.input)).setText("parse@example.com----Fixture----GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
            click(host.findViewById(R.id.parse));
        });
        until(() -> {
            AlertDialog dialog = field(host, "replaceConfirmation");
            return dialog != null && dialog.getButton(AlertDialog.BUTTON_POSITIVE).getWidth() > 0;
        }, "replacement actions laid out");
        main(() -> {
            AlertDialog dialog = field(host, "replaceConfirmation"); secure(dialog);
            click(dialog.getButton(AlertDialog.BUTTON_POSITIVE));
        });
        until(() -> history.find(first) == null && history.entries().size() == 10 && history.entries().get(0).hasOtp(),
                "confirmed replacement only");
        press(R.id.clear_input);
        return checks;
    }
}
