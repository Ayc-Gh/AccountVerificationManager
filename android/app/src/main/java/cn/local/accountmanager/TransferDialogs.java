package cn.local.accountmanager;

import android.app.*;
import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;
import cn.local.accountmanager.core.*;

final class TransferDialogs {
    static AlertDialog select(Activity activity, String title, List<HistoryEntry> source, Consumer<List<HistoryEntry>> callback) {
        AppPalette palette = AppPalette.from(activity);
        List<HistoryEntry> entries = HistoryModel.active(source, System.currentTimeMillis());
        String[] labels = new String[entries.size()]; boolean[] selected = new boolean[entries.size()];
        for (int i = 0; i < entries.size(); i++) labels[i] = entries.get(i).displayName() + (entries.get(i).pinned ? " · 已置顶" : "");
        AlertDialog dialog = PrivacyProtection.show(new AlertDialog.Builder(activity).setTitle(title)
                .setMultiChoiceItems(labels, selected, (d, which, checked) -> selected[which] = checked)
                .setNeutralButton("全选 / 取消", null).setNegativeButton("取消", null).setPositiveButton("继续", null));
        styleActions(dialog, palette);
        dialog.getListView().setDivider(new ColorDrawable(palette.line));
        dialog.getListView().setDividerHeight(AppPalette.dp(activity, 1));
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            boolean all = true; for (boolean b : selected) all &= b;
            for (int i = 0; i < selected.length; i++) { selected[i] = !all; dialog.getListView().setItemChecked(i, !all); }
        });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            List<HistoryEntry> chosen = new ArrayList<>(); for (int i = 0; i < selected.length; i++) if (selected[i] && !entries.get(i).expired(System.currentTimeMillis())) chosen.add(entries.get(i));
            if (chosen.isEmpty()) { Toast.makeText(activity, "请选择至少一条未到期记录。", Toast.LENGTH_SHORT).show(); return; }
            dialog.dismiss(); callback.accept(chosen);
        });
        return dialog;
    }
    static AlertDialog password(Activity activity, boolean exporting, Consumer<String> callback) {
        AppPalette palette = AppPalette.from(activity);
        LinearLayout box = new LinearLayout(activity); box.setOrientation(LinearLayout.VERTICAL);
        int pad = AppPalette.dp(activity, 24);
        box.setPadding(pad, AppPalette.dp(activity, 8), pad, AppPalette.dp(activity, 12));
        TextView note = new TextView(activity);
        note.setText(exporting ? "请记住导出文件的密码，以备导入时使用。" : "请输入创建这份加密备份时使用的密码。");
        note.setTextColor(palette.muted);
        box.addView(note);
        EditText password = input(activity, palette, "文件密码");
        EditText confirm = exporting ? input(activity, palette, "再次输入文件密码") : null;
        appendField(box, password);
        if (confirm != null) appendField(box, confirm);
        TextView error = new TextView(activity);
        error.setTextColor(palette.danger);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        error.setPadding(0, AppPalette.dp(activity, 8), 0, 0);
        error.setVisibility(View.GONE);
        box.addView(error);
        TextWatcher clearError = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { error.setVisibility(View.GONE); }
            @Override public void afterTextChanged(Editable value) {}
        };
        password.addTextChangedListener(clearError);
        if (confirm != null) confirm.addTextChangedListener(clearError);
        ScrollView scroll = new ScrollView(activity); scroll.addView(box);
        AlertDialog dialog = PrivacyProtection.show(new AlertDialog.Builder(activity).setTitle(exporting ? "设置导出文件密码" : "输入导入文件密码").setView(scroll).setNegativeButton("取消", null).setPositiveButton("继续", null));
        styleActions(dialog, palette);
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = password.getText().toString();
            boolean missing = value.isEmpty();
            if (missing || (confirm != null && !value.equals(confirm.getText().toString()))) {
                error.setText(missing ? "请输入文件密码。" : "两次输入的文件密码不同。");
                error.setVisibility(View.VISIBLE);
                if (missing) password.requestFocus(); else confirm.requestFocus();
                return;
            }
            password.setText(""); if (confirm != null) confirm.setText(""); dialog.dismiss(); callback.accept(value);
        });
        return dialog;
    }
    private static void appendField(LinearLayout box, EditText field) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = AppPalette.dp(box.getContext(), 12);
        box.addView(field, params);
    }
    private static EditText input(Activity activity, AppPalette palette, String hint) {
        EditText edit = new EditText(activity); edit.setHint(hint); edit.setTag(hint); edit.setSingleLine(true); edit.setSaveEnabled(false);
        edit.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO); edit.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        edit.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(1024)});
        styleField(edit, palette);
        return edit;
    }
    static void styleField(EditText field, AppPalette palette) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled}, palette.shape(field.getContext(), palette.subtle, 12, true));
        GradientDrawable focused = palette.shape(field.getContext(), palette.surface, 12, true);
        focused.setStroke(AppPalette.dp(field.getContext(), 2), palette.accent);
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        states.addState(new int[0], palette.shape(field.getContext(), palette.surface, 12, true));
        field.setBackground(states);
        field.setTextColor(palette.ink);
        field.setHintTextColor(palette.muted);
        field.setMinHeight(AppPalette.dp(field.getContext(), 48));
        int space = AppPalette.dp(field.getContext(), 12);
        field.setPaddingRelative(space, space, space, space);
    }
    static void styleActions(AlertDialog dialog, AppPalette palette) {
        for (int action : new int[]{AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_POSITIVE}) {
            Button button = dialog.getButton(action);
            if (button == null) continue;
            button.setAllCaps(false);
            button.setTextColor(new ColorStateList(
                    new int[][]{new int[]{-android.R.attr.state_enabled}, new int[0]},
                    new int[]{palette.muted, action == AlertDialog.BUTTON_POSITIVE ? palette.accent : palette.ink}
            ));
        }
    }
}
