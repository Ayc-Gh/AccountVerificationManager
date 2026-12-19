using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading.Tasks;
using System.Windows.Forms;
using AccountSplit2FA;

// Integration checks use only this test process's form and synthetic data.
internal static partial class UiChecks
{
    private static int passed;
    private static WindowsFormsSynchronizationContext uiContext;
    private const string Secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
    private static void Check(bool condition, string label) { if (!condition) throw new Exception("FAIL: " + label); passed++; }
    private static T Field<T>(Form form, string name) { return (T)form.GetType().GetField(name, BindingFlags.Instance | BindingFlags.NonPublic).GetValue(form); }
    private static void Call(Form form, string name, params object[] args) { form.GetType().GetMethod(name, BindingFlags.Instance | BindingFlags.NonPublic).Invoke(form, args); }
    private static void Layout(Control control) { control.PerformLayout(); foreach (Control child in control.Controls) Layout(child); }
    private static bool Fits(Control control) { return control.Width > 0 && control.Height > 0 && control.Left >= 0 && control.Top >= 0 && control.Right <= control.Parent.ClientSize.Width && control.Bottom <= control.Parent.ClientSize.Height; }
    private static void Preview(Form form, string checks, string name) {
        using (System.Drawing.Bitmap preview = new System.Drawing.Bitmap(form.Width, form.Height)) {
            form.DrawToBitmap(preview, new System.Drawing.Rectangle(0, 0, form.Width, form.Height));
            preview.Save(Path.Combine(checks, name), System.Drawing.Imaging.ImageFormat.Png);
        }
    }
    private static void ShowOffscreen(Form form) {
        form.StartPosition = FormStartPosition.Manual; form.Location = new System.Drawing.Point(-20000, -20000);
        form.Show(); Application.DoEvents(); Layout(form);
    }
    private static void CheckLoginDialog(string checks, HistoryStore store)
    {
        using (AccountData d = AccountParser.Parse("alice@example.com|SyntheticPassword|" + Secret, "|")) store.Record(d, false);
        HistoryEntry entry = store.Entries[0]; bool available = true;
        using (LoginDialog dialog = new LoginDialog(delegate { return available ? entry : null; })) {
            ShowOffscreen(dialog);
            ComboBox mode = Field<ComboBox>(dialog, "mode");
            int selectors = 0; bool heading = false, webHelp = false;
            foreach (Control control in mode.Parent.Controls) {
                if (control is ComboBox) selectors++;
                if (control is Label && control.Text == "ChatGPT / OpenAI（Codex）") heading = true;
                if (control is Label && control.Text.Contains("Google 或手机号")) webHelp = true;
            }
            Check(selectors == 1 && heading && webHelp && mode.Items.Count == 2 && mode.Items[0].ToString() == "自动填充（Edge / Chrome）" &&
                mode.Items[1].ToString() == "官方网页登录", "ChatGPT login offers only browser autofill and official web login with a static service heading");
            Check(!Field<Control>(dialog, "cpa").Enabled && !Field<Control>(dialog, "sub").Enabled && !Field<Control>(dialog, "finish").Enabled, "cannot export without successful login");
            Check(Field<TextBox>(dialog, "callback").UseSystemPasswordChar, "callback code masked in editor");
            foreach (string name in new string[] {"mode", "start", "finish", "callback", "cpa", "sub", "feedback"}) Check(Fits(Field<Control>(dialog, name)), "login control fits: " + name);
            OAuthLogin auto = PrepareSyntheticLogin(dialog, entry);
            Check(OAuthLogin.Query(new Uri(auto.AuthorizationUrl).Query)["login_hint"] == entry.Account,
                "password autofill retains the official OpenAI login hint");
            mode.SelectedIndex = 1;
            Preview(dialog, checks, "windows-v1.10.0-login.png");
            OAuthLogin flow = new OAuthLogin(LoginProvider.OpenAI, entry.Account);
            typeof(LoginDialog).GetField("login", BindingFlags.Instance | BindingFlags.NonPublic).SetValue(dialog, flow);
            typeof(LoginDialog).GetField("credential", BindingFlags.Instance | BindingFlags.NonPublic).SetValue(dialog, new LoginCredential(LoginProvider.OpenAI, entry.Account, "synthetic-access", "synthetic-refresh", "", "acct-demo", "", "", DateTime.UtcNow, DateTime.UtcNow.AddHours(1), flow.ClientId));
            Field<Control>(dialog, "cpa").Enabled = true; Field<Control>(dialog, "sub").Enabled = true;
            available = false;
            typeof(Timer).GetMethod("OnTick", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(Field<Timer>(dialog, "expiry"), new object[] {EventArgs.Empty});
            Check(Field<LoginCredential>(dialog, "credential") == null && Field<OAuthLogin>(dialog, "login") == null && !Field<Control>(dialog, "cpa").Enabled && !Field<Control>(dialog, "sub").Enabled, "expired or deleted record clears login and export state");
            Check(Field<ComboBox>(dialog, "mode").Enabled, "invalidated login can restart or change mode");
            dialog.Close();
        }
        foreach (Exception failure in new Exception[] { new IOException("synthetic read failure"), new InvalidDataException("synthetic invalid history") })
        using (LoginDialog dialog = new LoginDialog(delegate { throw failure; })) {
            ShowOffscreen(dialog);
            typeof(LoginDialog).GetField("login", BindingFlags.Instance | BindingFlags.NonPublic).SetValue(dialog, new OAuthLogin(LoginProvider.OpenAI, entry.Account));
            typeof(Timer).GetMethod("OnTick", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(Field<Timer>(dialog, "expiry"), new object[] {EventArgs.Empty});
            Check(Field<OAuthLogin>(dialog, "login") == null && !Field<Control>(dialog, "cpa").Enabled, "history read failure clears login without an unhandled timer exception");
            Check(Field<Label>(dialog, "feedback").Text.Contains("失效"), "history read failure explains disabled login state");
            dialog.Close();
        }
    }
    private static void CheckLoginRecordCopy(string checks, string folder)
    {
        const string email = "copy-fixture@example.com", exactPassword = "  a|b---c  ";
        HistoryStore store = new HistoryStore(Path.Combine(folder, "login-record-copy.bin"));
        HistoryEntry selected, other;
        using (AccountData item = AccountParser.Parse(email + "|" + exactPassword + "|" + Secret, "|")) selected = store.Record(item, false);
        using (AccountData item = AccountParser.Parse(email + "|OtherPassword|JBSWY3DPEHPK3PXP", "|")) other = store.Record(item, false);
        store.SetPinned(other.Id, true);
        List<string> copied = new List<string>();
        int reads = 0;
        using (LoginDialog dialog = new LoginDialog(delegate {
            reads++;
            HistoryEntry fresh = store.Find(selected.Id);
            return selected.HasSameCredentials(fresh) ? fresh : null;
        }, new CodexUsageClient(), writeRecordClipboard: copied.Add)) {
            ShowOffscreen(dialog);
            Field<Timer>(dialog, "expiry").Stop();
            Label identity = Field<Label>(dialog, "recordAccount"), notice = Field<Label>(dialog, "recordCopyNotice");
            TabControl tabs = Field<TabControl>(dialog, "tabs");
            string loginFeedback = Field<Label>(dialog, "feedback").Text;
            Check(identity.Text == email && notice.Text == "所选账号" && identity.Parent.Parent == tabs.Parent && !identity.Text.Contains(exactPassword) &&
                !identity.Text.Contains(Secret), "selected account is shown in the shared card without a password, seed or authorized-session dependency");
            string[] actions = { "copyRecordAccount", "copyRecordPassword", "copyRecordCode" };
            for (int i = 0; i < tabs.TabPages.Count; i++) {
                tabs.SelectedIndex = i; Layout(dialog);
                foreach (string action in actions) {
                    Control control = Field<Control>(dialog, action);
                    Check(control.Visible && control.Enabled && Fits(control) && control.Parent == identity.Parent,
                        "all copy actions are available before login from tab " + tabs.SelectedTab.Text);
                }
            }
            tabs.SelectedIndex = 0;
            Preview(dialog, checks, "windows-login-record-copy.png");
            int priorReads = reads;
            Click(dialog, "copyRecordAccount");
            Check(reads == priorReads + 1 && copied[copied.Count - 1] == email && notice.Text == "已复制账号", "account copy re-reads the exact record at click");
            Click(dialog, "copyRecordPassword");
            Check(copied[copied.Count - 1] == exactPassword && notice.Text == "已复制密码" && store.Entries[0].Id == other.Id,
                "password copy preserves separators and spaces and ignores the first record with the same email");
            long before = Totp.UnixNow();
            Click(dialog, "copyRecordCode");
            string code = copied[copied.Count - 1];
            Check((code == selected.CurrentCode(before) || code == selected.CurrentCode(Totp.UnixNow())) && notice.Text == "已复制验证码" &&
                Field<Label>(dialog, "feedback").Text == loginFeedback, "TOTP is computed at click and copy feedback is separate from login feedback");
            store.Delete(selected.Id);
            int beforeDeleted = copied.Count;
            Click(dialog, "copyRecordPassword");
            Check(copied.Count == beforeDeleted && identity.Text == "所选记录不可用" && !Field<Control>(dialog, "copyRecordAccount").Enabled &&
                !Field<Control>(dialog, "copyRecordPassword").Enabled && !Field<Control>(dialog, "copyRecordCode").Enabled,
                "deletion before the next poll prevents clipboard writes and disables all actions rather than falling back to the other same-email record");
            dialog.Close();
        }
        HistoryEntry hotp;
        using (AccountData item = SmartParser.Parse("otpauth://hotp/hotp-copy%40example.com?secret=" + Secret + "&counter=7")) hotp = store.Record(item, true);
        using (LoginDialog dialog = new LoginDialog(() => store.Find(hotp.Id), new CodexUsageClient(), writeRecordClipboard: copied.Add)) {
            ShowOffscreen(dialog);
            Check(!Field<Control>(dialog, "copyRecordPassword").Enabled, "HOTP record with no saved password disables that copy action");
            Click(dialog, "copyRecordCode");
            Check(copied[copied.Count - 1] == hotp.CurrentCode(0) && store.Find(hotp.Id).Counter == 7,
                "HOTP copy uses the stored current code without advancing the counter");
            dialog.Close();
        }
        HistoryEntry plain;
        using (AccountData item = AccountData.CreateAccountOnly("no-code@example.com", "")) plain = store.Record(item, false);
        bool expired = false;
        using (LoginDialog dialog = new LoginDialog(() => expired ? plain.WithManagement(DateTime.UtcNow.AddMinutes(-1), false) : plain,
            new CodexUsageClient(), writeRecordClipboard: copied.Add)) {
            ShowOffscreen(dialog);
            Field<Timer>(dialog, "expiry").Stop();
            Check(!Field<Control>(dialog, "copyRecordPassword").Enabled && !Field<Control>(dialog, "copyRecordCode").Enabled,
                "account-only record exposes only account copy");
            int priorCopies = copied.Count;
            expired = true;
            Click(dialog, "copyRecordAccount");
            Check(copied.Count == priorCopies && !Field<Control>(dialog, "copyRecordAccount").Enabled,
                "copy rechecks expiration even when the incoming delegate still returns the expired snapshot");
            dialog.Close();
        }
    }
    private static void CheckOfficialWebLogin(string checks, string folder)
    {
        HistoryStore store = new HistoryStore(Path.Combine(folder, "official-login-modes.bin"));
        HistoryEntry email, phone;
        using (AccountData entry = AccountData.CreateAccountOnly("google@example.com", "")) email = store.Record(entry, false);
        using (AccountData entry = AccountData.CreateAccountOnly("+1 (202) 555-0147", "SyntheticPassword")) phone = store.Record(entry, false);
        List<Uri> opened = new List<Uri>();
        using (LoginDialog dialog = new LoginDialog(() => email, new CodexUsageClient(), openOfficialPage: address => opened.Add(new Uri(address)))) {
            ShowOffscreen(dialog);
            ComboBox mode = Field<ComboBox>(dialog, "mode");
            Check(mode.SelectedIndex == 1 && Field<Control>(dialog, "start").Enabled, "passwordless email starts ready for official webpage sign-in");
            mode.SelectedIndex = 0;
            RunUsageOperation(dialog, "StartLogin");
            Check(opened.Count == 0 && Field<Label>(dialog, "feedback").Text.Contains("请选择官方网页登录"),
                "autofill guides a passwordless record to official web login before opening a browser");
            mode.SelectedIndex = 1;
            OAuthLogin openAi = OpenSyntheticOfficialLogin(dialog, email);
            Check(opened.Count == 1 && opened[0].GetLeftPart(UriPartial.Path) == "https://auth.openai.com/oauth/authorize" &&
                !OAuthLogin.Query(opened[0].Query).ContainsKey("login_hint") && Field<LoginBrowser>(dialog, "browser") == null,
                "manual login opens the exact official OAuth page without a login hint or autofill browser");
            Check(openAi.ExpectedEmail == email.Account,
                "manual OAuth remains bound to the selected email when launching without a hint");
            Preview(dialog, checks, "windows-official-web-login.png");
            dialog.Close();
        }
        using (LoginDialog dialog = new LoginDialog(() => phone, new CodexUsageClient(), openOfficialPage: address => opened.Add(new Uri(address)))) {
            ShowOffscreen(dialog);
            ComboBox mode = Field<ComboBox>(dialog, "mode");
            Check(mode.SelectedIndex == 1, "an international phone record defaults to official web login even when a password is saved");
            OAuthLogin flow = OpenSyntheticOfficialLogin(dialog, phone);
            Check(opened.Count == 2 && opened[1].Host == "auth.openai.com" && flow.ExpectedPhone == "+12025550147" &&
                !OAuthLogin.Query(opened[1].Query).ContainsKey("login_hint") && Field<LoginBrowser>(dialog, "browser") == null,
                "phone record opens the official OAuth page without a prefilled phone or password and preserves verified-number binding");
            mode.SelectedIndex = 0;
            RunUsageOperation(dialog, "StartLogin");
            Check(opened.Count == 2 && Field<Label>(dialog, "feedback").Text.Contains("请选择官方网页登录"),
                "phone record cannot launch autofill");
            LoginCredential verified = new LoginCredential(LoginProvider.OpenAI, "", "synthetic-access", "synthetic-refresh", "", "phone-workspace",
                "fixture-user", "plus", DateTime.UtcNow, DateTime.UtcNow.AddHours(1), flow.ClientId, verifiedPhone: "+12025550147");
            typeof(LoginDialog).GetField("credential", BindingFlags.Instance | BindingFlags.NonPublic).SetValue(dialog, verified);
            Call(dialog, "UpdateUsageControls");
            Check(Field<Label>(dialog, "accountIdentity").Text.Contains(verified.VerifiedPhone) && !Field<Control>(dialog, "cpa").Enabled &&
                !Field<Control>(dialog, "sub").Enabled, "verified number appears in account details and missing email keeps both export formats disabled");
            dialog.Close();
        }
    }
    private static object SelectedLoginMethod(LoginDialog dialog)
    {
        Type methodType = typeof(LoginDialog).GetNestedType("SignInMode", BindingFlags.NonPublic);
        return Enum.ToObject(methodType, Field<ComboBox>(dialog, "mode").SelectedIndex);
    }
    private static OAuthLogin PrepareSyntheticLogin(LoginDialog dialog, HistoryEntry entry)
    {
        return (OAuthLogin)typeof(LoginDialog).GetMethod("PrepareLogin", BindingFlags.Static | BindingFlags.NonPublic)
            .Invoke(null, new object[] { SelectedLoginMethod(dialog), entry });
    }
    private static OAuthLogin OpenSyntheticOfficialLogin(LoginDialog dialog, HistoryEntry entry)
    {
        OAuthLogin flow = PrepareSyntheticLogin(dialog, entry);
        Task opened = (Task)typeof(LoginDialog).GetMethod("OpenLoginPage", BindingFlags.Instance | BindingFlags.NonPublic)
            .Invoke(dialog, new object[] { flow, SelectedLoginMethod(dialog), Field<int>(dialog, "generation"), null });
        opened.GetAwaiter().GetResult();
        return flow;
    }
    private static void RunUsageOperation(Form dialog, string name, params object[] args)
    {
        Task task = null;
        InvokeUiCallback(() => task = (Task)dialog.GetType().GetMethod(name, BindingFlags.Instance | BindingFlags.NonPublic).Invoke(dialog, args));
        DateTime deadline = DateTime.UtcNow.AddSeconds(6);
        while (!task.IsCompleted && DateTime.UtcNow < deadline) { Application.DoEvents(); System.Threading.Thread.Sleep(10); }
        if (!task.IsCompleted) throw new Exception("Account dialog operation did not finish: " + name);
        task.GetAwaiter().GetResult();
    }
    private static void InvokeUiCallback(Action callback)
    {
        System.Threading.SynchronizationContext previous = System.Threading.SynchronizationContext.Current;
        System.Threading.SynchronizationContext.SetSynchronizationContext(uiContext);
        try { callback(); }
        finally { System.Threading.SynchronizationContext.SetSynchronizationContext(previous); }
    }
    private static int TrackPixel(ProgressTrack track, float at)
    {
        using (Bitmap bitmap = new Bitmap(track.Width, track.Height)) {
            track.DrawToBitmap(bitmap, new Rectangle(Point.Empty, track.Size));
            return bitmap.GetPixel((int)(track.Width * at), track.Height / 2).ToArgb();
        }
    }
    private static void CheckAccountPresentation(LoginDialog dialog, string checks)
    {
        FieldInfo field = typeof(LoginDialog).GetField("usage", BindingFlags.Instance | BindingFlags.NonPublic);
        object original = field.GetValue(dialog);
        DateTime now = DateTime.UtcNow;
        CodexUsageSnapshot fixture = new CodexUsageSnapshot {
            Plan = "Business Premium", FetchedUtc = now, SubscriptionStartsUtc = now.AddDays(-5),
            SubscriptionUntilUtc = now.AddDays(24), WorkspaceEntitlementUntilUtc = now.AddDays(20),
            FiveHours = new CodexUsageWindow(64, now.AddHours(2)), OneWeek = new CodexUsageWindow(32, now.AddDays(3)),
            AvailableCredits = 2, ApplicableCredits = 1, CreditUntilUtc = now.AddDays(7), ReadUsage = true
        };
        field.SetValue(dialog, fixture);
        try {
            AccountPlanBadge plan = Field<AccountPlanBadge>(dialog, "plan");
            Label subscription = Field<Label>(dialog, "subscription");
            Label workspaceStart = Field<Label>(dialog, "workspaceSubscriptionStart");
            Label workspaceExpiry = Field<Label>(dialog, "workspaceEntitlementExpiry");
            LinkLabel workspaceLink = Field<LinkLabel>(dialog, "workspaceJump");
            Card identity = Field<Card>(dialog, "identityCard");
            Control refresh = Field<Control>(dialog, "refreshUsage"), notice = Field<Control>(dialog, "usageNotice"),
                reset = Field<Control>(dialog, "resetCard");
            HashSet<int> fills = new HashSet<int>();
            int workspaceHeight = 0;
            foreach (string tier in new string[] { "Business Premium", "Business", "Plus" }) {
                fixture.Plan = tier; Call(dialog, "UpdateUsageControls");
                int width = TextRenderer.MeasureText(tier, plan.Font, Size.Empty, TextFormatFlags.NoPadding | TextFormatFlags.SingleLine).Width;
                Check(plan.Text == tier && plan.AccessibleName.Contains(tier) && fills.Add(plan.FillColor.ToArgb()),
                    "membership badge has a distinct fill and exposed tier: " + tier);
                Check(Fits(plan) && plan.Right < subscription.Left && width + 2 * (plan.Height / 3) <= plan.Width,
                    "membership badge fits without overlapping subscription: " + tier);
                Check(Fits(refresh) && Fits(notice) && refresh.Top > reset.Bottom && notice.Right < refresh.Left &&
                    TextRenderer.MeasureText(refresh.Text, refresh.Font).Width < refresh.Width,
                    "full refresh and its notice remain outside the reset card: " + tier);
                if (tier == "Plus") {
                    Check(!workspaceStart.Visible && !workspaceExpiry.Visible && workspaceLink.Visible && identity.Height < workspaceHeight,
                        "personal plan collapses workspace dates while retaining the workspace details link");
                } else {
                    workspaceHeight = identity.Height;
                    Check(workspaceStart.Visible && workspaceExpiry.Visible && workspaceLink.Visible && Fits(workspaceStart) && Fits(workspaceExpiry) &&
                        Fits(workspaceLink) && TextRenderer.MeasureText(workspaceStart.Text, workspaceStart.Font).Width <= workspaceStart.Width &&
                        TextRenderer.MeasureText(workspaceExpiry.Text, workspaceExpiry.Font).Width <= workspaceExpiry.Width,
                        "workspace dates and billing link fit the account card: " + tier);
                    Check(workspaceStart.Text.Contains(fixture.SubscriptionStartsUtc.Value.ToLocalTime().ToString("yyyy-MM-dd")) &&
                        workspaceExpiry.Text.Contains(fixture.WorkspaceEntitlementUntilUtc.Value.ToLocalTime().ToString("yyyy-MM-dd")) &&
                        subscription.Text.Contains(fixture.SubscriptionUntilUtc.Value.ToLocalTime().ToString("yyyy-MM-dd HH:mm")),
                        "workspace subscription start, workspace entitlement expiry and plan expiry stay distinct: " + tier);
                }
            }
            fixture.Plan = "Business";
            DateTime? startDate = fixture.SubscriptionStartsUtc, workspaceDate = fixture.WorkspaceEntitlementUntilUtc;
            fixture.SubscriptionStartsUtc = fixture.WorkspaceEntitlementUntilUtc = null;
            Call(dialog, "UpdateUsageControls");
            Check(workspaceStart.Text.Contains("未提供") && workspaceExpiry.Text.Contains("未提供") &&
                !subscription.Text.Contains("未提供") && workspaceLink.Text == "查看工作空间详情",
                "unavailable workspace dates stay unknown while confirmed subscription expiry and workspace navigation remain");
            fixture.SubscriptionStartsUtc = startDate; fixture.WorkspaceEntitlementUntilUtc = workspaceDate;
            ProgressTrack five = Field<ProgressTrack>(dialog, "fiveHourTrack"), week = Field<ProgressTrack>(dialog, "oneWeekTrack");
            Label balance = Field<Label>(dialog, "fiveHour"), weeklyBalance = Field<Label>(dialog, "oneWeek"),
                countdown = Field<Label>(dialog, "fiveHourReset");
            Color green = Color.FromArgb(88, 128, 103), yellow = Color.FromArgb(170, 118, 37), red = Color.FromArgb(179, 91, 98);
            decimal[] cases = { 100, 50, 49.999m, 49.99m, 25, 24.995m, 24.99m, 0.001m, 0 };
            string[] expected = { "100%", "50%", "<50%", "49.99%", "25%", "<25%", "24.99%", "<0.01%", "0%" };
            Color[] tierColors = { green, green, yellow, yellow, yellow, red, red, red, red };
            for (int i = 0; i < cases.Length; i++) {
                fixture.FiveHours = new CodexUsageWindow(cases[i], now.AddHours(3));
                fixture.OneWeek = new CodexUsageWindow(cases[i], now.AddDays(3));
                Call(dialog, "UpdateUsageControls");
                string percent = "剩余 " + expected[i];
                Check(five.BarColor == tierColors[i] && week.BarColor == tierColors[i] && five.Fraction == (float)(cases[i] / 100m)
                    && week.Fraction == five.Fraction && balance.Text == percent && weeklyBalance.Text == percent &&
                    balance.AccessibleName.EndsWith(percent, StringComparison.Ordinal),
                    "usage displays and colors remaining quota at " + percent);
                Color painted = cases[i] < 10 ? five.TrackColor : tierColors[i];
                Check(TrackPixel(five, .1f) == painted.ToArgb(), "usage track paints its actual proportion at " + percent);
            }
            Check(balance.ForeColor == Theme.Danger && five.Fraction == 0, "exhausted quota remains a visibly red 0% even with an empty fill");
            fixture.FiveHours = new CodexUsageWindow(null, now.AddHours(1)); fixture.OneWeek = null;
            Call(dialog, "UpdateUsageControls");
            Check(five.Fraction == 0 && five.BarColor == five.TrackColor && balance.ForeColor == Theme.Muted &&
                balance.Text.Contains("未知") && countdown.Text.Contains("后重置") && week.Fraction == 0 && week.BarColor == week.TrackColor,
                "missing quota is neutral and does not hide a known reset time");
            Check(Fits(five) && Fits(week) && Fits(countdown) && balance.Right < countdown.Left &&
                TextRenderer.MeasureText(countdown.Text, countdown.Font, Size.Empty, TextFormatFlags.SingleLine).Width < countdown.Width,
                "usage percentages, countdowns and both tracks fit their card");
            fixture.Plan = "Business Premium";
            fixture.FiveHours = new CodexUsageWindow(64, now.AddHours(2));
            fixture.OneWeek = new CodexUsageWindow(32, now.AddDays(3));
            fixture.ReadUsage = false;
            Call(dialog, "UpdateUsageControls");
            Call(dialog, "ShowRefreshedUsage");
            Check(Field<Label>(dialog, "usageNotice").Text.Contains("已更新"),
                "verified workspace expiry alone is reported as a successful partial refresh");
            Field<Control>(dialog, "cpa").Enabled = Field<Control>(dialog, "sub").Enabled = true;
            Preview(dialog, checks, "windows-account-info-monet.png");
            Size fullSize = dialog.ClientSize;
            dialog.ClientSize = new Size(fullSize.Width, 324); Layout(dialog);
            Panel viewport = Field<Panel>(dialog, "viewport");
            viewport.ScrollControlIntoView(Field<Control>(dialog, "sub"));
            Check(viewport.VerticalScroll.Visible && Field<Control>(dialog, "sub").Bottom <= viewport.ClientSize.Height,
                "short work area can scroll to the export actions");
            dialog.ClientSize = fullSize; viewport.AutoScrollPosition = Point.Empty; Layout(dialog);
        } finally {
            field.SetValue(dialog, original);
            Call(dialog, "UpdateUsageControls");
        }
    }
    private static void CheckCodexUsageDialog(string checks, HistoryStore store)
    {
        using (AccountData data = AccountParser.Parse("quota@example.com|SyntheticPassword|" + Secret, "|")) store.Record(data, false);
        HistoryEntry entry = store.Entries[0];
        OAuthLogin flow = new OAuthLogin(LoginProvider.OpenAI, entry.Account);
        LoginCredential credential = new LoginCredential(LoginProvider.OpenAI, entry.Account, "synthetic-access",
            "synthetic-refresh", "", "demo-account", "demo-user", "plus", DateTime.UtcNow, DateTime.UtcNow.AddHours(1), flow.ClientId);
        List<string> posted = new List<string>();
        string availableCard = "", livePlan = "pro"; int confirmations = 0, workspaceReads = 0;
        bool accepted = false, recordAvailable = true, invalidateInConfirmation = false;
        CodexUsageClient client = new CodexUsageClient((active, path, body, cancellation) => {
            if (path == CodexUsageClient.UsagePath)
                return "{\"plan_type\":\"" + livePlan + "\",\"rate_limit\":{\"primary_window\":{\"limit_window_seconds\":18000,\"used_percent\":26,\"reset_at\":4102444800}," +
                    "\"secondary_window\":{\"limit_window_seconds\":604800,\"used_percent\":12,\"reset_at\":4102448400}}}";
            if (path == CodexUsageClient.WorkspaceAccountsPath) {
                workspaceReads++;
                return "{\"accounts\":{\"demo-account\":{\"account\":{\"account_id\":\"demo-account\"},\"entitlement\":{\"expires_at\":\"2031-02-03T04:05:06Z\"}}}}";
            }
            if (path == CodexUsageClient.CreditsPath)
                return String.IsNullOrEmpty(availableCard) ? "{\"available_count\":0,\"credits\":[]}" :
                    "{\"available_count\":1,\"credits\":[{\"id\":\"" + availableCard + "\",\"reset_type\":\"codex_rate_limits\",\"status\":\"available\"}]}";
            if (path == CodexUsageClient.ConsumePath) {
                posted.Add(body);
                if (posted.Count == 1) { availableCard = "card-B"; throw new IOException("synthetic timeout after result"); }
                return "{\"code\":\"already_redeemed\"}";
            }
            return "{}";
        });
        using (LoginDialog dialog = new LoginDialog(() => recordAvailable ? entry : null, client, message => {
            confirmations++;
            if (invalidateInConfirmation) recordAvailable = false;
            return accepted;
        })) {
            ShowOffscreen(dialog);
            Field<TabControl>(dialog, "tabs").SelectedTab = Field<TabPage>(dialog, "accountTab");
            Layout(dialog);
            foreach (string name in new string[] { "accountIdentity", "plan", "subscription", "fiveHour", "oneWeek", "resetCredits", "refreshUsage", "useResetCredit" })
                Check(Fits(Field<Control>(dialog, name)), "account info control fits: " + name);
            Check(!Field<Control>(dialog, "refreshUsage").Enabled && !Field<Control>(dialog, "useResetCredit").Enabled,
                "signed-out account tab has no network or redemption action");
            typeof(LoginDialog).GetField("login", BindingFlags.Instance | BindingFlags.NonPublic).SetValue(dialog, flow);
            typeof(LoginDialog).GetField("credential", BindingFlags.Instance | BindingFlags.NonPublic).SetValue(dialog, credential);
            RunUsageOperation(dialog, "RefreshUsage");
            Check(Field<Control>(dialog, "plan").Text.Contains("Pro") && Field<Label>(dialog, "fiveHour").Text.Contains("74%") &&
                Field<Label>(dialog, "oneWeek").Text.Contains("88%"), "real refresh flow updates account plan and both windows from synthetic server");
            Check(Field<Label>(dialog, "subscription").Text.Contains("未提供") && !Field<Control>(dialog, "useResetCredit").Enabled && posted.Count == 0,
                "absent subscription expiry stays unknown and no available card performs no mutation");
            CheckAccountPresentation(dialog, checks);
            livePlan = "team"; availableCard = "card-A"; RunUsageOperation(dialog, "RefreshUsage");
            DateTime? verifiedWorkspace = Field<CodexUsageSnapshot>(dialog, "usage").WorkspaceEntitlementUntilUtc;
            Check(Field<Control>(dialog, "useResetCredit").Enabled && posted.Count == 0, "eligible card becomes actionable after a read only refresh");
            int readsBeforeReset = workspaceReads;
            RunUsageOperation(dialog, "UseResetCredit");
            Check(confirmations == 1 && posted.Count == 0, "canceling actual confirmation emits no reset POST");
            Check(verifiedWorkspace.HasValue && workspaceReads == readsBeforeReset &&
                Field<CodexUsageSnapshot>(dialog, "usage").WorkspaceEntitlementUntilUtc == verifiedWorkspace,
                "reset preflight skips workspace I/O and preserves verified same-session date");
            CodexUsageSnapshot changedPlan = new CodexUsageSnapshot { Plan = "Business Premium" };
            Call(dialog, "KeepWorkspaceEntitlement", credential, changedPlan);
            Check(!changedPlan.WorkspaceEntitlementUntilUtc.HasValue, "reset path cannot carry workspace expiry across a plan change");
            accepted = true; RunUsageOperation(dialog, "UseResetCredit");
            Check(confirmations == 2 && posted.Count == 1 && Field<Control>(dialog, "useResetCredit").Text.Contains("同一"),
                "ambiguous POST performs no autonomous replay and offers the original intent");
            Check(workspaceReads == readsBeforeReset, "post-reset account refresh also skips the optional workspace route");
            RunUsageOperation(dialog, "RefreshUsage");
            Check(posted.Count == 1 && Field<Control>(dialog, "useResetCredit").Text.Contains("同一"),
                "refreshing inventory that shows card B leaves the uncertain card A pinned");
            RunUsageOperation(dialog, "UseResetCredit");
            Check(posted.Count == 2 && posted[0] == posted[1] && posted[1].Contains("card-A") && !posted[1].Contains("card-B"),
                "explicit uncertain retry uses exactly the same UUID and card despite the changed inventory");
            Check(Field<Label>(dialog, "usageNotice").Text.Contains("已经处理") && Field<Control>(dialog, "useResetCredit").Text == "使用重置卡",
                "known idempotent response settles intent and refreshes account availability");
            invalidateInConfirmation = true; RunUsageOperation(dialog, "UseResetCredit");
            Check(posted.Count == 2 && Field<LoginCredential>(dialog, "credential") == null && Field<CodexUsageSnapshot>(dialog, "usage") == null &&
                !Field<Control>(dialog, "useResetCredit").Enabled, "history invalidated during confirmation prevents POST and clears account state");
            dialog.Close();
        }
    }
    private static void WaitForSession(Func<bool> ready)
    {
        DateTime deadline = DateTime.UtcNow.AddSeconds(6);
        while (!ready() && DateTime.UtcNow < deadline) { Application.DoEvents(); System.Threading.Thread.Sleep(10); }
        if (!ready()) throw new Exception("Managed workspace fixture did not settle.");
    }
    private static string ManagedJwt(string account, string plan)
    {
        string json = OAuthLogin.Json().Serialize(new Dictionary<string, object> {
            { "exp", (long)(DateTime.UtcNow.AddHours(2) - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalSeconds },
            { "email", "managed@example.com" },
            { "https://api.openai.com/auth", new Dictionary<string, object> {
                { "chatgpt_account_id", account }, { "chatgpt_user_id", "fixture-user" }, { "chatgpt_plan_type", plan }
            } }
        });
        return "eyJhbGciOiJub25lIn0." + OAuthLogin.Base64Url(Encoding.UTF8.GetBytes(json)) + ".fixture";
    }
    private static void CheckManagedWorkspaceDialog(HistoryStore store)
    {
        HistoryEntry entry;
        using (AccountData data = AccountParser.Parse("managed@example.com|SyntheticPassword|" + Secret, "|")) entry = store.Record(data, false);
        string originalJwt = ManagedJwt("personal-acct", "plus"), authorizedJwt = ManagedJwt("business-acct", "premium");
        LoginCredential initial = new LoginCredential(LoginProvider.OpenAI, entry.Account, authorizedJwt, "synthetic-managed-refresh",
            originalJwt, "business-acct", "fixture-user", "premium", DateTime.UtcNow, DateTime.UtcNow.AddHours(2), OAuthLogin.OpenAiClientId);
        LoginSessionStore sessions = new LoginSessionStore(store.FilePath);
        sessions.SaveNew(entry, initial);
        List<string> requested = new List<string>();
        bool owner = true;
        string planExpires = "2031-02-03T04:05:06Z", subscriptionAccount = "business-acct";
        int availableCards = 0;
        const string memberPage = "/accounts/business-acct/users?offset=0&limit=25&query=";
        const string nextMemberPage = "/accounts/business-acct/users?offset=25&limit=25&query=";
        const string invoices = "/invoices?limit=4&account_id=business-acct";
        CodexUsageClient client = new CodexUsageClient((token, path, body, cancellation) => {
            if (token.AccountId != "business-acct" || token.Access != authorizedJwt || body != null) throw new Exception("Read-only workspace lost its exact authorized grant.");
            requested.Add(path);
            string role = owner ? "account-owner" : "standard-user";
            if (path == CodexUsageClient.WorkspaceAccountsPath)
                return "{\"accounts\":{\"personal-acct\":{\"account\":{\"account_id\":\"personal-acct\",\"name\":\"Personal fixture\"}}," +
                    "\"business-acct\":{\"account\":{\"account_id\":\"business-acct\",\"name\":\"Business fixture\"," +
                    "\"account_user_role\":\"" + role + "\",\"plan_type\":\"team\"}," +
                    "\"entitlement\":{\"expires_at\":\"2031-02-03T04:05:06Z\",\"renews_at\":\"2031-02-03T04:05:06Z\",\"has_active_subscription\":true}}}}";
            if (path == nextMemberPage)
                return "{\"items\":[{\"id\":\"other-user\",\"name\":\"Second page fixture\",\"role\":\"standard-user\",\"seat_type\":\"standard\"}],\"total\":26,\"has_more\":false}";
            if (path.StartsWith("/accounts/business-acct/users?", StringComparison.Ordinal))
                return "{\"items\":[{\"id\":\"fixture-user\",\"email\":\"managed@example.com\",\"name\":\"Current fixture\",\"role\":\"" + role +
                    "\",\"seat_type\":\"prolite\"}],\"total\":" + (path == memberPage ? "26" : "1") + ",\"has_more\":" + (path == memberPage ? "true" : "false") + "}";
            if (path == invoices) return "{\"data\":[{\"object\":\"invoice\",\"created\":1927867200,\"status\":\"paid\",\"amount_paid\":4200,\"currency\":\"usd\"}],\"has_more\":false}";
            if (path == CodexUsageClient.UsagePath)
                return "{\"account_id\":\"business-acct\",\"plan_type\":\"premium\",\"credits\":{\"has_credits\":true,\"balance\":\"42.5\"}}";
            if (path == CodexUsageClient.CreditsPath)
                return "{\"account_id\":\"business-acct\",\"available_count\":" + availableCards + "}";
            if (path == "/subscriptions?account_id=business-acct")
                return "{\"account_id\":\"" + subscriptionAccount + "\",\"plan_type\":\"team\",\"billing_period\":\"monthly\"," +
                    "\"billing_currency\":\"USD\",\"active_start\":\"2031-01-03T04:05:06Z\",\"active_until\":\"" + planExpires + "\"," +
                    "\"will_renew\":true,\"is_delinquent\":false}";
            return "{}";
        });
        using (LoginDialog dialog = new LoginDialog(() => store.Find(entry.Id), client, null, sessions,
            saveSubscriptionExpiration: (expected, date) => store.SyncSubscriptionExpiration(expected, date))) {
            RunUsageOperation(dialog, "RestoreSavedLogin", new object[] { null });
            WaitForSession(() => Field<CodexUsageSnapshot>(dialog, "usage") != null && Field<Control>(dialog, "viewMembers").Enabled);
            Check(Field<LoginCredential>(dialog, "credential").AccountId == "business-acct" && Field<Control>(dialog, "plan").Text == "Business Premium",
                "opening account info restores the preexisting authorized workspace and plan without a new authorization");
            Check(store.Find(entry.Id).ExpiresAtUtc == new DateTime(2031, 2, 3, 4, 5, 6, DateTimeKind.Utc),
                "automatic account refresh after restored login saves the exact plan expiry");
            Control refresh = Field<Control>(dialog, "refreshUsage");
            Check(refresh.Text == "刷新全部信息" && refresh.Parent == Field<TabPage>(dialog, "accountTab") &&
                refresh.Top > Field<Card>(dialog, "resetCard").Bottom, "full refresh is visually separate from the reset card");
            planExpires = "2031-03-04T05:06:07Z";
            availableCards = 3;
            int firstFullRead = requested.Count;
            Click(dialog, "refreshUsage");
            WaitForSession(() => refresh.Enabled);
            List<string> fullRequest = requested.GetRange(firstFullRead, requested.Count - firstFullRead);
            Check(fullRequest.Contains(CodexUsageClient.UsagePath) && fullRequest.Contains(CodexUsageClient.CreditsPath) &&
                fullRequest.Contains("/subscriptions?account_id=business-acct") && fullRequest.Contains(CodexUsageClient.WorkspaceRosterPath) &&
                fullRequest.Contains(CodexUsageClient.WorkspaceAccountsPath) && !fullRequest.Contains(memberPage) && !fullRequest.Contains(invoices) &&
                Field<Label>(dialog, "resetCredits").Text.Contains("3 张"), "one account refresh fetches all summary sources without opening private detail lists");
            DateTime renewed = new DateTime(2031, 3, 4, 5, 6, 7, DateTimeKind.Utc);
            Check(store.Find(entry.Id).ExpiresAtUtc == renewed &&
                Field<Label>(dialog, "subscription").Text.Contains(renewed.ToLocalTime().ToString("yyyy-MM-dd HH:mm")),
                "refresh persists the renewed plan date and updates the visible subscription");
            subscriptionAccount = "personal-acct";
            planExpires = "2031-04-04T05:06:07Z";
            Click(dialog, "refreshUsage");
            WaitForSession(() => refresh.Enabled);
            Check(store.Find(entry.Id).ExpiresAtUtc == renewed && Field<Label>(dialog, "subscription").Text.Contains("未提供"),
                "subscription for a different workspace does not change the selected record's retention");
            subscriptionAccount = "business-acct";
            planExpires = "";
            Click(dialog, "refreshUsage");
            WaitForSession(() => refresh.Enabled);
            Check(store.Find(entry.Id).ExpiresAtUtc == renewed, "missing plan expiry never substitutes an entitlement or renewal date");
            planExpires = "2020-04-04T05:06:07Z";
            Click(dialog, "refreshUsage");
            WaitForSession(() => refresh.Enabled);
            Check(store.Find(entry.Id).ExpiresAtUtc == renewed, "already expired date does not remove or shorten the local account");
            LinkLabel link = Field<LinkLabel>(dialog, "workspaceJump");
            typeof(LinkLabel).GetMethod("OnLinkClicked", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(link, new object[] {
                new LinkLabelLinkClickedEventArgs(link.Links[0]) });
            Check(Field<TabControl>(dialog, "tabs").SelectedTab == Field<TabPage>(dialog, "workspaceTab"),
                "default account page opens current workspace details");
            Check(!requested.Contains(memberPage) && !requested.Contains(invoices) &&
                typeof(LoginDialog).GetField("workspacePicker", BindingFlags.Instance | BindingFlags.NonPublic) == null,
                "current workspace is read-only and the app requests full member and invoice lists only on demand");
            Check(requested.Contains("/subscriptions?account_id=business-acct") &&
                !Field<Control>(dialog, "cpa").Enabled && !Field<Control>(dialog, "sub").Enabled,
                "subscription is bound to the existing workspace and exports using an older ID token are blocked");
            Check(Field<Label>(dialog, "codexDetails").Text.Contains("42.5") &&
                Field<Label>(dialog, "workspaceName").Text == "名称 · Business fixture" &&
                Field<Label>(dialog, "workspaceStatus").Text == "工作空间 ID · business-acct" &&
                Field<Control>(dialog, "copyWorkspace").Enabled,
                "workspace details display the full exact ID, its copy affordance and explicit credit balance");
            Check(Field<Label>(dialog, "membersDetails").Text.Contains("所有者") && Field<Label>(dialog, "membersDetails").Text.Contains("Premium") &&
                Field<Label>(dialog, "billingDetails").Text.Contains("USD") && Field<Label>(dialog, "billingDetails").Text.Contains("按月") &&
                Field<Label>(dialog, "billingDetails").Text.Contains("2031-02-03"),
                "workspace details show independently supplied role, seat, cadence, currency and renewal date");
            Check(Field<Control>(dialog, "viewMembers").Bottom <= Field<Label>(dialog, "membersDetails").Top &&
                Field<Control>(dialog, "viewInvoices").Bottom <= Field<Label>(dialog, "billingDetails").Top,
                "workspace detail buttons do not overlap their summaries");
            CheckWorkspaceRecords(dialog, "viewMembers", detail => {
                ListView list = Field<ListView>(detail, "records");
                WaitForSession(() => list.Items.Count == 1 && Field<Control>(detail, "next").Enabled);
                Check(list.Items[0].Text == "Current fixture（我）" && list.Items[0].SubItems[2].Text.Contains("Premium"),
                    "current-user row identifies its actual returned seat in the in-app member list");
                Check(Field<LinkLabel>(detail, "browser").Text.Contains("需浏览器登录"), "browser member fallback names its login requirement");
                Click(detail, "next");
                WaitForSession(() => list.Items.Count == 1 && list.Items[0].Text == "Second page fixture");
                Check(requested.Contains(nextMemberPage) && !Field<Control>(detail, "next").Enabled && Field<Control>(detail, "previous").Enabled,
                    "in-app pagination shows returned rows scoped to the same authorized workspace");
                Check(Field<Control>(detail, "reload").Text == "刷新信息和本页", "detail refresh labels its account and current-page scope");
                int detailRefreshReads = requested.Count;
                Click(detail, "reload");
                WaitForSession(() => Field<Control>(detail, "reload").Enabled);
                List<string> detailRefresh = requested.GetRange(detailRefreshReads, requested.Count - detailRefreshReads);
                Check(detailRefresh.Contains(CodexUsageClient.UsagePath) && detailRefresh.Contains(nextMemberPage) &&
                    !detailRefresh.Contains(memberPage) && !detailRefresh.Contains(invoices) && list.Items.Count == 1 &&
                    list.Items[0].Text == "Second page fixture", "refreshing member details reloads account information and only the current member page");
            });
            CheckWorkspaceRecords(dialog, "viewInvoices", detail => {
                ListView list = Field<ListView>(detail, "records");
                WaitForSession(() => Field<Control>(detail, "reload").Enabled);
                Check(requested.Contains(invoices) && list.Items.Count == 1 && list.Items[0].SubItems[2].Text == "USD " + 42m.ToString("F2"),
                    "workspace owner can read a returned invoice amount directly in-app");
                owner = false;
                int invoiceReads = requested.Count;
                Click(detail, "reload");
                WaitForSession(() => Field<Control>(detail, "reload").Enabled);
                List<string> invoiceRefresh = requested.GetRange(invoiceReads, requested.Count - invoiceReads);
                Check(invoiceRefresh.Contains(CodexUsageClient.WorkspaceAccountsPath) && !invoiceRefresh.Contains(invoices) &&
                    list.Items.Count == 0 && Field<Label>(detail, "status").Text.Contains("所有者"),
                    "invoice refresh re-verifies ownership and clears stale details without a new invoice request after revocation");
            });
            planExpires = "2031-05-04T05:06:07Z";
            int reads = requested.Count;
            Click(dialog, "refreshWorkspace");
            WaitForSession(() => requested.Count > reads && Field<Control>(dialog, "viewInvoices").Enabled);
            Check(Field<Control>(dialog, "refreshWorkspace").Text == "刷新全部信息" &&
                store.Find(entry.Id).ExpiresAtUtc == new DateTime(2031, 5, 4, 5, 6, 7, DateTimeKind.Utc) &&
                Field<Label>(dialog, "resetCredits").Text.Contains("3 张"), "workspace refresh uses the same full account and retention path");
            CheckWorkspaceRecords(dialog, "viewInvoices", detail => {
                Label status = Field<Label>(detail, "status");
                WaitForSession(() => Field<Control>(detail, "reload").Enabled);
                Check(status.Text.Contains("所有者") && requested.FindAll(path => path == invoices).Count == 1,
                    "non-owner gets an in-app finance permission explanation without an invoice request");
            });
        }
        using (LoginDialog reopened = new LoginDialog(() => store.Find(entry.Id), client, null, sessions)) {
            RunUsageOperation(reopened, "RestoreSavedLogin", new object[] { null });
            WaitForSession(() => Field<CodexUsageSnapshot>(reopened, "usage") != null);
            Check(Field<LoginCredential>(reopened, "credential").AccountId == "business-acct",
                "app reopen restores the previously authorized scope without browser login");
            RunUsageOperation(reopened, "SignOut");
            Check(sessions.Restore(entry, System.Threading.CancellationToken.None) == null &&
                Field<LoginCredential>(reopened, "credential") == null && !Field<Control>(reopened, "cpa").Enabled,
                "logout removes durable state while immediately disabling account and export actions");
        }
    }
    private static void CheckWorkspaceRecords(LoginDialog parent, string button, Action<WorkspaceRecordsDialog> verify)
    {
        Check(Field<Control>(parent, button).Enabled, button + " is available for the authorized workspace");
        MethodInfo create = typeof(LoginDialog).GetMethod("CreateWorkspaceRecordsDialog", BindingFlags.Instance | BindingFlags.NonPublic);
        using (WorkspaceRecordsDialog detail = (WorkspaceRecordsDialog)create.Invoke(parent, new object[] { button == "viewMembers" })) {
            RunUsageOperation(detail, "LoadPage", 0, false);
            verify(detail);
        }
    }
    private static void CheckNameDialog(string checks, HistoryStore store)
    {
        store.Load(); HistoryEntry entry = store.Entries[0];
        using (HistoryNameDialog dialog = new HistoryNameDialog(entry.DefaultDisplayName, entry.Name, delegate(string value) { store.Rename(entry.Id, value); })) {
            ShowOffscreen(dialog); TextBox name = Field<TextBox>(dialog, "nameInput");
            Check(name.Focused && name.SelectionLength == name.TextLength, "rename dialog focuses and selects current name");
            name.Text = "  工作邮箱  "; Application.DoEvents();
            Check(Field<Label>(dialog, "characterCount").Text == "8 / 40", "name counter follows actual edited text");
            foreach (string control in new string[] { "nameInput", "save", "cancel", "feedback" })
                Check(Fits(Field<Control>(dialog, control)), "rename " + control + " fits within its parent");
            Preview(dialog, checks, "windows-v1.7.2-rename.png");
            Call(dialog, "ProcessDialogKey", Keys.Enter); store.Load();
            Check(dialog.DialogResult == DialogResult.OK && store.Find(entry.Id).Name == "工作邮箱", "Enter saves trimmed name through encrypted history");
        }
        bool saved = false;
        using (HistoryNameDialog dialog = new HistoryNameDialog(entry.DefaultDisplayName, "工作邮箱", delegate(string value) { saved = true; })) {
            ShowOffscreen(dialog); Field<TextBox>(dialog, "nameInput").Text = "未保存的修改";
            Call(dialog, "ProcessDialogKey", Keys.Escape);
            Check(dialog.DialogResult == DialogResult.Cancel && !saved && store.Find(entry.Id).Name == "工作邮箱", "Escape cancels edited name without saving");
        }
        bool fail = true;
        using (HistoryNameDialog dialog = new HistoryNameDialog(entry.DefaultDisplayName, "工作邮箱", delegate(string value) { if (fail) throw new IOException("synthetic write failure"); store.Rename(entry.Id, value); })) {
            ShowOffscreen(dialog); Field<TextBox>(dialog, "nameInput").Text = "测试名称";
            Call(dialog, "ProcessDialogKey", Keys.Enter); store.Load();
            Check(dialog.Visible && Field<Label>(dialog, "feedback").Text.Contains("保存失败") && Field<TextBox>(dialog, "nameInput").Text == "测试名称" && store.Find(entry.Id).Name == "工作邮箱", "write failure stays open with edited text and original history intact");
            Preview(dialog, checks, "windows-v1.7.2-rename-error.png");
            Field<TextBox>(dialog, "nameInput").Text = "";
            Check(!Field<Label>(dialog, "feedback").Text.Contains("失败") && Field<Control>(dialog, "save").Text == "恢复默认" && Field<Control>(dialog, "placeholder").Visible, "empty edit clears old error and explains restore action");
            fail = false; Call(dialog, "ProcessDialogKey", Keys.Enter); store.Load();
            Check(dialog.DialogResult == DialogResult.OK && store.Find(entry.Id).Name == "", "retry with empty name restores default display");
        }
    }
    private static void CheckReplacementDialog(string checks, HistoryStore store)
    {
        using (AccountData data = AccountParser.Parse("replace@example.com| *Demo|Password* |" + Secret, "|")) store.SaveConfirmed(data, false, null, null, store.Entries.Count == 10 ? store.Entries[9] : null);
        HistoryEntry entry = store.Rename(store.Entries[0].Id, "工作邮箱");
        bool fail = true;
        using (OtpReplaceDialog dialog = new OtpReplaceDialog(entry, delegate(string text) { if (fail) throw new IOException("synthetic failure"); store.ReplaceOtp(entry, text); })) {
            ShowOffscreen(dialog);
            Check(!Field<Control>(dialog, "save").Enabled && !Field<Control>(dialog, "copyNew").Enabled, "empty replacement cannot be saved or copied");
            TextBox input = Field<TextBox>(dialog, "replacementInput");
            input.Text = "invalid-key";
            Check(!Field<Control>(dialog, "save").Enabled && Field<AccountData>(dialog, "preview") == null && store.Find(entry.Id).Secret == Secret, "invalid draft leaves old history and disables replacement");
            input.Text = "otpauth://totp/New:ignored@example.com?secret=JBSWY3DPEHPK3PXP&issuer=New&algorithm=SHA256&digits=8&period=60";
            Application.DoEvents();
            Check(Field<Control>(dialog, "save").Enabled && Field<Label>(dialog, "newCode").Text.Replace(" ", "").Length == 8, "URI replacement previews eight digit code before saving");
            Check(Field<AccountData>(dialog, "preview").Account == entry.Account && Field<AccountData>(dialog, "preview").Password == entry.Password, "preview preserves exact original credentials");
            foreach (string control in new string[] { "save", "copyNew", "upload", "newCode", "replacementInput" }) Check(Fits(Field<Control>(dialog, control)), "replacement " + control + " fits dialog");
            Preview(dialog, checks, "windows-v1.8.0-replace.png");
            Call(dialog, "Save");
            Check(dialog.Visible && store.Find(entry.Id).Secret == Secret && Field<Label>(dialog, "feedback").Text.Contains("失败"), "failed replacement stays editable and keeps original record");
            fail = false; Call(dialog, "Save");
            HistoryEntry updated = store.Find(entry.Id);
            Check(dialog.DialogResult == DialogResult.OK && updated.Name == entry.Name && updated.Secret == "JBSWY3DPEHPK3PXP" && updated.Digits == 8, "retry replaces original record while preserving name");
        }
        entry = store.Find(entry.Id); bool saved = false;
        using (OtpReplaceDialog dialog = new OtpReplaceDialog(entry, delegate(string text) { saved = true; })) {
            ShowOffscreen(dialog); Field<TextBox>(dialog, "replacementInput").Text = Secret; Call(dialog, "ProcessDialogKey", Keys.Escape);
            Check(!saved && store.Find(entry.Id).Secret == "JBSWY3DPEHPK3PXP", "cancel replacement never commits the draft");
        }
    }
    private static void CheckTransferDialogs(string checks, HistoryStore store)
    {
        store.Load();
        using (TransferSelectionDialog dialog = new TransferSelectionDialog("选择导出的记录", store.Entries)) {
            ShowOffscreen(dialog); CheckedListBox list = Field<CheckedListBox>(dialog, "list");
            Check(Fits(list) && list.Items.Count == store.Entries.Count, "transfer list fits and contains active history entries");
            list.SetItemChecked(0, true); Preview(dialog, checks, "windows-v1.9.0-export.png");
            foreach (Control control in dialog.Controls) if (control.Text == "继续") { typeof(Control).GetMethod("OnClick", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(control, new object[]{EventArgs.Empty}); break; }
            Check(dialog.Selected.Count == 1 && dialog.Selected[0].Id == store.Entries[0].Id, "transfer selection returns only checked records");
        }
        using (TransferPasswordDialog dialog = new TransferPasswordDialog(true)) {
            ShowOffscreen(dialog); TextBox password = Field<TextBox>(dialog, "password"), confirm = Field<TextBox>(dialog, "confirmation");
            Check(password.UseSystemPasswordChar && confirm.UseSystemPasswordChar, "export password fields are masked");
            password.Text = "Synthetic password"; confirm.Text = "mismatch"; Call(dialog, "Save");
            Check(dialog.Visible && dialog.Password == null, "password mismatch keeps editor open without export");
            confirm.Text = password.Text; Call(dialog, "Save");
            Check(dialog.Password == "Synthetic password" && password.TextLength == 0 && confirm.TextLength == 0, "confirmed export password clears editor content");
        }
    }
    private static void CheckHistoryManagement(string checks, string path)
    {
        HistoryStore store = new HistoryStore(path); store.Clear();
        using (AccountData value = AccountParser.Parse("pinned@example.com----Demo----" + Secret)) store.SetPinned(store.Record(value, true).Id, true);
        using (MainForm form = new MainForm(path)) {
            ShowOffscreen(form);
            TextBox input = Field<TextBox>(form, "input"); input.Text = "new@example.com----Demo----" + Secret;
            typeof(MainForm).GetField("newRetention", BindingFlags.Instance | BindingFlags.NonPublic).SetValue(form, RetentionPeriod.Parse("1", 1));
            Call(form, "ParseInput"); store.Load();
            Guid selected = Field<HistoryEntry>(form, "selectedRecord").Id;
            Check(store.Entries[0].Account == "pinned@example.com" && store.Find(selected).Account == "new@example.com", "parsing selects saved ID instead of pinned first entry");
            Check(store.Find(selected).ExpiresAtUtc == store.Find(selected).RecognizedAtUtc.AddHours(1) && Field<RetentionPeriod>(form, "newRetention") == null, "first parse starts duration at save time and resets input default");
            for (int width = 780; width <= 876; width += 96) {
                form.Width = width; Layout(form); Check(Fits(Field<Control>(form, "expiryButton")), "expiry control fits compact width " + width);
            }
            form.ClientSize = new System.Drawing.Size(860, 660); Call(form, "ToggleHistory"); Layout(form);
            Preview(form, checks, "windows-v1.9.0-history.png");
            store.Delete(selected); Field<HistoryStore>(form, "history").Load();
            typeof(MainForm).GetMethod("SynchronizeHistory", BindingFlags.Instance | BindingFlags.NonPublic, null, new Type[]{typeof(bool)}, null).Invoke(form, new object[]{true});
            Check(Field<AccountData>(form, "data") == null && input.TextLength == 0 && !Field<Control>(form, "codeCopy").Enabled, "deletion in another window invalidates selected credentials and copy buttons");
            form.Close();
        }
        for (int selectedUnit = 0; selectedUnit < 5; selectedUnit++) {
            RetentionPeriod saved = null;
            using (ExpirationDialog dialog = new ExpirationDialog(null, null, false, value => saved = value)) {
                ShowOffscreen(dialog); TextBox amount = Field<TextBox>(dialog, "amount"); ComboBox unit = Field<ComboBox>(dialog, "unit");
                Check(!amount.Enabled && !unit.Enabled, "expiry dialog defaults to permanent " + selectedUnit);
                Field<CheckBox>(dialog, "enabled").Checked = true;
                if (selectedUnit == 0) {
                    foreach (string invalid in new string[] { "", "0", "-1", "1.5", "abc" }) {
                        amount.Text = invalid; Call(dialog, "Save");
                        Check(dialog.Visible && saved == null && Field<Label>(dialog, "feedback").Text.Contains("整数"), "invalid duration stays editable: " + invalid);
                    }
                    amount.Text = "999999"; unit.SelectedIndex = 4; Call(dialog, "Save");
                    Check(dialog.Visible && saved == null && Field<Label>(dialog, "feedback").Text.Contains("过长"), "excessive duration cannot save");
                }
                amount.Text = "2"; unit.SelectedIndex = selectedUnit;
                Check(Fits(amount) && Fits(unit) && amount.Right < unit.Left, "duration number and adjacent unit fit " + selectedUnit);
                if (selectedUnit == 2) Preview(dialog, checks, "windows-v1.9.2-expiry.png");
                Call(dialog, "Save");
                Check(saved != null && saved.Amount == 2 && saved.Unit == selectedUnit && dialog.DialogResult == DialogResult.OK, "chosen duration saved " + selectedUnit);
            }
        }
        bool called = false;
        using (ExpirationDialog dialog = new ExpirationDialog(RetentionPeriod.Parse("3", 3), null, false, value => called = true)) {
            ShowOffscreen(dialog);
            Check(Field<TextBox>(dialog, "amount").Text == "3" && Field<ComboBox>(dialog, "unit").SelectedIndex == 3, "reopened duration preserves number and unit");
            Call(dialog, "ProcessDialogKey", Keys.Escape); Check(!called, "cancel duration does not change settings");
        }
        using (ExpirationDialog dialog = new ExpirationDialog(null, DateTime.UtcNow.AddDays(5), true, value => { called = true; Check(value == null, "disable expiry chooses permanent"); })) {
            ShowOffscreen(dialog); Field<CheckBox>(dialog, "enabled").Checked = false; Field<TextBox>(dialog, "amount").Text = "invalid";
            Call(dialog, "Save"); Check(called && dialog.DialogResult == DialogResult.OK, "permanent choice ignores disabled numeric field");
        }
        bool fail = true;
        using (ExpirationDialog dialog = new ExpirationDialog(RetentionPeriod.Parse("4", 1), null, true, value => { if (fail) throw new IOException("synthetic save failure"); })) {
            ShowOffscreen(dialog); Call(dialog, "Save");
            Check(dialog.Visible && Field<TextBox>(dialog, "amount").Text == "4" && Field<Label>(dialog, "feedback").Text.Contains("失败"), "duration write failure preserves editable draft");
            fail = false; Call(dialog, "Save"); Check(dialog.DialogResult == DialogResult.OK, "duration write can retry");
        }
    }
    [DllImport("user32.dll")] private static extern IntPtr GetWindow(IntPtr window, uint command);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetClassName(IntPtr window, StringBuilder value, int capacity);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetWindowText(IntPtr window, StringBuilder value, int capacity);
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr window, out uint process);
    [DllImport("kernel32.dll")] private static extern uint GetCurrentThreadId();
    [DllImport("user32.dll")] private static extern IntPtr SendMessage(IntPtr window, uint message, IntPtr value, IntPtr extra);

    private static void ClickDelete(MainForm form, DeferredContextMenu menu, bool confirm)
    {
        bool answered = false; DateTime deadline = DateTime.UtcNow.AddSeconds(5);
        using (Timer answer = new Timer { Interval = 20 }) {
            answer.Tick += delegate {
                IntPtr popup = GetWindow(form.Handle, 6); // GW_ENABLEDPOPUP, restricted to this test form/thread.
                StringBuilder title = new StringBuilder(100), kind = new StringBuilder(100); uint process;
                GetWindowText(popup, title, title.Capacity); GetClassName(popup, kind, kind.Capacity);
                if (GetWindowThreadProcessId(popup, out process) == GetCurrentThreadId() && kind.ToString() == "#32770" && title.ToString() == "删除记录") {
                    answer.Stop(); answered = true;
                    SendMessage(popup, 0x0111, new IntPtr(confirm ? 1 : 2), IntPtr.Zero); // WM_COMMAND: IDOK / IDCANCEL.
                } else if (DateTime.UtcNow > deadline) throw new Exception("Delete confirmation did not appear in the test thread.");
            };
            answer.Start(); menu.Items[2].PerformClick(); Application.DoEvents();
        }
        Check(answered && !menu.IsDisposed && !menu.Visible, "delete confirmation closes safely: " + confirm);
    }
    private static void CheckContextMenuLifetime(string path)
    {
        HistoryStore store = new HistoryStore(path); store.Clear(); HistoryEntry entry;
        using (AccountData data = AccountParser.Parse("menu@example.com|SyntheticPassword|" + Secret, "|")) entry = store.Record(data, false);
        DeferredContextMenu menu;
        using (MainForm form = new MainForm(path)) {
            ShowOffscreen(form); Call(form, "ToggleHistory");
            menu = Field<DeferredContextMenu>(form, "managementMenu");
            Control row = Field<FlowLayoutPanel>(form, "historyList").Controls[0];
            TableLayoutPanel cardContent = (TableLayoutPanel)row.Controls[0];
            TableLayoutPanel rowActions = (TableLayoutPanel)cardContent.GetControlFromPosition(0, cardContent.RowCount - 1);
            Control accountAction = rowActions.GetControlFromPosition(1, 0);
            bool openedAccount = false;
            using (Timer answer = new Timer { Interval = 20 }) {
                DateTime limit = DateTime.UtcNow.AddSeconds(5);
                answer.Tick += delegate {
                    foreach (Form owned in form.OwnedForms) if (owned is LoginDialog) {
                        answer.Stop(); openedAccount = owned.Text == "账号信息与登录"; owned.Close(); return;
                    }
                    if (DateTime.UtcNow > limit) throw new Exception("History account dialog did not appear.");
                };
                answer.Start();
                typeof(Control).GetMethod("OnClick", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(accountAction, new object[] { EventArgs.Empty });
            }
            Check(openedAccount && accountAction.Enabled && Fits(accountAction), "direct history account action opens the shared login and account dialog");
            for (int i = 0; i < 4; i++) {
                Control anchor = Field<FlowLayoutPanel>(form, "historyList").Controls[0];
                Call(form, "PromptManagement", entry.Id, anchor);
                if (i == 0) Check(menu.Items[3].Text == "登录并生成 CPA / sub2api", "original login and credential export menu remains available");
                Check(menu.Visible && menu.Items[1].Text == (i % 2 == 0 ? "置顶" : "取消置顶"), "management menu reopens with current pin state " + i);
                menu.Items[1].PerformClick();
                Check(!menu.Visible && !menu.IsDisposed && store.Find(entry.Id).Pinned == (i % 2 != 0), "click closes menu before changing history " + i);
                Application.DoEvents();
                Check(store.Find(entry.Id).Pinned == (i % 2 == 0), "queued pin action updates history safely " + i);
            }
            Call(form, "PromptManagement", entry.Id, form); menu.Close(); Application.DoEvents();
            Check(!menu.IsDisposed && !store.Find(entry.Id).Pinned, "dismissing management menu keeps it reusable and changes nothing");
            bool edited = false;
            using (Timer answer = new Timer { Interval = 20 }) {
                DateTime deadline = DateTime.UtcNow.AddSeconds(5);
                answer.Tick += delegate {
                    foreach (Form owned in form.OwnedForms) if (owned is ExpirationDialog) {
                        answer.Stop(); edited = true;
                        Field<CheckBox>(owned, "enabled").Checked = true;
                        Field<TextBox>(owned, "amount").Text = "2"; Field<ComboBox>(owned, "unit").SelectedIndex = 2;
                        Call(owned, "Save"); return;
                    }
                    if (DateTime.UtcNow > deadline) throw new Exception("Expiration editor did not appear.");
                };
                Call(form, "PromptManagement", entry.Id, form); answer.Start(); menu.Items[0].PerformClick(); Application.DoEvents();
            }
            Check(edited && store.Find(entry.Id).ExpiresAtUtc.HasValue && !menu.IsDisposed, "expiry menu opens modal editor and saves after dropdown closes");
            Call(form, "PromptManagement", entry.Id, form); ClickDelete(form, menu, false);
            Check(store.Find(entry.Id) != null, "cancel from delete menu preserves history");
            Call(form, "PromptManagement", entry.Id, form); ClickDelete(form, menu, true);
            Check(store.Find(entry.Id) == null, "confirm from delete menu removes selected synthetic history");
            form.Close();
        }
        Check(menu.IsDisposed, "management menu is disposed with its form");
        using (OtpReplaceDialog dialog = new OtpReplaceDialog(entry, delegate(string text) { throw new Exception("QR choice must not commit replacement."); })) {
            ShowOffscreen(dialog); menu = Field<DeferredContextMenu>(dialog, "qrChoices");
            string[] choices = { Secret, "JBSWY3DPEHPK3PXP" };
            for (int i = 0; i < 3; i++) {
                Call(dialog, "ShowQrChoices", (object)choices); menu.Items[i % 2].PerformClick();
                Check(!menu.IsDisposed && !menu.Visible, "QR choice closes without disposing menu " + i);
                Application.DoEvents();
                Check(Field<TextBox>(dialog, "replacementInput").Text == choices[i % 2], "QR selection updates replacement draft " + i);
            }
            Call(dialog, "ShowQrChoices", (object)choices); menu.Close();
            Check(!menu.IsDisposed, "cancelled QR chooser remains reusable");
            dialog.Close();
        }
        Check(menu.IsDisposed, "QR menu is disposed with replacement dialog");
        bool ran = false;
        using (Form owner = new Form()) {
            ShowOffscreen(owner); menu = new DeferredContextMenu(owner); menu.AddAction("close race", delegate { ran = true; });
            menu.Show(owner, new System.Drawing.Point(0, 0)); menu.Items[0].PerformClick(); owner.Close(); Application.DoEvents();
        }
        Check(!ran && menu.IsDisposed, "closing owner discards pending action and disposes its menu");
    }

    private static void InspectOwnedDialog<T>(Form owner, Action open, Action<T> inspect) where T : Form
    {
        Exception failure = null;
        DateTime deadline = DateTime.UtcNow.AddSeconds(5);
        using (Timer check = new Timer { Interval = 20 }) {
            check.Tick += delegate {
                foreach (Form child in owner.OwnedForms) {
                    T dialog = child as T;
                    if (dialog == null || !dialog.Visible) continue;
                    check.Stop();
                    try { inspect(dialog); }
                    catch (Exception error) { failure = error; }
                    finally { if (!dialog.IsDisposed && dialog.Visible) dialog.Close(); }
                    return;
                }
                if (DateTime.UtcNow > deadline) throw new Exception("Test dialog did not open: " + typeof(T).Name);
            };
            check.Start();
            open();
            Check(!check.Enabled, "opens " + typeof(T).Name + " through the account management UI");
        }
        if (failure != null) throw failure;
    }

    private static void CheckAccountManagement(string checks, string folder)
    {
        const string email = "manual@example.com", exactPassword = "  a|b----c : E*  ";
        string path = Path.Combine(folder, "manual-accounts.bin"), copied = null;
        HistoryStore store = new HistoryStore(path);
        HistoryEntry pinned;
        using (AccountData seed = AccountParser.Parse("pinned@example.com|SyntheticPassword|" + Secret, "|")) pinned = store.Record(seed, false);
        store.SetPinned(pinned.Id, true);
        Guid id;
        using (MainForm form = new MainForm(path, value => copied = value)) {
            ShowOffscreen(form);
            Check(Field<Control>(form, "historyToggle").Text == "账号管理", "main navigation exposes account management");
            Click(form, "historyToggle");
            Check(Field<Control>(form, "addAccount").Text == "添加账号", "account management exposes the add action");
            InspectOwnedDialog<AddAccountDialog>(form, () => Click(form, "addAccount"), dialog => {
                Check(!Field<Control>(dialog, "save").Enabled && Field<TextBox>(dialog, "passwordInput").UseSystemPasswordChar,
                    "add form requires an account and masks the optional password field");
                Field<TextBox>(dialog, "accountInput").Text = "discard@example.com";
                TextBox passwordField = Field<TextBox>(dialog, "passwordInput");
                passwordField.Text = new string('p', AccountData.MaxAccountFieldLength + 1);
                Click(dialog, "save");
                Check(passwordField.MaxLength > AccountData.MaxAccountFieldLength && dialog.Visible &&
                    Field<Label>(dialog, "feedback").Text.Contains("过长"), "add form rejects an overlong password instead of saving a truncated value");
                Call(dialog, "ProcessDialogKey", Keys.Escape);
            });
            store.Load(); Check(store.Entries.Count == 1, "canceled account form leaves the store unchanged");
            InspectOwnedDialog<AddAccountDialog>(form, () => Click(form, "addAccount"), dialog => {
                Field<TextBox>(dialog, "accountInput").Text = "  " + email + "  ";
                Field<TextBox>(dialog, "passwordInput").Text = exactPassword;
                InspectOwnedDialog<ExpirationDialog>(dialog, () => Click(dialog, "expiry"), lifetime => {
                    Field<CheckBox>(lifetime, "enabled").Checked = true;
                    Field<TextBox>(lifetime, "amount").Text = "2";
                    Field<ComboBox>(lifetime, "unit").SelectedIndex = 1;
                    Call(lifetime, "ProcessDialogKey", Keys.Enter);
                });
                Check(Field<Control>(dialog, "expiry").Text.EndsWith("2时", StringComparison.Ordinal) &&
                    Field<TextBox>(dialog, "passwordInput").Text == exactPassword, "expiry choice keeps the unmodified masked password");
                Preview(dialog, checks, "windows-add-account.png");
                Click(dialog, "save");
            });
            store.Load();
            HistoryEntry selected = Field<HistoryEntry>(form, "selectedRecord"); id = selected.Id;
            Check(Field<bool>(form, "historyExpanded") && store.Entries[0].Id == pinned.Id && selected.Account == email && !selected.HasOtp &&
                store.Find(id).Password == exactPassword && selected.ExpiresAtUtc == selected.RecognizedAtUtc.AddHours(2),
                "add keeps management open, selects the new exact account rather than the pinned first item, and starts expiry at save");
            Control row = null;
            foreach (Control child in Field<FlowLayoutPanel>(form, "historyList").Controls)
                if (Equals(child.Tag, id)) { row = child; break; }
            Check(row != null, "account row is listed in management");
            TableLayoutPanel content = (TableLayoutPanel)row.Controls[0];
            TableLayoutPanel quick = (TableLayoutPanel)content.GetControlFromPosition(0, content.RowCount - 2);
            Check(quick.ColumnCount == 3 && quick.GetControlFromPosition(2, 0).Text == "复制本条", "unseeded record offers account, password and group without an OTP action");
            Preview(form, checks, "windows-account-management.png");
            typeof(Control).GetMethod("OnClick", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(quick.GetControlFromPosition(2, 0), new object[] { EventArgs.Empty });
            Check(copied == "账号：" + email + "\r\n密码：" + exactPassword, "group copy preserves exact password and omits missing 2FA");
            TableLayoutPanel actions = (TableLayoutPanel)content.GetControlFromPosition(0, content.RowCount - 1);
            InspectOwnedDialog<LoginDialog>(form, () => typeof(Control).GetMethod("OnClick", BindingFlags.Instance | BindingFlags.NonPublic)
                .Invoke(actions.GetControlFromPosition(1, 0), new object[] { EventArgs.Empty }), dialog => {
                    HistoryEntry loginEntry = Field<Func<HistoryEntry>>(dialog, "current")();
                    Check(loginEntry.Id == id && loginEntry.Password == exactPassword && !loginEntry.HasOtp,
                        "account-password entry reaches the existing login dialog with its exact credentials and no generated code");
                });
            form.Close();
        }
        using (MainForm reopened = new MainForm(path, value => copied = value)) {
            ShowOffscreen(reopened);
            Call(reopened, "ToggleHistory");
            Call(reopened, "RestoreHistory", store.Find(id));
            Check(Field<TextBox>(reopened, "account").Text == email && Field<TextBox>(reopened, "password").Text == exactPassword &&
                Field<TextBox>(reopened, "input").TextLength == 0 && Field<Label>(reopened, "codeLabel").Text == "未设置" &&
                Field<Label>(reopened, "countdown").Text.Contains("短信") && !Field<Control>(reopened, "codeCopy").Enabled &&
                !Field<Control>(reopened, "replaceOtp").Visible && !Field<Control>(reopened, "secretCopy").Enabled,
                "reopening restores fields and truthful email, SMS or authenticator guidance without generating an OTP");
            Field<CheckBox>(reopened, "hidePassword").Checked = true;
            Preview(reopened, checks, "windows-account-without-otp.png");
            Call(reopened, "ParseInput");
            Check(Field<HistoryEntry>(reopened, "selectedRecord").Id == id, "empty parser does not discard the opened unseeded account");
            Click(reopened, "passwordCopy"); Check(copied == exactPassword, "single password copy preserves all original characters after reopen");
            HistoryStore earlierClock = new HistoryStore(path, () => DateTime.UtcNow.AddMinutes(-2));
            earlierClock.SetExpiration(id, DateTime.UtcNow.AddMinutes(-1));
            PollHistory(reopened);
            Check(Field<HistoryEntry>(reopened, "selectedRecord") == null && !Field<Control>(reopened, "passwordCopy").Enabled,
                "expiration removes access to the restored account and password");
            Call(reopened, "ToggleHistory");
            InspectOwnedDialog<AddAccountDialog>(reopened, () => Click(reopened, "addAccount"), dialog => {
                Field<TextBox>(dialog, "accountInput").Text = "google@example.com";
                Check(Field<TextBox>(dialog, "passwordInput").TextLength == 0 && Field<Control>(dialog, "save").Enabled,
                    "adding a Google or phone account can leave its password field blank");
                Click(dialog, "save");
            });
            HistoryEntry passwordless = Field<HistoryEntry>(reopened, "selectedRecord");
            Check(passwordless.Password.Length == 0 && !passwordless.HasOtp, "passwordless account is saved with no fabricated password or 2FA");
            Call(reopened, "RestoreHistory", passwordless);
            Check(!Field<Control>(reopened, "passwordCopy").Enabled && Field<Control>(reopened, "accountCopy").Enabled,
                "passwordless results keep account copy enabled and password copy disabled");
            Click(reopened, "allCopy"); Check(copied == "账号：google@example.com", "group copy for passwordless accounts contains only the available account");
            reopened.Close();
        }
    }
    private static void Click(Form form, string button)
    {
        Control control = Field<Control>(form, button);
        Check(control.Enabled, button + " available before click");
        InvokeUiCallback(() => typeof(Control).GetMethod("OnClick", BindingFlags.Instance | BindingFlags.NonPublic)
            .Invoke(control, new object[] { EventArgs.Empty }));
    }
    private static void PollHistory(MainForm form)
    {
        typeof(MainForm).GetField("nextHistoryRefresh", BindingFlags.Instance | BindingFlags.NonPublic).SetValue(form, DateTime.MinValue);
        typeof(Timer).GetMethod("OnTick", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(Field<Timer>(form, "timer"), new object[] { EventArgs.Empty });
    }
    private static void CheckSharedHistory(string folder)
    {
        string path = Path.Combine(folder, "shared-history.bin"), copied = null;
        const string secondKey = "JBSWY3DPEHPK3PXP";
        using (MainForm writer = new MainForm(path))
        using (MainForm reader = new MainForm(path, value => copied = value)) {
            ShowOffscreen(writer); ShowOffscreen(reader);
            // Advance the reader's real timer handler explicitly, so copies can also be checked before a tick.
            Field<Timer>(reader, "timer").Stop();
            Field<TextBox>(writer, "input").Text = "shared@example.com------SyntheticPassword------" + Secret;
            Call(writer, "ParseInput");
            HistoryStore store = Field<HistoryStore>(writer, "history");
            HistoryEntry original = Field<HistoryEntry>(writer, "selectedRecord");
            Call(reader, "RestoreHistory", original);
            writer.BeginInvoke((MethodInvoker)delegate {
                OtpReplaceDialog dialog = (OtpReplaceDialog)writer.OwnedForms[0];
                try {
                    Field<TextBox>(dialog, "replacementInput").Text = secondKey;
                    Click(dialog, "save");
                } finally { if (dialog.Visible) dialog.Close(); }
            });
            Click(writer, "replaceOtp");
            Check(store.Find(original.Id).Secret == secondKey && Field<TextBox>(reader, "secret").Text == Secret, "other window still shows previous TOTP before first tick");
            Click(reader, "secretCopy");
            Check(copied == secondKey && Field<TextBox>(reader, "input").Text.Contains(secondKey), "immediate copy reloads the selected TOTP and its original input");

            store.Rename(original.Id, "并发名称"); store.SetPinned(original.Id, true);
            HistoryEntry other;
            using (AccountData item = SmartParser.Parse("other@example.com------AnotherPassword------" + Secret)) other = store.Record(item, true);
            store.SetPinned(other.Id, true);
            using (AccountData item = other.Open()) store.Record(item, true);
            Call(reader, "ToggleHistory");
            HistoryEntry updated = store.ReplaceOtp(store.Find(original.Id), "otpauth://totp/Work:demo?secret=" + secondKey + "&issuer=Work&algorithm=SHA256&digits=8&period=60");
            PollHistory(reader);
            AccountData current = Field<AccountData>(reader, "data");
            long now = Totp.UnixNow();
            string shown = Field<Label>(reader, "codeLabel").Text.Replace(" ", "");
            Check(current.Algorithm == "SHA256" && current.Period == 60 && current.Digits == 8 &&
                (shown == updated.CurrentCode(now) || shown == updated.CurrentCode(now - 1)), "timer updates parameters and displayed TOTP, even with the same secret");
            Check(Field<bool>(reader, "historyExpanded") && Field<HistoryEntry>(reader, "selectedRecord").Id == original.Id &&
                Field<HistoryEntry>(reader, "selectedRecord").Name == "并发名称" && store.Entries[0].Id == other.Id &&
                store.Find(original.Id).Pinned, "refresh preserves history page, selected identity and concurrent metadata");
            Call(reader, "ToggleHistory");

            updated = store.ReplaceOtp(updated, "otpauth://hotp/demo?secret=" + secondKey + "&counter=0");
            Click(reader, "codeCopy");
            Check(copied == updated.CurrentCode(0) && Field<Control>(reader, "nextCode").Enabled, "copy detects TOTP changing to HOTP with the same counter");
            updated = store.ReplaceOtp(updated, "otpauth://hotp/demo?secret=" + Secret + "&counter=0");
            Click(reader, "nextCode");
            Check(store.Find(original.Id).Counter == 0 && Field<TextBox>(reader, "secret").Text == Secret, "stale next action cannot advance a replacement HOTP at the same counter");
            updated = store.AdvanceCounter(updated);
            Click(reader, "allCopy");
            using (AccountData expected = updated.Open()) Check(copied == expected.CopyText(0, true), "group copy includes the latest key and counter code without advancing");
            Check(store.Find(original.Id).Counter == 1, "copying HOTP leaves persisted counter intact");
            store.Delete(original.Id);
            copied = null; Click(reader, "passwordCopy");
            Check(copied == null && Field<AccountData>(reader, "data") == null && !Field<Control>(reader, "codeCopy").Enabled, "deletion between ticks prevents copying and clears the result");

            Call(reader, "RestoreHistory", other);
            HistoryStore earlierClock = new HistoryStore(path, () => DateTime.UtcNow.AddMinutes(-2));
            earlierClock.SetExpiration(other.Id, DateTime.UtcNow.AddMinutes(-1));
            Click(reader, "accountCopy");
            Check(copied == null && Field<AccountData>(reader, "data") == null, "expiry before the next tick clears results without copying");

            using (AccountData item = other.Open()) other = store.Record(item, true);
            Call(reader, "RestoreHistory", other);
            Field<TextBox>(reader, "input").Text = "unfinished draft";
            store.Delete(other.Id); PollHistory(reader);
            Check(Field<TextBox>(reader, "input").Text == "unfinished draft", "history polling preserves manually edited input");
            writer.Close(); reader.Close();
        }
        string damaged = Path.Combine(folder, "damaged-history.bin");
        using (FileStream file = File.Create(damaged)) file.SetLength(HistoryStore.MaxFileBytes + 1);
        using (MainForm form = new MainForm(damaged, value => copied = value)) {
            Check(Field<Label>(form, "status").Text.Contains("原文件已保留"), "oversized history reports a readable error while opening the window");
            Field<TextBox>(form, "input").Text = Secret; Call(form, "ParseInput"); PollHistory(form);
            copied = null; Click(form, "secretCopy");
            Check(copied == Secret && Field<HistoryEntry>(form, "selectedRecord") == null &&
                !Field<Control>(form, "replaceOtp").Enabled && new FileInfo(damaged).Length == HistoryStore.MaxFileBytes + 1,
                "save failure preserves the isolated damaged file and allows copying the unpersisted parse");
        }
    }
    [STAThread]
    private static void Main()
    {
        QrDependencies.Register();
        string checks = Path.GetDirectoryName(Assembly.GetExecutingAssembly().Location);
        string folder = Path.Combine(checks, "ui-history-" + Guid.NewGuid().ToString("N"));
        string path = Path.Combine(folder, "history.bin");
        try
        {
            HistoryStore store = new HistoryStore(path);
            for (int i = 1; i <= 12; i++)
                using (AccountData data = AccountParser.Parse("demo" + i + "@example.com------Test%_Password*=====" + Secret)) store.SaveConfirmed(data, true, null, null, store.Entries.Count == 10 ? store.Entries[9] : null);
            using (AccountData data = AccountParser.Parse("manual@example.com|***Keep|Symbols***|" + Secret, "|")) store.SaveConfirmed(data, false, null, null, store.Entries[9]);
            Application.SetUnhandledExceptionMode(UnhandledExceptionMode.ThrowException);
            Application.EnableVisualStyles(); Application.SetCompatibleTextRenderingDefault(false);
            uiContext = new WindowsFormsSynchronizationContext();
            DataObject clipboardPayload = SensitiveClipboard.CreatePayload("测试剪贴板");
            Check(clipboardPayload.GetText(TextDataFormat.UnicodeText) == "测试剪贴板" &&
                clipboardPayload.GetDataPresent(SensitiveClipboard.ExcludeFromMonitor, false),
                "sensitive copy uses Unicode and excludes the payload from system clipboard history and synchronization");
            using (MainForm form = new MainForm(path))
            {
                form.ConfirmReplacement = victim => true;
                form.CreateControl(); Layout(form);
                form.StartPosition = FormStartPosition.Manual; form.Location = new System.Drawing.Point(-20000, -20000);
                form.Show(); Application.DoEvents(); Layout(form);
                Check(form.Text.StartsWith("账号验证管家"), "new window name");
                Check(form.ClientSize.Width <= 900 && form.MinimumSize.Width <= 800 && !Field<bool>(form, "historyExpanded"), "compact startup size with history on a separate page");
                Check(Field<FlowLayoutPanel>(form, "historyList").Controls.Count == 10, "history panel loads ten records at startup");
                Check(Field<AccountData>(form, "data") == null, "startup does not reveal saved credentials");
                HistoryEntry selected = store.Entries[0];
                Call(form, "RestoreHistory", selected);
                Check(Field<TextBox>(form, "account").Text == selected.Account, "history click restores correct account");
                Check(Field<TextBox>(form, "password").Text == "***Keep|Symbols***", "history click preserves password delimiters and edge symbols");
                Check(Field<TextBox>(form, "secret").Text == Secret, "history click restores correct key");
                Check(!Field<bool>(form, "automatic") && Field<TextBox>(form, "manualSeparator").Text == "|", "history click restores parsing mode");
                string code = Field<Label>(form, "codeLabel").Text.Replace(" ", "");
                long now = Totp.UnixNow();
                Check(code == selected.CurrentCode(now) || code == selected.CurrentCode(now - 1), "restored OTP reflects current time");
                store.Load(); Check(store.Entries.Count == 10 && store.Entries[0].Id == selected.Id, "history selection does not add a record");
                Field<TextBox>(form, "input").Text = "invalid input"; Call(form, "ParseInput");
                store.Load(); Check(store.Entries.Count == 10, "failed parsing does not save history");
                Check(!Field<Control>(form, "codeCopy").Enabled, "failed parsing disables stale OTP copying");
                int initialWidth = form.Width;
                Call(form, "ToggleHistory"); Layout(form);
                Check(Field<bool>(form, "historyExpanded") && form.Width == initialWidth && !Field<Control>(form, "mainPage").Visible, "history page opens without widening the window");
                Call(form, "ToggleHistory"); Check(!Field<bool>(form, "historyExpanded") && form.Width == initialWidth, "returning to parse preserves width");
                Call(form, "RestoreHistory", store.Entries[1]); Layout(form);
                Call(form, "ToggleHistory"); Layout(form);
                Control historyCard = Field<Control>(form, "historyCard");
                Check(historyCard.Width >= 230 && historyCard.Height > 400, "history panel has room for record actions and scrolling");
                FlowLayoutPanel list = Field<FlowLayoutPanel>(form, "historyList");
                foreach (Control row in list.Controls)
                    Check(row.Width <= list.ClientSize.Width && row.Height >= 90, "record buttons fit within the history panel");
                Check(!list.HorizontalScroll.Visible, "history grid never requires horizontal scrolling");
                Call(form, "ToggleHistory");
                Field<TextBox>(form, "input").Text = Secret; Call(form, "ParseInput");
                Check(Field<AccountData>(form, "data").InputKind == InputKind.Secret, "UI detects standalone key");
                Check(!Field<Control>(form, "accountCopy").Enabled && !Field<Control>(form, "passwordCopy").Enabled && Field<Control>(form, "codeCopy").Enabled, "missing credentials are not copyable but key OTP is");
                HistoryStore smart = new HistoryStore(path); smart.Load();
                Call(form, "RestoreHistory", smart.Entries[0]);
                Check(Field<TextBox>(form, "input").Text == Secret && Field<TextBox>(form, "password").Text == "未提供密码", "pure key history restores its own input format");
                Field<TextBox>(form, "input").Text = "otpauth://totp/Service:uri@example.com?secret=" + Secret + "&algorithm=SHA256&digits=8&period=60";
                Call(form, "ParseInput");
                AccountData uriData = Field<AccountData>(form, "data");
                Check(uriData.Period == 60 && uriData.Digits == 8 && uriData.Algorithm == "SHA256", "UI preserves URI parameters");
                Check(Field<Label>(form, "codeLabel").Text.Replace(" ", "").Length == 8 && Field<Control>(form, "accountCopy").Enabled && !Field<Control>(form, "passwordCopy").Enabled, "8 digit URI display and missing password");
                Field<TextBox>(form, "input").Text = "otpauth://hotp/hotp@example.com?secret=" + Secret + "&counter=1";
                Call(form, "ParseInput");
                Check(Field<Control>(form, "nextCode").Enabled && Field<AccountData>(form, "data").Counter == 1, "HOTP next action enabled after persisted recognition");
                Call(form, "AdvanceHotp");
                Check(Field<AccountData>(form, "data").Counter == 2 && Field<Label>(form, "codeLabel").Text == "359 152", "HOTP next action advances and restores correct result");
                smart.Load(); HistoryEntry current = smart.Entries[0]; smart.AdvanceCounter(current.Id, 2);
                PollHistory(form);
                Check(Field<AccountData>(form, "data").Counter == 3 && Field<Label>(form, "codeLabel").Text == "969 429", "copy preparation refreshes counter changed in another window");
                Field<TextBox>(form, "input").Text = "otpauth://totp/demo?secret=" + Secret + "&digits=7"; Call(form, "ParseInput");
                Check(!Field<Control>(form, "codeCopy").Enabled && Field<AccountData>(form, "data") == null, "invalid URI settings do not leave a stale usable code");
                Check(Field<Control>(form, "qrUpload").Enabled, "QR image upload action exists");
                Call(form, "SetSeparatorMode", false);
                Call(form, "ImportQrText", "otpauth://totp/QR:photo@example.com?secret=" + Secret + "&issuer=QR&digits=8&period=60");
                Check(Field<bool>(form, "automatic") && Field<AccountData>(form, "data").Account == "photo@example.com", "QR import switches from manual mode and shows selected account");
                Check(Field<AccountData>(form, "data").Digits == 8 && Field<AccountData>(form, "data").Period == 60, "QR import preserves OTP settings");
                smart.Load(); Check(smart.Entries[0].Account == "photo@example.com", "QR import uses encrypted history workflow");
                Guid namedId = smart.Entries[0].Id;
                Call(form, "RenameHistory", namedId, "工作邮箱"); smart.Load();
                Check(smart.Find(namedId).Name == "工作邮箱" && Field<AccountData>(form, "data").Account == "photo@example.com", "UI naming saves a label without replacing account");
                Check(Field<FlowLayoutPanel>(form, "historyList").Controls[0].Height >= 120, "named record has room for original identity");
                Call(form, "RestoreHistory", smart.Find(namedId));
                Check(Field<TextBox>(form, "account").Text == "photo@example.com" && Field<AccountData>(form, "data").Digits == 8, "named record restores original credentials and parameters");
                Field<TextBox>(form, "input").Text = smart.Find(namedId).OriginalText(); Call(form, "ParseInput"); smart.Load();
                Check(smart.Find(namedId).Name == "工作邮箱", "UI re-recognition keeps name");
                foreach (int width in new int[] { 780, 876, 1024 }) {
                    form.Size = new System.Drawing.Size(width, width == 780 ? 660 : 700); Layout(form); Application.DoEvents();
                    foreach (string control in new string[] { "qrUpload", "allCopy", "accountCopy", "passwordCopy", "secretCopy", "codeCopy", "replaceOtp" })
                        Check(Fits(Field<Control>(form, control)), control + " fits at window width " + width + " (bounds " + Field<Control>(form, control).Bounds + ", parent " + Field<Control>(form, control).Parent.ClientSize + ")");
                    Label otp = Field<Label>(form, "codeLabel");
                    System.Drawing.Size measured = TextRenderer.MeasureText(otp.Text, otp.Font, new System.Drawing.Size(Int32.MaxValue, Int32.MaxValue), TextFormatFlags.NoPadding | TextFormatFlags.SingleLine);
                    Check(measured.Width <= otp.Width && measured.Height <= otp.Height, "eight-digit code fits at window width " + width + " (measured " + measured + ", label " + otp.Size + ", font " + otp.Font.Size + ")");
                    int before = form.Width;
                    Call(form, "ToggleHistory"); Layout(form); Application.DoEvents();
                    Check(form.Width == before && !Field<FlowLayoutPanel>(form, "historyList").HorizontalScroll.Visible, "history fits without widening at " + width);
                    Call(form, "RestoreHistory", smart.Find(namedId)); Layout(form);
                    Check(!Field<bool>(form, "historyExpanded") && Field<Control>(form, "mainPage").Visible && form.Width == before, "history restore returns to parse without resizing at " + width);
                }
                form.ClientSize = new System.Drawing.Size(860, 660); Layout(form); Application.DoEvents();
                Layout(form);
                Control qrAction = Field<Control>(form, "qrUpload");
                Check(qrAction.Width >= 120 && qrAction.Right <= qrAction.Parent.ClientSize.Width, "QR upload action fits the desktop layout (bounds " + qrAction.Bounds + ", parent " + qrAction.Parent.ClientSize + ", form " + form.ClientSize + ")");
                Field<TextBox>(form, "input").SelectionLength = 0;
                Preview(form, checks, "windows-v1.7.1-main.png");
                Call(form, "ToggleHistory"); Layout(form); Application.DoEvents();
                Preview(form, checks, "windows-v1.7.1-history.png");
                string retainedInput = Field<TextBox>(form, "input").Text;
                MethodInfo keyDown = typeof(Control).GetMethod("OnKeyDown", BindingFlags.Instance | BindingFlags.NonPublic);
                keyDown.Invoke(form, new object[] { new KeyEventArgs(Keys.Escape) });
                Check(!Field<bool>(form, "historyExpanded") && Field<TextBox>(form, "input").Text == retainedInput && Field<AccountData>(form, "data") != null, "Escape returns from history without clearing input or results");
                keyDown.Invoke(form, new object[] { new KeyEventArgs(Keys.Escape) });
                Check(Field<TextBox>(form, "input").TextLength == 0 && Field<AccountData>(form, "data") == null && !Field<Control>(form, "codeCopy").Enabled, "Escape on parse page clears input and stale results");
                form.Hide();
                form.Close();
            }
            CheckNameDialog(checks, store);
            CheckReplacementDialog(checks, store);
            CheckTransferDialogs(checks, store);
            CheckHistoryManagement(checks, path);
            CheckAccountManagement(checks, folder);
            CheckSharedHistory(folder);
            CheckOrganizationUi(checks, folder);
            CheckContextMenuLifetime(path);
            CheckLoginDialog(checks, store);
            CheckLoginRecordCopy(checks, folder);
            CheckOfficialWebLogin(checks, folder);
            CheckCodexUsageDialog(checks, store);
            CheckManagedWorkspaceDialog(store);
            Console.WriteLine("PASS: " + passed + " UI integration checks; compact layout, history navigation, naming, live OTP, QR import, minimum size and Escape behavior.");
        }
        catch (Exception error)
        {
            Console.Error.WriteLine(error.GetType().FullName + ": " + error.Message);
            Console.Error.WriteLine(error.StackTrace);
            Environment.ExitCode = 1;
        }
        finally
        {
            if (uiContext != null) uiContext.Dispose();
            if (Directory.Exists(folder)) {
                string sessionFolder = path + ".sessions";
                if (Directory.Exists(sessionFolder)) {
                    foreach (string file in Directory.GetFiles(sessionFolder)) File.Delete(file);
                    Directory.Delete(sessionFolder);
                }
                foreach (string file in Directory.GetFiles(folder)) File.Delete(file);
                Directory.Delete(folder);
            }
        }
    }
}
