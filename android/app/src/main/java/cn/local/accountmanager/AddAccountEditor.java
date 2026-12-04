package cn.local.accountmanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.function.Consumer;
import cn.local.accountmanager.core.AccountData;
import cn.local.accountmanager.core.RetentionPeriod;
import cn.local.accountmanager.storage.HistoryRepository;

final class AddAccountEditor {
    static final class Draft {
        String account="", password="";
        RetentionPeriod retention;
        boolean saving, finished, discarded;
        String savedId;
        Consumer<String> receive;
    }

    final AlertDialog dialog;
    private final Draft draft;
    private final EditText account, password;
    private final CheckBox reveal;
    private final Button retention;
    private final TextView feedback;
    private final Consumer<String> receive;
    private final AppPalette palette;
    private boolean closed;

    AddAccountEditor(Activity activity,Draft draft,HistoryRepository history,Consumer<String> saved) {
        this.draft=draft;
        palette=AppPalette.from(activity);
        LinearLayout content=new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(activity,24),dp(activity,6),dp(activity,24),dp(activity,12));
        account=field(activity,R.id.add_account_account,R.string.account_add_account,
                InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        account.setSingleLine(true);
        account.setImeOptions(EditorInfo.IME_ACTION_NEXT|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        account.setNextFocusForwardId(R.id.add_account_password);
        account.setText(draft.account);
        content.addView(account);
        password=field(activity,R.id.add_account_password,R.string.account_add_password,
                InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD|InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        |InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        password.setMaxLines(3);
        password.setTransformationMethod(PasswordTransformationMethod.getInstance());
        password.setText(draft.password);
        LinearLayout.LayoutParams passwordSpacing=new LinearLayout.LayoutParams(-1,-2);
        passwordSpacing.topMargin=dp(activity,8);
        content.addView(password,passwordSpacing);
        reveal=new CheckBox(activity);
        reveal.setText(R.string.account_add_reveal);
        reveal.setTextColor(palette.ink);
        reveal.setOnCheckedChangeListener((button,checked)->{
            int selection=password.getSelectionEnd();
            password.setTransformationMethod(checked?null:PasswordTransformationMethod.getInstance());
            if(selection>=0&&selection<=password.length()) password.setSelection(selection);
        });
        content.addView(reveal);
        retention=new Button(activity);
        retention.setId(R.id.add_account_retention);
        retention.setAllCaps(false);
        retention.setTextColor(palette.ink);
        refreshRetention(activity);
        retention.setOnClickListener(v->ExpirationEditor.show(activity,draft.retention,0,false,
                value->{ draft.retention=value;refreshRetention(activity); }));
        content.addView(retention,new LinearLayout.LayoutParams(-1,-2));
        TextView webHelp=new TextView(activity);
        webHelp.setText(R.string.account_add_web_sign_in);
        webHelp.setTextColor(palette.muted);
        webHelp.setPadding(0,dp(activity,8),0,0);
        content.addView(webHelp);
        TextView loginHelp=new TextView(activity);
        loginHelp.setText(R.string.account_external_verification);
        loginHelp.setTextColor(palette.muted);
        loginHelp.setPadding(0,dp(activity,8),0,dp(activity,8));
        content.addView(loginHelp);
        feedback=new TextView(activity);
        feedback.setId(R.id.add_account_feedback);
        feedback.setTextColor(palette.danger);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedback.setVisibility(View.GONE);
        content.addView(feedback);
        ScrollView scroll=new ScrollView(activity);
        scroll.addView(content);
        dialog=PrivacyProtection.show(new AlertDialog.Builder(activity).setTitle(R.string.account_add_title)
                .setView(scroll).setNegativeButton(android.R.string.cancel,null).setPositiveButton(R.string.account_add_save,null));
        TransferDialogs.styleActions(dialog,palette);
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        receive=id->{
            if(closed||activity.isDestroyed()) return;
            if(id==null) {
                setSaving(false);
                showError(activity.getString(R.string.account_add_save_failed));
                return;
            }
            discard();
            dialog.dismiss();
            saved.accept(id);
        };
        draft.receive=receive;
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            if(draft.saving) return;
            snapshotFields();
            try(AccountData values=AccountData.accountOnly(draft.account,draft.password)) {
                setSaving(true);
                draft.finished=false;
                history.recordAccountOnly(values.account,values.password,"",draft.retention,id->{
                    draft.savedId=id;
                    draft.saving=false;
                    draft.finished=true;
                    if(draft.receive!=null) draft.receive.accept(id);
                });
            } catch(IllegalArgumentException error) { showError(error.getMessage()); }
        });
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setOnClickListener(v->{ discard();dialog.dismiss(); });
        dialog.setOnCancelListener(ignored->{ if(!activity.isChangingConfigurations()) discard(); });
        dialog.setOnDismissListener(ignored->close());
        setSaving(draft.saving);
        if(draft.finished) receive.accept(draft.savedId);
    }

    private EditText field(Activity activity,int id,int title,int type) {
        EditText view=new EditText(activity);
        view.setId(id);
        view.setHint(title);
        view.setInputType(type);
        view.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        view.setSaveEnabled(false);
        view.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        TransferDialogs.styleField(view,palette);
        return view;
    }

    private void refreshRetention(Activity activity) {
        String label=draft.retention==null?activity.getString(R.string.history_retention_permanent):draft.retention.label();
        retention.setText(activity.getString(R.string.history_retention_first_save,label));
    }

    private void setSaving(boolean saving) {
        draft.saving=saving;
        account.setEnabled(!saving);
        password.setEnabled(!saving);
        retention.setEnabled(!saving);
        reveal.setEnabled(!saving);
        feedback.setVisibility(View.GONE);
        dialog.setCancelable(!saving);
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setEnabled(!saving);
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setEnabled(!saving);
    }

    private void showError(String message) {
        feedback.setText(message);
        feedback.setVisibility(View.VISIBLE);
    }

    private void snapshotFields() {
        draft.account=account.getText().toString();
        draft.password=password.getText().toString();
    }

    private void discard() {
        draft.discarded=true;
        draft.account="";
        draft.password="";
    }

    Draft retainedDraft() {
        if(closed||draft.discarded) return null;
        if(!draft.saving) snapshotFields();
        return draft;
    }

    void close() {
        if(closed) return;
        closed=true;
        if(draft.receive==receive) draft.receive=null;
        account.setText("");
        password.setText("");
        if(dialog.isShowing()) dialog.dismiss();
    }

    private static int dp(Activity activity,int value) { return AppPalette.dp(activity,value); }
}
