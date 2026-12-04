package cn.local.accountmanager;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.view.WindowManager;
import android.view.autofill.AutofillManager;
import android.widget.*;
import androidx.core.graphics.Insets;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import cn.local.accountmanager.core.*;
import cn.local.accountmanager.storage.AuthorizedSessionStore;
import cn.local.accountmanager.storage.HistoryRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DateFormat;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;

/** System browser OAuth UI. Intents contain an opaque history ID only. */
public final class LoginActivity extends Activity implements LoginFlow.Listener {
    static final String SHOW_ACCOUNT_INFO = "show_account_info";
    private static final int ENABLE_AUTOFILL=207;
    private final Handler main=new Handler(Looper.getMainLooper());
    private TextView status,loginModeHelp,localAccount;
    private Button start,cpa,sub,finish;
    private Button copyAccount,copyPassword,copyCode;
    private enum LocalField { ACCOUNT, PASSWORD, OTP }
    private EditText callback;
    private Spinner mode;
    private AppPalette colors;
    private NumberFormat remainingNumber;
    private AppPalette.Tone planTone;
    private LinearLayout dashboardPanel;
    private TextView dashboardSummary,dashboardPlan,dashboardExpiry,dashboardFiveHours,dashboardSevenDays,dashboardCredits,dashboardStatus;
    private TextView dashboardWorkspaceSubscriptionStart,dashboardWorkspaceEntitlementExpiry;
    private TextView dashboardWorkspaceId,dashboardWorkspaceStatus;
    private TextView dashboardWorkspaceIdentity,dashboardWorkspaceMembership,dashboardBillingDetails,dashboardUsageMetadata;
    private TextView exportCompatibility;
    private Button dashboardWorkspaceBilling,dashboardWorkspaceMembers,dashboardCopyWorkspaceId,logout;
    private AlertDialog workspaceDetails;
    private OAuthLogin.Credential workspaceDetailsGrant;
    private AccountDashboard.Request workspaceDetailsRequest;
    private DetailPane workspaceDetailsPane;
    private int workspaceDetailsOffset;
    private boolean workspaceDetailsRefreshing;
    private record DetailPane(LoginFlow owner,boolean billing,ScrollView scroll,TextView summary,
                              LinearLayout rows,TextView status,Button refresh,Button previous,Button next) {}
    private DashboardUsageBar fiveHoursBar,sevenDaysBar;
    private Button dashboardRefresh,dashboardReset;
    private String recordId;
    private LoginFlow flow;
    private LoginFlow.EndNotice lastEndNotice;
    private HistoryRepository history;
    private AuthorizedSessionStore authorizationStore;
    private boolean restored,loadingAuthorization,logoutPending,storedAuthorizationProblem,defaultModeAfterLoad;
    private final HistoryRepository.Listener historyChanged=this::render;
    private final Runnable tick=new Runnable(){@Override public void run(){render();main.postDelayed(this,1000);}};
    @Override public void onCreate(Bundle state){
        super.onCreate(state);PrivacyProtection.apply(this);
        ManagerApplication app=(ManagerApplication)getApplication();
        history=app.history;authorizationStore=app.authorizations;recordId=getIntent().getStringExtra("record_id");
        flow=LoginFlow.active;if(flow!=null&&!flow.recordId.equals(recordId)){flow.close();flow=null;}
        if(flow!=null){flow.listener=this;restored=true;}
        colors=AppPalette.from(this);
        remainingNumber=NumberFormat.getNumberInstance(getResources().getConfiguration().getLocales().get(0));
        remainingNumber.setGroupingUsed(false);
        remainingNumber.setMaximumFractionDigits(2);
        ScrollView scroll=new ScrollView(this); scroll.setFillViewport(true); scroll.setBackgroundColor(colors.background);
        LinearLayout content=vertical(); int p=dp(20); content.setPadding(p,dp(12),p,p); scroll.addView(content); setContentView(scroll);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if(Build.VERSION.SDK_INT>=35){
            ViewCompat.setOnApplyWindowInsetsListener(scroll,(view,insets)->{
                Insets safe=insets.getInsets(WindowInsetsCompat.Type.systemBars()
                        |WindowInsetsCompat.Type.displayCutout()|WindowInsetsCompat.Type.ime());
                view.setPadding(safe.left,safe.top,safe.right,safe.bottom);
                return insets;
            });
            ViewCompat.requestApplyInsets(scroll);
        }
        boolean accountFirst=getIntent().getBooleanExtra(SHOW_ACCOUNT_INFO,false);
        title(content,getString(accountFirst?R.string.login_account_information:R.string.login_export_entry),24);
        buildLocalCredentials(content);
        if(accountFirst) buildDashboard(content,false);
        LinearLayout loginCard=card(content,colors.surface,12);
        title(loginCard,getString(R.string.login_form_title),18);
        title(loginCard,"选择登录方式",14);
        mode=picker(loginCard,new String[]{getString(R.string.login_mode_autofill),getString(R.string.login_mode_manual)});
        mode.setContentDescription("登录方式");
        loginModeHelp=dashboardLine(loginCard,"login-mode-help",14,colors.muted);
        start=button(loginCard,"打开官方网页",this::begin);styleButton(start,true);start.setTag("login-start");
        title(loginCard,"网页未自动返回时，粘贴地址栏中的完整 localhost 回调地址：",14);
        callback=new EditText(this);callback.setSingleLine(true);callback.setSaveEnabled(false);callback.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        callback.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);callback.setContentDescription("授权回调地址");
        callback.setTextColor(colors.ink);callback.setMinHeight(dp(48));callback.setPadding(dp(12),dp(8),dp(12),dp(8));
        callback.setBackground(colors.shape(this,colors.background,14,true));loginCard.addView(callback,spaced(0));
        finish=button(loginCard,"完成登录",()->{if(flow!=null){flow.complete(callback.getText().toString());callback.setText("");}});
        status=dashboardLine(loginCard,null,14,colors.onTint);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        logout=button(loginCard,getString(R.string.login_logout),this::confirmLogout);logout.setTag("login-logout");
        if(flow==null && getLastNonConfigurationInstance() instanceof LoginFlow.EndNotice previous){
            lastEndNotice=previous;
            status.setText(previous.text);
        }
        if(!accountFirst) buildDashboard(content,true);
        LinearLayout exports=card(content,colors.surface,12);title(exports,getString(R.string.login_export_title),18);
        title(exports,getString(R.string.login_export_privacy),14);
        exportCompatibility=dashboardLine(exports,null,13,colors.muted);
        cpa=button(exports,"生成 CPA 文件",()->export(false));sub=button(exports,"生成 sub2api 文件",()->export(true));
        button(content,getString(R.string.login_close),this::finish);
        int defaultMode=initialMethod().ordinal();
        if(flow!=null) {
            mode.setSelection(flow.login.method.ordinal());
        } else {
            int savedMode=state==null?defaultMode:state.getInt("mode",defaultMode);
            mode.setSelection(savedMode==OAuthLogin.Method.AUTOFILL.ordinal()?savedMode:OAuthLogin.Method.MANUAL.ordinal());
            defaultModeAfterLoad=state==null&&!history.loaded();
        }
        mode.setOnItemSelectedListener(onSelection(this::renderLoginModeHelp));
        render();
    }
    private void title(LinearLayout parent,String text,int sp){
        TextView view=dashboardLine(parent,null,sp,sp>=17?colors.ink:colors.muted);view.setText(text);
        if(sp>=17){ view.setTypeface(Typeface.DEFAULT,Typeface.BOLD);ViewCompat.setAccessibilityHeading(view,true); }
    }
    private Button button(LinearLayout parent,String label,Runnable action){
        Button button=new Button(this);button.setText(label);button.setAllCaps(false);button.setMinHeight(dp(48));
        button.setPadding(dp(12),dp(8),dp(12),dp(8));button.setOnClickListener(v->action.run());
        parent.addView(button,spaced(8));styleButton(button,false);return button;
    }
    private void styleButton(Button button,boolean primary) {
        int[][] states={{-android.R.attr.state_enabled},{}};
        int fill=primary?colors.accent:colors.subtle, ink=primary?colors.onAccent:colors.ink;
        GradientDrawable base=colors.shape(this,fill,14,false);
        base.setColor(new ColorStateList(states,new int[]{colors.background,fill}));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink,48)),
                base,colors.shape(this,0xffffffff,14,false)));
        button.setTextColor(new ColorStateList(states,new int[]{colors.muted,ink}));
    }
    @android.annotation.SuppressLint("ClickableViewAccessibility") // Native Spinner popup lacks FLAG_SECURE; this dialog announces its own click.
    private Spinner picker(LinearLayout parent,String[] values){
        // Keep the app-owned login method picker protected.
        Spinner s=new Spinner(this,Spinner.MODE_DIALOG){@Override public boolean performClick(){
            if(!isEnabled()) return false;
            sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED);
            PrivacyProtection.show(new AlertDialog.Builder(LoginActivity.this).setTitle(getContentDescription())
                    .setSingleChoiceItems(values,getSelectedItemPosition(),(dialog,which)->{setSelection(which);dialog.dismiss();})
                    .setNegativeButton(android.R.string.cancel,null));
            return true;
        }};
        s.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,values));parent.addView(s,new LinearLayout.LayoutParams(-1,-2));return s;
    }

    private AdapterView.OnItemSelectedListener onSelection(Runnable action) {
        return new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent,View view,int position,long id) { action.run(); }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        };
    }

    private OAuthLogin.Method selectedMethod() {
        return mode.getSelectedItemPosition()==OAuthLogin.Method.AUTOFILL.ordinal()?OAuthLogin.Method.AUTOFILL:OAuthLogin.Method.MANUAL;
    }

    private OAuthLogin.Method initialMethod() {
        HistoryEntry entry=history.find(recordId);
        return entry!=null&&!entry.account.isEmpty()&&autofillProblem(entry)==0?OAuthLogin.Method.AUTOFILL:OAuthLogin.Method.MANUAL;
    }

    private static boolean phoneRecord(HistoryEntry entry) {
        return entry!=null&&!OAuthLogin.normalizePhone(entry.account).isEmpty();
    }

    private int autofillProblem(HistoryEntry entry) {
        if(Build.VERSION.SDK_INT<LoginAutofillService.MIN_AUTOFILL_API) return R.string.login_one_time_autofill_unavailable;
        if(phoneRecord(entry)) return R.string.login_phone_choose_manual;
        if(entry!=null&&entry.password.isEmpty()) return R.string.login_passwordless_choose_manual;
        return 0;
    }

    private void renderLoginModeHelp() {
        HistoryEntry entry=history.find(recordId);
        boolean phone=phoneRecord(entry);
        String help;
        if(selectedMethod()==OAuthLogin.Method.AUTOFILL) {
            int problem=autofillProblem(entry);
            help=getString(problem==0?R.string.login_help_autofill:problem);
        } else {
            help=getString(R.string.login_help_web_openai);
            if(phone) help+="\n"+getString(R.string.login_help_web_phone_record);
        }
        if(!TextUtils.equals(loginModeHelp.getText(),help)) loginModeHelp.setText(help);
    }

    private void begin(){
        if(!history.loaded() || loadingAuthorization || logoutPending
                || (flow!=null && (flow.isExporting() || flow.managingAuthorization() || flow.exchanging.get()))) return;
        restored=true;
        lastEndNotice=null;
        HistoryEntry entry=history.failed()?null:history.find(recordId);if(entry==null||entry.account.isEmpty()){status.setText("请从包含账号的未到期历史记录开始登录。");return;}
        OAuthLogin.Method method=selectedMethod();
        boolean auto=method==OAuthLogin.Method.AUTOFILL;
        if(auto) {
            int problem=autofillProblem(entry);
            if(problem!=0) { status.setText(problem);return; }
            AutofillManager manager=getSystemService(AutofillManager.class);if(manager==null||!manager.hasEnabledAutofillServices()){
            PrivacyProtection.show(new AlertDialog.Builder(this).setTitle("启用历史账号自动填充").setMessage("系统只在你选择建议后填写。本应用仅在本次登录期间向已校验签名的 Chrome / Edge 官方登录页面提供所选记录。请在系统设置中选择本应用，再返回点击打开官方网页。")
                .setNegativeButton("取消",null).setPositiveButton("打开系统设置",(d,w)->{try{startActivityForResult(new Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE,Uri.parse("package:"+getPackageName())),ENABLE_AUTOFILL);}catch(ActivityNotFoundException e){status.setText("系统不支持此自动填充入口，可选择手动登录。");}}));return;
        }}
        LoginFlow next=null;
        try{
            next=new LoginFlow(history,entry,OAuthLogin.Provider.OPENAI,method,auto,authorizationStore);
            Intent browser=new Intent(Intent.ACTION_VIEW,Uri.parse(next.login.authorizationUrl()));browser.addCategory(Intent.CATEGORY_BROWSABLE);
            if(auto){String trusted=LoginAutofillService.browser(this);if(trusted==null)throw new IllegalArgumentException("自动填充需要官方 Chrome 或 Edge，请安装后重试，或选择手动登录。");browser.setPackage(trusted);}
            if(flow!=null)flow.close();flow=null;
            next.startServer();flow=next;LoginFlow.active=next;next.listener=this;startActivity(browser);render();
        }catch(Exception e){
            if(next!=null) next.close();
            if(flow==next) flow=null;
            status.setText(e instanceof IllegalArgumentException?e.getMessage():"无法打开网页或回调端口已被占用，请关闭其他登录窗口后重试。");
        }
    }
    private void render(){
        if(isDestroyed())return;
        renderLocalCredentials(localRecord());
        if(defaultModeAfterLoad&&history.loaded()) {
            defaultModeAfterLoad=false;
            mode.setSelection(initialMethod().ordinal());
        }
        restoreAuthorization();
        if(flow!=null){
            flow.expireIfInvalid();
            if(flow.closed){
                lastEndNotice=flow.endNotice;
                flow=null;
                status.setText(lastEndNotice.text==null?LoginFlow.EXPIRED_NOTICE:lastEndNotice.text);
            }
        }
        OAuthLogin.Credential credential=flow==null?null:flow.credential;
        boolean ready=credential!=null;
        boolean exporting=flow!=null&&flow.isExporting();
        boolean authorizing=flow!=null&&flow.managingAuthorization();
        boolean canExport=ready&&credential.canExportAt(System.currentTimeMillis())&&!authorizing;
        cpa.setEnabled(canExport&&!exporting);sub.setEnabled(canExport&&!exporting);
        finish.setEnabled(flow!=null&&!ready&&!flow.exchanging.get());
        exportCompatibility.setVisibility(ready&&!canExport&&!authorizing?View.VISIBLE:View.GONE);
        exportCompatibility.setText(credential!=null&&credential.expires>System.currentTimeMillis()
                ? credential.email.isEmpty()?R.string.login_export_link_email:R.string.login_export_workspace_reauthorize
                : R.string.login_export_wait_for_renewal);
        start.setEnabled(history.loaded()&&!loadingAuthorization&&!logoutPending&&!exporting&&!authorizing&&(flow==null||!flow.exchanging.get()));
        mode.setEnabled(!defaultModeAfterLoad&&!loadingAuthorization&&!logoutPending&&(flow==null||flow.remembered()&&!authorizing));
        if(lastEndNotice!=null&&lastEndNotice.authorizationRemovalFailed) storedAuthorizationProblem=true;
        logout.setVisibility(ready||storedAuthorizationProblem||logoutPending?View.VISIBLE:View.GONE);
        logout.setEnabled(!logoutPending);
        if(loadingAuthorization)start.setText(R.string.login_restoring);
        else start.setText(!history.loaded()?"正在读取历史记录…":flow==null?"打开官方网页":"重新开始登录");
        if(flow!=null && !TextUtils.equals(status.getText(),flow.notice)) status.setText(flow.notice);
        else if(flow==null && lastEndNotice!=null && !TextUtils.equals(status.getText(),lastEndNotice.text))
            status.setText(lastEndNotice.text);
        renderLoginModeHelp();
        renderDashboard();
    }

    private void buildLocalCredentials(LinearLayout content) {
        LinearLayout card=card(content,colors.surface,6);
        title(card,getString(R.string.login_local_credentials),18);
        localAccount=dashboardLine(card,null,15,colors.ink);
        localAccount.setId(R.id.login_local_account);
        localAccount.setSaveEnabled(false);
        localAccount.setMaxLines(2);
        localAccount.setEllipsize(TextUtils.TruncateAt.END);
        localAccount.setTextDirection(View.TEXT_DIRECTION_LTR);
        Configuration configuration=getResources().getConfiguration();
        boolean singleRow=configuration.screenWidthDp>=380&&configuration.fontScale<=1.15f;
        LinearLayout actions=new LinearLayout(this);
        actions.setOrientation(singleRow?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        card.addView(actions,spaced(0));
        copyAccount=button(actions,getString(R.string.login_local_copy_account),()->copyLocalCredential(LocalField.ACCOUNT));
        copyAccount.setId(R.id.login_copy_account);
        copyPassword=button(actions,getString(R.string.login_local_copy_password),()->copyLocalCredential(LocalField.PASSWORD));
        copyPassword.setId(R.id.login_copy_password);
        copyCode=button(actions,getString(R.string.login_local_copy_otp),()->copyLocalCredential(LocalField.OTP));
        copyCode.setId(R.id.login_copy_otp);
        if(singleRow) {
            for(int i=0;i<actions.getChildCount();i++) {
                LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,-2,1);
                size.topMargin=dp(8);
                if(i>0) size.setMarginStart(dp(6));
                actions.getChildAt(i).setLayoutParams(size);
            }
        }
    }

    private HistoryEntry localRecord() {
        return history.loaded()&&!history.failed()?history.find(recordId):null;
    }

    private void renderLocalCredentials(HistoryEntry entry) {
        boolean valid=entry!=null;
        boolean hasAccount=valid&&!entry.account.isEmpty();
        String name=hasAccount?entry.account:getString(valid?R.string.login_local_no_account
                :history.loaded()?R.string.login_local_record_unavailable:R.string.login_local_record_loading);
        if(!TextUtils.equals(localAccount.getText(),name)) localAccount.setText(name);
        copyAccount.setEnabled(hasAccount);
        copyPassword.setEnabled(valid&&!entry.password.isEmpty());
        copyCode.setEnabled(valid&&entry.hasOtp());
    }

    private void copyLocalCredential(LocalField field) {
        HistoryEntry entry=localRecord();
        renderLocalCredentials(entry);
        if(entry==null) return;
        String value=switch(field) {
            case ACCOUNT -> entry.account;
            case PASSWORD -> entry.password;
            case OTP -> entry.hasOtp()?entry.currentCode(Totp.now()):"";
        };
        if(value.isEmpty()) return;
        try {
            PrivacyProtection.copySensitive(this,value);
            Toast.makeText(this,R.string.login_local_copied,Toast.LENGTH_SHORT).show();
        } catch(SecurityException e) {
            Toast.makeText(this,R.string.login_local_copy_failed,Toast.LENGTH_SHORT).show();
        }
    }

    private void restoreAuthorization() {
        if(restored || flow!=null || !history.loaded() || history.failed() || logoutPending) return;
        restored=true;
        HistoryEntry entry=history.find(recordId);
        if(entry==null) return;
        loadingAuthorization=true;
        authorizationStore.run(()->{
            OAuthLogin.Credential grant=null;
            boolean failed=false;
            try { grant=authorizationStore.load(entry); }
            catch(Exception ignored) { failed=true; }
            OAuthLogin.Credential saved=grant;
            boolean failure=failed;
            main.post(()->{
                if(isDestroyed() || isFinishing()) return;
                loadingAuthorization=false;
                if(flow==null) {
                    if(failure) {
                        storedAuthorizationProblem=true;
                        status.setText(R.string.login_restore_failed);
                    } else if(saved!=null && history.find(recordId)!=null) {
                        LoginFlow restoredFlow=new LoginFlow(history,entry,OAuthLogin.Provider.OPENAI,false,authorizationStore);
                        if(restoredFlow.current()!=null) {
                            flow=restoredFlow; LoginFlow.active=restoredFlow;restoredFlow.listener=this;
                            mode.setSelection(OAuthLogin.Method.MANUAL.ordinal());
                            restoredFlow.restore(saved);
                        } else restoredFlow.close();
                    }
                }
                render();
            });
        });
    }

    private void confirmLogout() {
        if(logoutPending) return;
        LoginFlow owner=flow;
        if(owner==null&&!storedAuthorizationProblem) return;
        PrivacyProtection.show(new AlertDialog.Builder(this).setTitle(R.string.login_logout)
                .setMessage(R.string.login_confirm_logout).setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(R.string.login_logout,(dialog,which)->logout(owner)));
    }

    private void logout(LoginFlow owner) {
        if(flow!=owner || logoutPending) return;
        logoutPending=true;
        if(owner!=null) owner.logout(this::logoutCompleted);
        else authorizationStore.run(()->{
            boolean removed=false;
            try { authorizationStore.remove(recordId); removed=true; }
            catch(Exception ignored) { /* Report the fixed error below. */ }
            boolean success=removed;
            main.post(()->logoutCompleted(success));
        });
        render();
    }

    private void logoutCompleted(boolean success) {
        if(isDestroyed()) return;
        logoutPending=false;
        storedAuthorizationProblem=!success;
        lastEndNotice=new LoginFlow.EndNotice();
        lastEndNotice.text=getString(success?R.string.login_logout_done:R.string.login_logout_failed);
        render();
    }
    @Override public void updated(){main.post(this::render);}
    private void buildDashboard(LinearLayout content,boolean showHeading) {
        if(showHeading) title(content,getString(R.string.login_dashboard_title),18);
        dashboardSummary=dashboardLine(content,null,14,colors.onTint);
        dashboardSummary.setBackground(colors.shape(this,colors.tint,18,false));
        dashboardSummary.setPadding(dp(16),dp(12),dp(16),dp(12));

        dashboardPanel=vertical();
        dashboardPanel.setTag("account-dashboard");
        content.addView(dashboardPanel,spaced(0));

        dashboardRefresh=button(dashboardPanel,getString(R.string.login_dashboard_refresh),this::refreshAccountInformation);
        dashboardRefresh.setTag("account-refresh");
        dashboardStatus=dashboardLine(dashboardPanel,"account-state",13,colors.muted);
        dashboardStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);

        LinearLayout planCard=card(dashboardPanel,colors.tint,0);
        TextView caption=dashboardLine(planCard,null,13,colors.onTint);
        caption.setText(R.string.login_dashboard_plan_label);
        dashboardPlan=dashboardLine(planCard,"account-plan",19,colors.ink);
        dashboardPlan.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        dashboardPlan.setPadding(dp(12),dp(6),dp(12),dp(6));
        LinearLayout.LayoutParams badge=new LinearLayout.LayoutParams(-2,-2);
        badge.topMargin=dp(2); badge.bottomMargin=dp(6);
        dashboardPlan.setLayoutParams(badge);
        dashboardWorkspaceIdentity=dashboardLine(planCard,"account-workspace",15,colors.ink);
        dashboardWorkspaceIdentity.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        dashboardWorkspaceId=dashboardLine(planCard,"account-workspace-id",14,colors.onTint);
        dashboardWorkspaceStatus=dashboardLine(planCard,"account-workspace-status",14,colors.onTint);
        dashboardWorkspaceMembership=dashboardLine(planCard,"account-workspace-membership",14,colors.onTint);
        dashboardCopyWorkspaceId=button(planCard,getString(R.string.login_dashboard_workspace_copy_id),this::copyWorkspaceId);
        dashboardCopyWorkspaceId.setTag("account-workspace-copy-id");
        dashboardWorkspaceSubscriptionStart=dashboardLine(planCard,"account-workspace-subscription-start",14,colors.onTint);
        dashboardExpiry=dashboardLine(planCard,"account-expiry",14,colors.onTint);
        dashboardWorkspaceEntitlementExpiry=dashboardLine(planCard,"account-workspace-entitlement-expiry",14,colors.onTint);
        dashboardBillingDetails=dashboardLine(planCard,"account-billing-details",14,colors.onTint);
        dashboardWorkspaceBilling=button(planCard,getString(R.string.login_dashboard_workspace_billing),()->showWorkspaceDetails(true));
        dashboardWorkspaceBilling.setTag("account-workspace-billing");
        dashboardWorkspaceMembers=button(planCard,getString(R.string.login_dashboard_workspace_members),()->showWorkspaceDetails(false));
        dashboardWorkspaceMembers.setTag("account-workspace-members");

        LinearLayout usageCard=card(dashboardPanel,colors.surface,12);
        dashboardFiveHours=quotaLabel(usageCard,R.string.login_dashboard_five_hours_label,"account-five-hour",0);
        fiveHoursBar=quotaBar(usageCard,"account-five-hour-bar");
        dashboardSevenDays=quotaLabel(usageCard,R.string.login_dashboard_seven_days_label,"account-seven-day",12);
        sevenDaysBar=quotaBar(usageCard,"account-seven-day-bar");
        dashboardUsageMetadata=dashboardLine(usageCard,"account-usage-details",14,colors.muted);
        dashboardUsageMetadata.setLayoutParams(spaced(8));

        LinearLayout actions=card(dashboardPanel,colors.surface,12);
        dashboardCredits=dashboardLine(actions,"account-credits",15,colors.ink);
        dashboardCredits.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        dashboardReset=button(actions,getString(R.string.login_dashboard_reset),this::confirmReset);
        dashboardReset.setTag("account-reset");styleButton(dashboardReset,true);
    }

    private TextView dashboardLine(LinearLayout parent,String tag,int sp,int color) {
        TextView view=new TextView(this);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setLineSpacing(dp(2),1);
        view.setPadding(0,dp(3),0,dp(3));
        if(tag!=null) view.setTag(tag);
        parent.addView(view,spaced(0));
        return view;
    }

    private TextView quotaLabel(LinearLayout parent,int title,String tag,int top) {
        TextView heading=dashboardLine(parent,null,15,colors.ink);
        heading.setText(title);
        heading.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        heading.setLayoutParams(spaced(top));
        return dashboardLine(parent,tag,14,colors.muted);
    }

    private DashboardUsageBar quotaBar(LinearLayout parent,String tag) {
        DashboardUsageBar bar=new DashboardUsageBar(this,colors);
        bar.setTag(tag);
        LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-1,dp(8));
        size.topMargin=dp(6); parent.addView(bar,size);
        return bar;
    }

    private LinearLayout vertical() {
        LinearLayout layout=new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout card(LinearLayout parent,int fill,int top) {
        LinearLayout card=vertical();
        card.setBackground(colors.shape(this,fill,22,fill==colors.surface));
        card.setPadding(dp(16),dp(13),dp(16),dp(16));
        parent.addView(card,spaced(top));
        return card;
    }

    private LinearLayout.LayoutParams spaced(int top) {
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.topMargin=dp(top);
        return params;
    }

    private int dp(float value) { return AppPalette.dp(this,value); }

    private void renderDashboard() {
        LoginFlow owner=flow;
        OAuthLogin.Credential credential=owner==null?null:owner.credential;
        if(workspaceDetails!=null && (credential==null || workspaceDetailsPane==null || workspaceDetailsGrant==null
                || owner!=workspaceDetailsPane.owner()
                || !credential.accountId.equals(workspaceDetailsGrant.accountId)
                || !workspaceDetailsRefreshing && (workspaceDetailsGrant!=credential || credential.expires<=System.currentTimeMillis())))
            workspaceDetails.dismiss();
        if (credential==null) {
            dashboardPanel.setVisibility(View.GONE);
            dashboardPlan.setText(null); dashboardExpiry.setText(null); dashboardFiveHours.setText(null);
            renderWorkspaceSubscription(null,null,false);
            renderWorkspace(null,null,null,null,false);
            renderUsageMetadata(null,0);
            dashboardSevenDays.setText(null); dashboardCredits.setText(null); dashboardStatus.setText(null);
            fiveHoursBar.setRemaining(null);sevenDaysBar.setRemaining(null);
            dashboardSummary.setVisibility(View.VISIBLE);
            dashboardSummary.setText(R.string.login_dashboard_sign_in);
            return;
        }
        dashboardSummary.setVisibility(View.GONE);
        dashboardPanel.setVisibility(View.VISIBLE);
        AccountDashboard.Snapshot data=owner.dashboardFor(credential);
        updateWorkspaceDetails(owner,credential,data);
        long now=System.currentTimeMillis();
        String unknown=getString(R.string.login_dashboard_unknown);
        boolean busy=owner.dashboardBusy();
        String plan=data!=null ? data.plan() : AccountDashboard.authorizationPlan(credential);
        boolean authPlan=data==null || data.planFromAuthorization();
        String value=plan.isEmpty() ? unknown : displayPlan(plan);
        if (!plan.isEmpty() && authPlan) value=getString(R.string.login_dashboard_authorized_plan,value);
        dashboardPlan.setText(value);
        AppPalette.Tone tone=switch (normalizePlan(plan)) {
            case "business_premium" -> colors.premium;
            case "business", "business_standard", "self_serve_business_usage_based", "team" -> colors.business;
            case "plus" -> colors.plus;
            default -> colors.neutral;
        };
        if(tone!=planTone) {
            planTone=tone;dashboardPlan.setTextColor(tone.ink());
            dashboardPlan.setBackground(colors.shape(this,tone.fill(),14,false));
        }
        Long expiry=data==null ? null : data.subscriptionExpiresAt();
        dashboardExpiry.setText(getString(R.string.login_dashboard_expiry,dateOrUnknown(expiry)));
        AccountDashboard.Workspace selected=currentWorkspace(credential,data);
        boolean workspacePlan=isWorkspace(plan,selected);
        renderWorkspaceSubscription(data==null?null:data.subscriptionStartsAt(),data==null?null:data.workspaceEntitlementExpiresAt(),workspacePlan);
        renderWorkspace(owner,credential,selected,data,workspacePlan);
        renderQuota(dashboardFiveHours,fiveHoursBar,data==null?null:data.fiveHours(),now);
        renderQuota(dashboardSevenDays,sevenDaysBar,data==null?null:data.sevenDays(),now);
        renderUsageMetadata(data==null?null:data.usageMetadata(),now);
        Long cards=data==null ? null : data.availableCredits();
        Long applicable=data==null ? null : data.applicableCredits();
        String count=cards==null ? unknown : getString(R.string.login_dashboard_card_count,cards);
        if (cards!=null && applicable!=null && !applicable.equals(cards))
            count=getString(R.string.login_dashboard_card_applicable,cards,applicable);
        dashboardCredits.setText(getString(R.string.login_dashboard_credits,count));
        String notice=owner.dashboardNotice;
        if (data!=null && !busy) {
            String readNotice=switch (data.readState()) {
                case REAUTHENTICATE -> getString(R.string.login_dashboard_reauthenticate);
                case UNAVAILABLE -> getString(R.string.login_dashboard_unavailable);
                case READY -> "";
            };
            if (!readNotice.isEmpty()) notice=notice.isEmpty()?readNotice:notice+" "+readNotice;
        }
        if(!TextUtils.equals(dashboardStatus.getText(),notice)) dashboardStatus.setText(notice);
        dashboardStatus.setVisibility(notice.isEmpty()?View.GONE:View.VISIBLE);
        dashboardRefresh.setEnabled(!busy);
        boolean retry=owner.resetUnresolved();
        dashboardReset.setText(retry?R.string.login_dashboard_retry_reset:R.string.login_dashboard_reset);
        dashboardReset.setEnabled(retry?owner.canRetryReset():owner.canResetDashboard(data,now));
    }

    private void renderWorkspaceSubscription(Long start,Long entitlementExpiry,boolean visible) {
        dashboardWorkspaceSubscriptionStart.setVisibility(visible?View.VISIBLE:View.GONE);
        dashboardWorkspaceEntitlementExpiry.setVisibility(visible?View.VISIBLE:View.GONE);
        dashboardWorkspaceMembers.setVisibility(visible?View.VISIBLE:View.GONE);
        dashboardWorkspaceSubscriptionStart.setText(visible
                ? getString(R.string.login_dashboard_workspace_subscription_start,dateOrUnknown(start)) : null);
        dashboardWorkspaceEntitlementExpiry.setText(visible
                ? getString(R.string.login_dashboard_workspace_entitlement_expiry,dateOrUnknown(entitlementExpiry)) : null);
    }

    private static boolean isWorkspace(String plan,AccountDashboard.Workspace selected) {
        return AccountDashboard.isWorkspacePlan(plan) || selected!=null && ("workspace".equals(selected.kind())
                || AccountDashboard.isWorkspacePlan(selected.plan()));
    }

    private static AccountDashboard.Workspace currentWorkspace(OAuthLogin.Credential credential,AccountDashboard.Snapshot data) {
        AccountDashboard.Workspace workspace=data==null?null:data.selectedWorkspace();
        return credential!=null && workspace!=null && credential.accountId.equals(workspace.id())?workspace:null;
    }

    private void renderWorkspace(LoginFlow owner,OAuthLogin.Credential credential,AccountDashboard.Workspace selected,
                                 AccountDashboard.Snapshot data,boolean workspacePlan) {
        boolean hasId=credential!=null&&!credential.accountId.isEmpty();
        field(dashboardWorkspaceIdentity,!hasId?"":getString(R.string.login_dashboard_workspace_current,workspaceName(selected)));
        field(dashboardWorkspaceId,!hasId?"":getString(R.string.login_dashboard_workspace_id,credential.accountId));
        field(dashboardWorkspaceStatus,!hasId?"":getString(R.string.login_dashboard_workspace_status,workspaceAccess(selected)));
        dashboardCopyWorkspaceId.setVisibility(hasId?View.VISIBLE:View.GONE);
        dashboardCopyWorkspaceId.setEnabled(hasId&&!owner.managingAuthorization());
        field(dashboardWorkspaceMembership,workspacePlan?String.join("\n",workspaceMembership(selected)):"");
        AccountDashboard.Billing billing=data==null?null:data.billing();
        field(dashboardBillingDetails,billing==null?"":String.join("\n",billingSummary(billing)));
        dashboardWorkspaceBilling.setVisibility(hasId?View.VISIBLE:View.GONE);
        dashboardWorkspaceMembers.setEnabled(workspacePlan&&owner!=null&&!owner.managingAuthorization());
        dashboardWorkspaceBilling.setEnabled(hasId&&!owner.managingAuthorization());
    }

    private void copyWorkspaceId() {
        LoginFlow owner=flow;
        if(owner==null) return;
        owner.expireIfInvalid();
        OAuthLogin.Credential credential=owner.credential;
        if(credential==null||owner.managingAuthorization()||credential.accountId.isEmpty()) {
            render(); return;
        }
        try {
            PrivacyProtection.copySensitive(this,credential.accountId);
            Toast.makeText(this,R.string.login_dashboard_workspace_id_copied,Toast.LENGTH_SHORT).show();
        } catch (SecurityException e) {
            Toast.makeText(this,R.string.login_dashboard_workspace_id_copy_failed,Toast.LENGTH_SHORT).show();
        }
    }

    private String workspaceName(AccountDashboard.Workspace workspace) {
        if(workspace!=null) {
            if(!workspace.name().isEmpty()) return workspace.name();
            if("personal".equals(workspace.kind())) return "个人空间";
        }
        return getString(R.string.login_dashboard_unknown);
    }

    private String workspaceAccess(AccountDashboard.Workspace workspace) {
        if(workspace!=null) {
            if(Boolean.TRUE.equals(workspace.deactivated())) return "已停用";
            if(Boolean.TRUE.equals(workspace.canAccessWithSession())) return "当前登录可访问";
            if(Boolean.FALSE.equals(workspace.canAccessWithSession())) return "当前登录不可访问";
        }
        return getString(R.string.login_dashboard_unknown);
    }

    private List<String> workspaceMembership(AccountDashboard.Workspace workspace) {
        String unknown=getString(R.string.login_dashboard_unknown);
        return List.of(getString(R.string.login_dashboard_workspace_role,workspace==null?unknown:memberRole(workspace.role())),
                getString(R.string.login_dashboard_workspace_seat,workspace==null?unknown:memberSeat(workspace.seat())));
    }

    private String memberRole(String role) {
        return switch(role) {
            case "owner" -> "所有者"; case "admin" -> "管理员"; case "member" -> "成员";
            case "analytics_viewer" -> "分析查看者"; default -> getString(R.string.login_dashboard_unknown);
        };
    }

    private String memberSeat(String seat) {
        return switch(seat) {
            case "standard" -> "Standard"; case "premium" -> "Premium";
            case "usage_based" -> "按量计费"; default -> getString(R.string.login_dashboard_unknown);
        };
    }

    private List<String> billingSummary(AccountDashboard.Billing billing) {
        List<String> rows=new ArrayList<>();
        detail(rows,"订阅状态",yesNo(billing.active(),"有效","未生效"));
        detail(rows,"续订",yesNo(billing.willRenew(),"自动续订","到期后不自动续订"));
        return rows;
    }

    private List<String> billingDetails(AccountDashboard.Billing billing) {
        List<String> rows=billingSummary(billing);
        detail(rows,"账单周期",switch(billing.cadence()) {
            case "month", "monthly" -> "每月"; case "year", "yearly", "annual" -> "每年"; default -> billing.cadence();
        });
        detail(rows,"结算币种",billing.currency());
        detail(rows,"购买渠道",billing.purchasePlatform());
        detail(rows,"下次续订日期",optionalDate(billing.renewsAt()));
        detail(rows,"计划取消日期",optionalDate(billing.cancelsAt()));
        detail(rows,"账单欠费",yesNo(billing.delinquent(),"有","无"));
        detail(rows,"欠费开始日期",optionalDate(billing.delinquentSince()));
        detail(rows,"账单宽限期结束",optionalDate(billing.graceEndsAt()));
        return rows;
    }

    private void renderUsageMetadata(AccountDashboard.UsageMetadata data,long now) {
        List<String> rows=new ArrayList<>();
        if(data!=null) {
            AccountDashboard.CodexCredits credits=data.credits();
            if(credits!=null) {
                String balance=Boolean.TRUE.equals(credits.unlimited())?"不限额":credits.balance();
                if(balance.isEmpty()) balance=yesNo(credits.hasCredits(),"有可用余额","无可用余额");
                detail(rows,"Codex 点数",balance);
            }
            AccountDashboard.SpendControl spend=data.spendControl();
            if(spend!=null) {
                String unit=spend.unit().isEmpty()?"":" "+spend.unit();
                detail(rows,"消费上限",spend.limit().isEmpty()?"":spend.limit()+unit);
                detail(rows,"已消费",spend.used().isEmpty()?"":spend.used()+unit);
                detail(rows,"剩余消费额度",spend.remaining().isEmpty()?"":spend.remaining()+unit);
                if(spend.remainingPercent()!=null) detail(rows,"剩余消费比例",spend.remainingPercent()+"%");
                detail(rows,"消费额度重置时间",optionalDate(spend.resetAt()));
                if(Boolean.TRUE.equals(spend.reached())) rows.add("已达到消费上限");
            }
            detail(rows,"用量状态",switch(data.restriction()) {
                case "rate_limit_reached" -> "已达到 Codex 用量限制";
                case "workspace_owner_credits_depleted" -> "工作空间的 Codex 点数已用完";
                case "workspace_member_credits_depleted" -> "成员的 Codex 点数已用完";
                case "workspace_owner_usage_limit_reached" -> "工作空间已达到消费上限";
                case "workspace_member_usage_limit_reached" -> "成员已达到消费上限";
                default -> Boolean.TRUE.equals(data.limitReached())?"已达到 Codex 用量限制"
                        :Boolean.FALSE.equals(data.allowed())?"Codex 用量当前受限"
                        :Boolean.FALSE.equals(data.ordinaryUsageAllowed())?"标准用量当前受限":"";
            });
            for(AccountDashboard.AdditionalLimit limit:data.additionalLimits()) {
                String label=limit.name().isEmpty()?limit.feature():limit.name();
                if(label.isEmpty()) label="其他用量";
                if(limit.primary()!=null) detail(rows,label,displayWindow(limit.primary(),now));
                if(limit.secondary()!=null) detail(rows,label,displayWindow(limit.secondary(),now));
            }
        }
        field(dashboardUsageMetadata,String.join("\n",rows));
    }

    private void field(TextView view,String value) {
        if(!TextUtils.equals(view.getText(),value)) view.setText(value);
        view.setVisibility(value.isEmpty()?View.GONE:View.VISIBLE);
    }

    private static void detail(List<String> rows,String label,String value) {
        if(!value.isEmpty()) rows.add(label+"："+value);
    }

    private static String yesNo(Boolean value,String yes,String no) {
        return value==null?"":value?yes:no;
    }

    private void showWorkspaceDetails(boolean billing) {
        LoginFlow owner=flow;
        if(owner==null||workspaceDetails!=null&&workspaceDetails.isShowing()) return;
        owner.expireIfInvalid();
        OAuthLogin.Credential credential=owner.credential;
        if(credential==null||credential.accountId.isEmpty()||credential.expires<=System.currentTimeMillis()
                ||owner.managingAuthorization()) { render(); return; }
        AccountDashboard.Snapshot account=owner.dashboardFor(credential);
        String plan=account==null ? AccountDashboard.authorizationPlan(credential) : account.plan();
        AccountDashboard.Workspace workspace=currentWorkspace(credential,account);
        boolean workspacePlan=isWorkspace(plan,workspace);
        if(!billing&&!workspacePlan) { render(); return; }
        cancelDetailRead();
        LinearLayout content=vertical();
        content.setPadding(dp(24),dp(6),dp(24),dp(14));
        Button refresh=button(content,getString(R.string.login_dashboard_refresh),this::refreshAccountInformation);
        refresh.setTag("workspace-details-refresh");
        refresh.setEnabled(!owner.dashboardBusy());
        Button previous=null,next=null;
        if(!billing) {
            LinearLayout pagination=new LinearLayout(this);
            content.addView(pagination,spaced(0));
            previous=button(pagination,"上一页",()->{});
            next=button(pagination,"下一页",()->{});
            previous.setTag("workspace-members-prev");
            next.setTag("workspace-members-next");
            LinearLayout.LayoutParams first=new LinearLayout.LayoutParams(0,-2,1);
            first.setMarginEnd(dp(8));
            previous.setLayoutParams(first);
            next.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        }
        ScrollView scrolling=new ScrollView(this);
        content.addView(scrolling,spaced(0));
        LinearLayout body=vertical();
        scrolling.addView(body);
        TextView detailSummary=dashboardLine(body,null,15,colors.ink);
        title(body,billing?"近期发票":"成员列表",17);
        TextView detailStatus=dashboardLine(body,"workspace-details-network-state",14,colors.muted);
        detailStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout extra=vertical();
        body.addView(extra,spaced(4));
        DetailPane pane=new DetailPane(owner,billing,scrolling,detailSummary,extra,detailStatus,refresh,previous,next);
        workspaceDetailsPane=pane;
        workspaceDetailsOffset=0;
        workspaceDetailsRefreshing=false;
        workspaceDetailsGrant=credential;
        workspaceDetails=PrivacyProtection.show(new AlertDialog.Builder(this)
                .setTitle(billing?R.string.login_dashboard_workspace_billing_title:R.string.login_dashboard_workspace_members_title)
                .setView(content).setPositiveButton(R.string.login_close,null));
        workspaceDetails.setOnDismissListener(dialog->{
            if(workspaceDetails==dialog) {
                cancelDetailRead();
                workspaceDetails=null;
                workspaceDetailsGrant=null;
                workspaceDetailsPane=null;
                workspaceDetailsRefreshing=false;
            }
        });
        loadWorkspaceDetails(pane,credential,account);
    }

    private void refreshAccountInformation() {
        if(flow==null) return;
        DetailPane pane=workspaceDetailsPane;
        if(workspaceDetails==null || !workspaceDetails.isShowing() || pane==null) {
            flow.refreshDashboard();
            return;
        }
        if(pane.owner()!=flow || flow.dashboardBusy() || workspaceDetailsRefreshing) return;
        workspaceDetailsRefreshing=true;
        cancelDetailRead();
        pane.refresh().setEnabled(false);
        field(pane.summary(),"");
        pane.rows().removeAllViews();
        if(!pane.billing()) {
            pane.previous().setEnabled(false);
            pane.next().setEnabled(false);
        }
        field(pane.status(),"正在刷新全部账号信息…");
        pane.owner().refreshDashboard();
    }

    private void updateWorkspaceDetails(LoginFlow owner,OAuthLogin.Credential credential,AccountDashboard.Snapshot account) {
        DetailPane pane=workspaceDetailsPane;
        if(pane==null || workspaceDetails==null || !workspaceDetails.isShowing()
                || pane.owner()!=owner || owner.credential!=credential) return;
        boolean busy=owner.dashboardBusy();
        pane.refresh().setEnabled(!busy);
        if(busy || !workspaceDetailsRefreshing) return;
        workspaceDetailsRefreshing=false;
        if(credential.expires<=System.currentTimeMillis()) {
            workspaceDetails.dismiss();
            return;
        }
        workspaceDetailsGrant=credential;
        if(account==null || account.readState()!=AccountDashboard.ReadState.READY) {
            field(pane.status(),owner.dashboardNotice.isEmpty()?getString(R.string.login_dashboard_unavailable):owner.dashboardNotice);
            return;
        }
        loadWorkspaceDetails(pane,credential,account);
    }

    private void loadWorkspaceDetails(DetailPane pane,OAuthLogin.Credential credential,AccountDashboard.Snapshot account) {
        String plan=account==null?AccountDashboard.authorizationPlan(credential):account.plan();
        AccountDashboard.Workspace workspace=currentWorkspace(credential,account);
        boolean workspacePlan=isWorkspace(plan,workspace);
        List<String> summary=new ArrayList<>();
        summary.add(getString(R.string.login_dashboard_workspace_current,workspaceName(workspace)));
        summary.add(getString(R.string.login_dashboard_workspace_id,credential.accountId));
        if(pane.billing()) {
            summary.add(getString(R.string.login_dashboard_workspace_plan,plan.isEmpty()?getString(R.string.login_dashboard_unknown):displayPlan(plan)));
            if(workspacePlan) summary.add(getString(R.string.login_dashboard_workspace_subscription_start,dateOrUnknown(account==null?null:account.subscriptionStartsAt())));
            summary.add(getString(R.string.login_dashboard_expiry,dateOrUnknown(account==null?null:account.subscriptionExpiresAt())));
            if(workspacePlan) summary.add(getString(R.string.login_dashboard_workspace_entitlement_expiry,dateOrUnknown(account==null?null:account.workspaceEntitlementExpiresAt())));
            AccountDashboard.Billing available=account==null?null:account.billing();
            if(available==null) summary.add(getString(R.string.login_dashboard_workspace_billing_unavailable));
            else summary.addAll(billingDetails(available));
            if(workspace!=null && "owner".equals(workspace.role())) readInvoiceDetails(pane.owner(),credential,workspace,pane);
            else field(pane.status(),workspacePlan?"只有当前工作空间的所有者可以读取近期发票。":"当前授权未提供近期发票。");
        } else {
            summary.add(getString(R.string.login_dashboard_workspace_status,workspaceAccess(workspace)));
            summary.addAll(workspaceMembership(workspace));
            if(workspacePlan) readMemberDetails(pane.owner(),credential,pane,workspaceDetailsOffset);
            else field(pane.status(),"当前授权无法查看工作空间成员列表。");
        }
        field(pane.summary(),String.join("\n",summary));
    }

    private void cancelDetailRead() {
        if(workspaceDetailsRequest!=null) {
            workspaceDetailsRequest.cancel();
        }
        workspaceDetailsRequest=null;
    }

    private boolean currentDetailRead(LoginFlow owner,OAuthLogin.Credential grant,AccountDashboard.Request request) {
        return workspaceDetailsRequest==request && workspaceDetails!=null && workspaceDetails.isShowing()
                && flow==owner && owner.credential==grant && grant.expires>System.currentTimeMillis();
    }

    private void readMemberDetails(LoginFlow owner,OAuthLogin.Credential grant,DetailPane pane,int offset) {
        if(workspaceDetails==null||workspaceDetailsGrant!=grant||flow!=owner||owner.credential!=grant) return;
        cancelDetailRead();
        workspaceDetailsOffset=offset;
        AccountDashboard.Request request=owner.detailRequest(grant);
        workspaceDetailsRequest=request;
        field(pane.status(),"正在读取成员和席位…");
        pane.rows().removeAllViews();
        pane.previous().setEnabled(false);
        pane.next().setEnabled(false);
        new Thread(()->{
            AccountDashboard.MembersPage response=null;
            try { response=owner.readMembers(grant,request,offset); }
            catch(CancellationException ignored) { return; }
            catch(Exception ignored) { /* The dialog shows a fixed message. */ }
            AccountDashboard.MembersPage page=response;
            main.post(()->{
                if(!currentDetailRead(owner,grant,request)) return;
                workspaceDetailsRequest=null;
                renderMemberPage(owner,grant,pane,page,offset);
            });
        },"workspace-members").start();
    }

    private void renderMemberPage(LoginFlow owner,OAuthLogin.Credential grant,DetailPane pane,AccountDashboard.MembersPage page,int offset) {
        pane.previous().setEnabled(offset>0);
        if(offset>0) pane.previous().setOnClickListener(view->readMemberDetails(owner,grant,pane,Math.max(0,offset-25)));
        if(page==null||page.state()!=AccountDashboard.DetailState.READY) {
            field(pane.status(),page!=null&&page.state()==AccountDashboard.DetailState.DENIED
                    ?"当前授权无法查看工作空间成员列表。":"暂时无法读取工作空间成员。");
            return;
        }
        String count=page.members().isEmpty()?"这一页没有可展示的成员。"
                :getString(R.string.login_dashboard_member_page,offset/page.limit()+1,page.members().size());
        if(page.total()!=null) count+=" · "+getString(R.string.login_dashboard_member_total,page.total());
        field(pane.status(),count);
        boolean more=page.total()!=null?(long)offset+page.limit()<page.total():page.members().size()==page.limit();
        if(more && offset<=Integer.MAX_VALUE-page.limit()) {
            pane.next().setEnabled(true);
            pane.next().setOnClickListener(view->readMemberDetails(owner,grant,pane,offset+page.limit()));
        }
        for(AccountDashboard.Member member:page.members()) {
            String name=member.name().isEmpty()?getString(R.string.login_dashboard_unknown):member.name();
            if(member.self()) name=getString(R.string.login_dashboard_member_self,name);
            TextView row=dashboardLine(pane.rows(),null,15,colors.ink);
            row.setText(getString(R.string.login_dashboard_member_row,name,memberRole(member.role()),memberSeat(member.seat())));
            row.setPadding(0,dp(6),0,dp(6));
        }
        pane.scroll().post(()->pane.scroll().scrollTo(0,0));
    }

    private void readInvoiceDetails(LoginFlow owner,OAuthLogin.Credential grant,AccountDashboard.Workspace workspace,DetailPane pane) {
        AccountDashboard.Request request=owner.detailRequest(grant);
        workspaceDetailsRequest=request;
        field(pane.status(),"正在读取近期发票…");
        new Thread(()->{
            AccountDashboard.InvoicesPage response=null;
            try { response=owner.readInvoices(grant,request,workspace); }
            catch(CancellationException ignored) { return; }
            catch(Exception ignored) { /* The dialog shows a fixed message. */ }
            AccountDashboard.InvoicesPage page=response;
            main.post(()->{
                if(!currentDetailRead(owner,grant,request)) return;
                workspaceDetailsRequest=null;
                renderInvoices(pane,page);
            });
        },"workspace-invoices").start();
    }

    private void renderInvoices(DetailPane pane,AccountDashboard.InvoicesPage page) {
        if(page==null||page.state()!=AccountDashboard.DetailState.READY) {
            field(pane.status(),page==null?"暂时无法读取近期发票。":switch(page.state()) {
                case DENIED -> "官方服务未向当前授权开放近期发票。";
                case OWNER_REQUIRED -> "只有当前工作空间的所有者可以读取近期发票。";
                default -> "暂时无法读取近期发票。";
            });
            return;
        }
        field(pane.status(),page.invoices().isEmpty()?"官方未返回近期发票。":"");
        for(AccountDashboard.Invoice invoice:page.invoices()) {
            List<String> rows=new ArrayList<>();
            detail(rows,"开具日期",optionalDate(invoice.createdAt()));
            detail(rows,"发票状态",switch(invoice.status()) {
                case "paid" -> "已支付"; case "open" -> "待支付"; case "draft" -> "草稿";
                case "void" -> "已作废"; case "uncollectible" -> "无法收款"; default -> invoice.status();
            });
            if(!invoice.amount().isEmpty()) detail(rows,invoice.paidAmount()?"实付金额":"应付金额",
                    invoice.currency().isEmpty()?invoice.amount():invoice.currency()+" "+invoice.amount());
            if(!rows.isEmpty()) dashboardLine(pane.rows(),null,15,colors.ink).setText(String.join("\n",rows));
        }
    }

    private String dateOrUnknown(Long date) {
        return date==null ? getString(R.string.login_dashboard_unknown) : DateFormat.getDateTimeInstance().format(new Date(date));
    }

    private String optionalDate(Long date) {
        return date==null?"":dateOrUnknown(date);
    }

    private void renderQuota(TextView label,DashboardUsageBar bar,AccountDashboard.Window window,long now) {
        bar.setRemaining(window==null?null:window.remainingPercent());
        label.setTextColor(bar.labelColor());
        String text=displayWindow(window,now);
        if(!TextUtils.equals(label.getText(),text)) label.setText(text);
    }

    private String displayWindow(AccountDashboard.Window window,long now) {
        if (window==null) return getString(R.string.login_dashboard_unknown);
        String remaining=displayRemaining(window.remainingPercent());
        if (window.resetAt()==null) return remaining;
        long seconds=Math.max(0,(window.resetAt()-now+999)/1000);
        if (seconds==0) return getString(R.string.login_dashboard_window,remaining,getString(R.string.login_dashboard_reset_elapsed));
        long days=seconds/86400, hours=seconds%86400/3600, minutes=seconds%3600/60;
        String countdown=days>0 ? getString(R.string.login_dashboard_countdown_days,days,hours)
                : hours>0 ? getString(R.string.login_dashboard_countdown_hours,hours,minutes)
                : getString(R.string.login_dashboard_countdown_minutes,minutes,seconds%60);
        return getString(R.string.login_dashboard_window,remaining,countdown);
    }

    private String displayRemaining(Double value) {
        if(value==null) return getString(R.string.login_dashboard_unknown);
        int rounded=BigDecimal.valueOf(value).setScale(2,RoundingMode.HALF_UP).movePointRight(2).intValue();
        if (value>0 && rounded==0) return getString(R.string.login_dashboard_remaining_less,remainingNumber.format(.01));
        if (value<25 && rounded==2500) return getString(R.string.login_dashboard_remaining_less,remainingNumber.format(25));
        if (value<50 && rounded==5000) return getString(R.string.login_dashboard_remaining_less,remainingNumber.format(50));
        return getString(R.string.login_dashboard_remaining,remainingNumber.format(rounded/100.0));
    }

    private static String displayPlan(String plan) {
        return switch (normalizePlan(plan)) {
            case "free" -> "Free";
            case "go" -> "Go";
            case "plus" -> "Plus";
            case "pro" -> "Pro";
            case "prolite" -> "Pro Lite";
            case "premium" -> "Premium";
            case "business" -> "Business";
            case "business_standard" -> "Business Standard";
            case "business_premium" -> "Business Premium";
            case "self_serve_business_usage_based" -> "Business（按量计费）";
            case "team" -> "Team";
            case "enterprise" -> "Enterprise";
            case "edu" -> "Edu";
            default -> plan;
        };
    }

    private static String normalizePlan(String plan) {
        return plan.toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
    }

    private void confirmReset() {
        LoginFlow owner=flow;
        if (owner==null) return;
        owner.expireIfInvalid();
        AccountDashboard.Snapshot offered=owner.dashboard;
        boolean retry=owner.resetUnresolved();
        if (!(retry ? owner.canRetryReset() : owner.canResetDashboard(offered,System.currentTimeMillis()))) { render(); return; }
        PrivacyProtection.show(new AlertDialog.Builder(this)
                .setTitle(retry?R.string.login_dashboard_retry_reset:R.string.login_dashboard_reset)
                .setMessage(retry?R.string.login_dashboard_confirm_retry:R.string.login_dashboard_confirm_reset)
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(R.string.login_dashboard_confirm,(dialog,which)->{
                    if (flow==owner) {
                        if (retry) owner.retryResetDashboard(); else owner.resetDashboard(offered);
                        render();
                    }
                }));
    }
    private void export(boolean sub2api){
        LoginFlow owner=flow;
        if(owner==null) return;
        LoginFlow.ExportRequest request=owner.beginExport(sub2api);
        render();
        if(request==null || flow!=owner) return;
        Intent save=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,(sub2api?"sub2api-":"codex-")+System.currentTimeMillis()+".json");
        try{startActivityForResult(save,request.code);}
        catch(ActivityNotFoundException | SecurityException e){owner.finishExport(request,"无法打开系统文件保存器，请重试。");}
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(!LoginFlow.ExportRequest.ownsCode(request)) return;
        if(flow!=null){
            Uri destination=result==RESULT_OK && data!=null ? data.getData() : null;
            flow.acceptExportResult(request,destination,getApplicationContext().getContentResolver());
            render();
        }else if(result==RESULT_OK && lastEndNotice==null){
            lastEndNotice=new LoginFlow.EndNotice();
            lastEndNotice.text="登录结果已失效，未写入文件。";
            status.setText(lastEndNotice.text);
        }
    }
    @Override protected void onStart(){super.onStart();history.listen(historyChanged);render();}
    @Override protected void onStop(){history.unlisten(historyChanged);super.onStop();}
    @Override protected void onResume(){super.onResume();main.post(tick);}
    @Override public Object onRetainNonConfigurationInstance(){return flow==null?lastEndNotice:flow.endNotice;}
    @Override protected void onSaveInstanceState(Bundle out){out.putInt("mode",mode.getSelectedItemPosition());super.onSaveInstanceState(out);}
    @Override protected void onPause(){main.removeCallbacks(tick);super.onPause();}
    @Override protected void onDestroy(){cancelDetailRead();main.removeCallbacksAndMessages(null);if(workspaceDetails!=null)workspaceDetails.dismiss();if(flow!=null)flow.releaseView(this,isChangingConfigurations());callback.setText("");super.onDestroy();}
}
