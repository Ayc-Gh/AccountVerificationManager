using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading.Tasks;
using System.Windows.Forms;
using CancellationToken = System.Threading.CancellationToken;
using CancellationTokenSource = System.Threading.CancellationTokenSource;

namespace AccountSplit2FA
{
    internal sealed class LoginDialog : Form
    {
        private enum SignInMode { Autofill, Manual }
        private enum RecordField { Account, Password, Code }
        private readonly Func<HistoryEntry> current;
        private readonly Action<string> openOfficialPage;
        private readonly Action<string> writeRecordClipboard;
        private readonly Action<HistoryEntry, DateTime> saveSubscriptionExpiration;
        private readonly ComboBox mode;
        private readonly Label feedback, recordAccount, recordCopyNotice;
        private readonly TextBox callback;
        private readonly ActionButton start, finish, cpa, sub, signOut, refreshWorkspace, copyWorkspace, viewMembers, viewInvoices;
        private readonly ActionButton copyRecordAccount, copyRecordPassword, copyRecordCode;
        private readonly CheckBox rememberLogin;
        private readonly Label workspaceName, workspaceStatus, membersDetails, billingDetails, codexDetails, workspaceNotice;
        private readonly Panel viewport;
        private readonly TabControl tabs;
        private readonly TabPage accountTab, workspaceTab;
        private readonly Label accountIdentity, subscription, workspaceSubscriptionStart, workspaceEntitlementExpiry,
            fiveHour, fiveHourReset, oneWeek, oneWeekReset, resetCredits, usageNotice;
        private readonly LinkLabel workspaceJump;
        private readonly Card identityCard, quotas, resetCard;
        private readonly AccountPlanBadge plan;
        private readonly ProgressTrack fiveHourTrack, oneWeekTrack;
        private static readonly Color HighTrack = Color.FromArgb(88, 128, 103), MidTrack = Color.FromArgb(170, 118, 37),
            LowTrack = Color.FromArgb(179, 91, 98), HighInk = Color.FromArgb(50, 86, 68), MidInk = Color.FromArgb(112, 82, 20);
        private readonly ActionButton refreshUsage, useResetCredit;
        private readonly CodexUsageClient usageClient;
        private readonly LoginSessionStore sessions;
        private readonly Func<string, bool> confirmReset;
        private readonly Timer expiry;
        private OAuthLogin login;
        private LoginCredential credential;
        private HistoryEntry sessionRecord;
        private SavedLogin savedLogin;
        private Guid? pendingLogoutId;
        private bool localLogoutPending;
        private LoginCallbackServer server;
        private LoginBrowser browser;
        private bool exchanging, workspaceSubscriptionVisible;
        private int generation;
        private CodexUsageSnapshot usage;
        private WorkspaceRecordsDialog workspaceRecords;
        private CancellationTokenSource usageRequest;
        private CancellationTokenSource sessionRequest;
        private DateTime nextRestore;
        private Guid? pendingResetRequest;
        private string pendingResetCard;
        public LoginDialog(Func<HistoryEntry> current) : this(current, new CodexUsageClient()) { }
        public LoginDialog(Func<HistoryEntry> current, LoginSessionStore sessions, Action<HistoryEntry, DateTime> saveSubscriptionExpiration)
            : this(current, new CodexUsageClient(), null, sessions, saveSubscriptionExpiration: saveSubscriptionExpiration) { }

        internal LoginDialog(Func<HistoryEntry> current, CodexUsageClient usageClient, Func<string, bool> confirmReset = null,
            LoginSessionStore sessions = null, Action<string> openOfficialPage = null, Action<string> writeRecordClipboard = null,
            Action<HistoryEntry, DateTime> saveSubscriptionExpiration = null) {
            this.current = delegate {
                try {
                    HistoryEntry entry = current();
                    return entry != null && !entry.IsExpired(DateTime.UtcNow) ? entry : null;
                } catch (Exception error) { if (!MainForm.HistoryFailure(error) && !(error is InvalidOperationException)) throw; return null; }
            };
            this.openOfficialPage = openOfficialPage ?? (address => Process.Start(new ProcessStartInfo(address) { UseShellExecute = true }));
            this.writeRecordClipboard = writeRecordClipboard ?? SensitiveClipboard.Write;
            this.saveSubscriptionExpiration = saveSubscriptionExpiration;
            this.usageClient = usageClient;
            this.sessions = sessions;
            this.confirmReset = confirmReset ?? (message => MessageBox.Show(this, message, "使用重置卡", MessageBoxButtons.YesNo,
                MessageBoxIcon.Question, MessageBoxDefaultButton.Button2) == DialogResult.Yes);
            Text = "账号信息与登录"; ClientSize = new Size(606, 600); Font = Theme.Font(10, FontStyle.Regular); BackColor = Theme.Background;
            AutoScaleDimensions = new SizeF(96, 96); AutoScaleMode = AutoScaleMode.Dpi;
            StartPosition = FormStartPosition.CenterParent; FormBorderStyle = FormBorderStyle.FixedDialog; MinimizeBox = MaximizeBox = false;
            viewport = new Panel { Dock = DockStyle.Fill, AutoScroll = true, BackColor = Theme.Background }; Controls.Add(viewport);
            Card recordCard = AddCard(viewport, 14, 12, 578, 56, Theme.Sage);
            recordAccount = AddLabel(recordCard, "", new Rectangle(14, 21, 244, 26), Theme.Ink);
            recordAccount.Font = Theme.Font(10, FontStyle.Bold);
            recordCopyNotice = AddLabel(recordCard, "", new Rectangle(14, 5, 244, 17), Theme.Muted);
            recordCopyNotice.Font = Theme.Font(8.5F, FontStyle.Regular);
            copyRecordAccount = AddRecordCopyButton(recordCard, "复制账号", new Rectangle(266, 12, 87, 32), RecordField.Account);
            copyRecordPassword = AddRecordCopyButton(recordCard, "复制密码", new Rectangle(361, 12, 87, 32), RecordField.Password);
            copyRecordCode = AddRecordCopyButton(recordCard, "复制验证码", new Rectangle(456, 12, 108, 32), RecordField.Code);
            tabs = new TabControl { Bounds = new Rectangle(14, 80, 578, 444), DrawMode = TabDrawMode.OwnerDrawFixed,
                SizeMode = TabSizeMode.Fixed, ItemSize = new Size(108, 32) };
            tabs.DrawItem += DrawTab;
            TabPage loginTab = new TabPage("登录") { BackColor = Theme.Background, UseVisualStyleBackColor = false };
            accountTab = new TabPage("账号信息") { BackColor = Theme.Background, UseVisualStyleBackColor = false };
            workspaceTab = new TabPage("工作空间与账单") { BackColor = Theme.Background, UseVisualStyleBackColor = false, AutoScroll = true };
            tabs.TabPages.AddRange(new TabPage[] { loginTab, accountTab, workspaceTab }); viewport.Controls.Add(tabs);
            Card signInCard = AddCard(loginTab, 14, 12, 542, 362, Theme.Paper);
            AddLabel(signInCard, "ChatGPT / OpenAI（Codex）", new Rectangle(18, 15, 506, 28), Theme.Ink).Font = Theme.Font(12, FontStyle.Bold);
            AddLabel(signInCard, "登录方式", new Rectangle(18, 53, 92, 32), Theme.Ink);
            mode = new ComboBox { DropDownStyle = ComboBoxStyle.DropDownList, Bounds = new Rectangle(120, 53, 404, 32), AccessibleName = "登录方式", ForeColor = Theme.Ink };
            mode.Items.AddRange(new object[] { "自动填充（Edge / Chrome）", "官方网页登录" });
            signInCard.Controls.Add(mode);
            AddLabel(signInCard, "可在 OpenAI 官方网页选择 Google 或手机号等方式登录。", new Rectangle(18, 94, 506, 67), Theme.Muted);
            start = new ActionButton { Text = "打开官方网页", Kind = ButtonKind.Primary, Bounds = new Rectangle(18, 169, 176, 36) }; start.Click += async delegate { await StartLogin(); }; signInCard.Controls.Add(start);
            rememberLogin = new CheckBox { Text = "在本机记住 ChatGPT 登录", Checked = true, Bounds = new Rectangle(211, 172, 304, 29),
                BackColor = Color.Transparent, ForeColor = Theme.Ink, Visible = sessions != null }; signInCard.Controls.Add(rememberLogin);
            AddLabel(signInCard, "网页未自动返回时，粘贴地址栏中的完整 localhost 回调地址。", new Rectangle(18, 218, 506, 27), Theme.Muted);
            callback = new TextBox { Bounds = new Rectangle(18, 251, 376, 30), MaxLength = 16384, AccessibleName = "授权回调地址",
                UseSystemPasswordChar = true, BackColor = Theme.Surface, ForeColor = Theme.Ink };
            finish = new ActionButton { Text = "完成登录", Kind = ButtonKind.Secondary, Bounds = new Rectangle(406, 246, 118, 36), Enabled = false }; finish.Click += async delegate { await Complete(callback.Text); }; signInCard.Controls.AddRange(new Control[] { callback, finish });
            feedback = AddLabel(signInCard, "授权结果必须与所选记录一致。导出的 JSON 含登录令牌，请妥善保管。", new Rectangle(18, 298, 506, 50), Theme.Muted);
            HistoryEntry selectedEntry = this.current();
            UpdateRecordControls(selectedEntry);
            bool preferOfficialWeb = selectedEntry != null && (OAuthLogin.IsPhoneAccount(selectedEntry.Account) || selectedEntry.Password.Length == 0);
            mode.SelectedIndex = (int)(preferOfficialWeb ? SignInMode.Manual : SignInMode.Autofill);

            identityCard = AddCard(accountTab, 14, 12, 542, 88, Theme.Lavender);
            accountIdentity = AddLabel(identityCard, "", new Rectangle(18, 11, 506, 28), Theme.Ink);
            accountIdentity.Font = Theme.Font(12, FontStyle.Bold);
            AddLabel(identityCard, "套餐类型", new Rectangle(18, 48, 70, 25), Theme.LavenderInk);
            plan = new AccountPlanBadge { Bounds = new Rectangle(92, 47, 170, 26), Font = Theme.Font(9, FontStyle.Bold) };
            identityCard.Controls.Add(plan);
            subscription = AddLabel(identityCard, "", new Rectangle(278, 47, 246, 27), Theme.Muted);
            subscription.TextAlign = ContentAlignment.MiddleRight; subscription.Font = Theme.Font(9, FontStyle.Regular);
            workspaceSubscriptionStart = AddLabel(identityCard, "", new Rectangle(18, 78, 252, 26), Theme.Muted);
            workspaceEntitlementExpiry = AddLabel(identityCard, "", new Rectangle(278, 78, 246, 26), Theme.Muted);
            workspaceSubscriptionStart.Font = workspaceEntitlementExpiry.Font = subscription.Font;
            workspaceEntitlementExpiry.TextAlign = ContentAlignment.MiddleRight;
            workspaceJump = new LinkLabel {
                Text = "查看工作空间详情", Bounds = new Rectangle(366, 11, 158, 28), Font = subscription.Font, TextAlign = ContentAlignment.MiddleRight,
                BackColor = Color.Transparent, LinkColor = Theme.Accent, VisitedLinkColor = Theme.Accent, ActiveLinkColor = Theme.Navy,
                LinkBehavior = LinkBehavior.AlwaysUnderline, UseMnemonic = false
            };
            workspaceJump.LinkClicked += delegate { tabs.SelectedTab = workspaceTab; refreshWorkspace.Focus(); };
            identityCard.Controls.Add(workspaceJump);
            workspaceSubscriptionStart.Visible = workspaceEntitlementExpiry.Visible = workspaceJump.Visible = false;

            quotas = AddCard(accountTab, 14, 108, 542, 119, Theme.Paper);
            AddLabel(quotas, "5 小时用量", new Rectangle(18, 9, 118, 25), Theme.Ink).Font = Theme.Font(10, FontStyle.Bold);
            fiveHour = AddLabel(quotas, "", new Rectangle(142, 9, 116, 25), Theme.Muted);
            fiveHourReset = AddLabel(quotas, "", new Rectangle(270, 9, 254, 25), Theme.Muted);
            fiveHourReset.TextAlign = ContentAlignment.MiddleRight;
            fiveHourTrack = AddTrack(quotas, 37);
            AddLabel(quotas, "一周用量", new Rectangle(18, 59, 118, 25), Theme.Ink).Font = Theme.Font(10, FontStyle.Bold);
            oneWeek = AddLabel(quotas, "", new Rectangle(142, 59, 116, 25), Theme.Muted);
            oneWeekReset = AddLabel(quotas, "", new Rectangle(270, 59, 254, 25), Theme.Muted);
            oneWeekReset.TextAlign = ContentAlignment.MiddleRight;
            oneWeekTrack = AddTrack(quotas, 87);
            fiveHour.Font = oneWeek.Font = Theme.Font(10, FontStyle.Bold);

            resetCard = AddCard(accountTab, 14, 235, 542, 86, Theme.Sage);
            resetCredits = AddLabel(resetCard, "", new Rectangle(18, 7, 506, 28), Theme.Ink);
            useResetCredit = new ActionButton { Text = "使用重置卡", AccessibleName = "使用重置卡", Kind = ButtonKind.Secondary, Bounds = new Rectangle(18, 41, 164, 36) };
            useResetCredit.Click += async delegate { await UseResetCredit(); }; resetCard.Controls.Add(useResetCredit);
            refreshUsage = new ActionButton { Text = "刷新全部信息", AccessibleName = "刷新全部信息", Kind = ButtonKind.Primary, Bounds = new Rectangle(404, 329, 152, 36) };
            refreshUsage.Click += async delegate { await RefreshUsage(); }; accountTab.Controls.Add(refreshUsage);
            usageNotice = AddLabel(accountTab, "", new Rectangle(24, 327, 366, 38), Theme.Muted);
            usageNotice.Font = Theme.Font(9, FontStyle.Regular);

            Card workspaceCard = AddCard(workspaceTab, 14, 12, 526, 106, Theme.Lavender);
            AddLabel(workspaceCard, "当前工作空间", new Rectangle(18, 8, 340, 25), Theme.Ink).Font = Theme.Font(11, FontStyle.Bold);
            workspaceName = AddLabel(workspaceCard, "", new Rectangle(18, 34, 338, 25), Theme.Ink);
            workspaceName.Font = Theme.Font(10, FontStyle.Bold);
            workspaceStatus = AddLabel(workspaceCard, "", new Rectangle(18, 59, 338, 20), Theme.Muted);
            workspaceNotice = AddLabel(workspaceCard, "", new Rectangle(18, 79, 490, 20), Theme.Muted);
            workspaceStatus.Font = workspaceNotice.Font = subscription.Font;
            refreshWorkspace = new ActionButton { Text = "刷新全部信息", Kind = ButtonKind.Primary, Bounds = new Rectangle(376, 10, 132, 31) };
            refreshWorkspace.Click += async delegate { await RefreshUsage(); };
            copyWorkspace = new ActionButton { Text = "复制工作空间 ID", Kind = ButtonKind.Secondary, Bounds = new Rectangle(376, 48, 132, 31) };
            copyWorkspace.Click += delegate { CopyWorkspaceId(); };
            workspaceCard.Controls.AddRange(new Control[] { refreshWorkspace, copyWorkspace });

            Card membersCard = AddCard(workspaceTab, 14, 126, 526, 77, Theme.Paper);
            AddLabel(membersCard, "成员与席位", new Rectangle(18, 8, 288, 25), Theme.Ink).Font = Theme.Font(11, FontStyle.Bold);
            viewMembers = new ActionButton { Text = "查看成员", Kind = ButtonKind.Secondary, Bounds = new Rectangle(376, 8, 132, 29) };
            viewMembers.Click += delegate { OpenWorkspaceRecords(true); }; membersCard.Controls.Add(viewMembers);
            membersDetails = AddLabel(membersCard, "", new Rectangle(18, 38, 490, 33), Theme.Muted);
            membersDetails.Font = subscription.Font;

            Card billingCard = AddCard(workspaceTab, 14, 211, 526, 104, Theme.Paper);
            AddLabel(billingCard, "订阅与账单", new Rectangle(18, 8, 288, 25), Theme.Ink).Font = Theme.Font(11, FontStyle.Bold);
            viewInvoices = new ActionButton { Text = "查看发票", Kind = ButtonKind.Secondary, Bounds = new Rectangle(376, 8, 132, 29) };
            viewInvoices.Click += delegate { OpenWorkspaceRecords(false); }; billingCard.Controls.Add(viewInvoices);
            billingDetails = AddLabel(billingCard, "", new Rectangle(18, 38, 490, 57), Theme.Muted);
            billingDetails.Font = subscription.Font;
            Card controlsCard = AddCard(workspaceTab, 14, 323, 526, 74, Theme.Sage);
            AddLabel(controlsCard, "Codex 额度与限制", new Rectangle(18, 8, 490, 25), Theme.Ink).Font = Theme.Font(11, FontStyle.Bold);
            codexDetails = AddLabel(controlsCard, "", new Rectangle(18, 35, 490, 36), Theme.Muted);
            codexDetails.Font = subscription.Font;

            cpa = new ActionButton { Text = "生成 CPA 文件", Kind = ButtonKind.Secondary, Bounds = new Rectangle(14, 541, 184, 38), Enabled = false }; cpa.Click += delegate { Export(false); };
            sub = new ActionButton { Text = "生成 sub2api 文件", Kind = ButtonKind.Secondary, Bounds = new Rectangle(208, 541, 208, 38), Enabled = false }; sub.Click += delegate { Export(true); };
            signOut = new ActionButton { Text = "退出本机登录", Kind = ButtonKind.Danger, Bounds = new Rectangle(428, 541, 164, 38), Enabled = false };
            signOut.Click += async delegate { await SignOut(); };
            viewport.Controls.AddRange(new Control[] { cpa, sub, signOut });
            expiry = new Timer { Interval = 1000 };
            expiry.Tick += async delegate {
                HistoryEntry entry = this.current();
                UpdateRecordControls(entry);
                if (sessionRequest != null) return;
                if (savedLogin != null && (credential == null || credential.Expires <= DateTime.UtcNow.AddMinutes(1))) {
                    if (DateTime.UtcNow >= nextRestore && usageRequest == null) await RestoreSavedLogin();
                } else if ((credential != null && !CredentialIsCurrent(entry)) || (credential == null && login != null && !LoginIsCurrent(entry))) ClearExpiredLogin();
                else if (credential != null) UpdateUsageControls();
            };
            expiry.Start(); ResetUsageNotice();
            if (sessions != null) Shown += async delegate { await RestoreSavedLogin(); };
        }
        private ActionButton AddRecordCopyButton(Control parent, string caption, Rectangle bounds, RecordField field)
        {
            ActionButton button = new ActionButton { Text = caption, AccessibleName = caption, Kind = ButtonKind.Secondary, Bounds = bounds,
                Font = Theme.Font(9, FontStyle.Regular) };
            button.Click += delegate { CopySelectedRecord(field); };
            parent.Controls.Add(button);
            return button;
        }
        private void UpdateRecordControls(HistoryEntry entry)
        {
            string identity = entry == null ? "所选记录不可用" : entry.Account.Length > 0 ? entry.Account : "未保存账号";
            if (recordAccount.Text != identity) {
                recordAccount.Text = identity;
                SetRecordCopyNotice(entry == null ? "请返回账号管理重新打开。" : "所选账号", entry == null);
            }
            copyRecordAccount.Enabled = entry != null && entry.Account.Length > 0;
            copyRecordPassword.Enabled = entry != null && entry.Password.Length > 0;
            copyRecordCode.Enabled = entry != null && entry.HasOtp;
        }
        private void SetRecordCopyNotice(string text, bool error = false)
        {
            recordCopyNotice.Text = text;
            recordCopyNotice.ForeColor = error ? Theme.Danger : Theme.Muted;
        }
        private void CopySelectedRecord(RecordField field)
        {
            HistoryEntry entry = current();
            UpdateRecordControls(entry);
            if (entry == null) return;
            try {
                string value, notice;
                switch (field) {
                    case RecordField.Account:
                        value = entry.Account; notice = "已复制账号";
                        break;
                    case RecordField.Password:
                        value = entry.Password; notice = "已复制密码";
                        break;
                    case RecordField.Code:
                        value = entry.HasOtp ? entry.CurrentCode(Totp.UnixNow()) : ""; notice = "已复制验证码";
                        break;
                    default: return;
                }
                if (value.Length == 0) return;
                writeRecordClipboard(value);
                SetRecordCopyNotice(notice);
            } catch (ExternalException) { SetRecordCopyNotice("剪贴板暂时不可用，请重试。", true); }
            catch (Exception error) { if (!MainForm.HistoryFailure(error)) throw; SetRecordCopyNotice("无法读取记录内容，请重试。", true); }
        }
        private static Card AddCard(Control parent, int left, int top, int width, int height, Color color)
        {
            Card card = new Card { Bounds = new Rectangle(left, top, width, height), FillColor = color, Radius = 12 };
            parent.Controls.Add(card);
            return card;
        }
        private static Label AddLabel(Control parent, string text, Rectangle bounds, Color color)
        {
            Label label = new Label { Text = text, ForeColor = color, AutoEllipsis = true, TextAlign = ContentAlignment.MiddleLeft,
                Bounds = bounds, BackColor = Color.Transparent, UseMnemonic = false };
            parent.Controls.Add(label);
            return label;
        }
        private static ProgressTrack AddTrack(Control parent, int top)
        {
            ProgressTrack track = new ProgressTrack { Bounds = new Rectangle(18, top, 506, 8), TrackColor = Theme.Line,
                TabStop = false, AccessibleRole = AccessibleRole.ProgressBar };
            parent.Controls.Add(track);
            return track;
        }
        private void DrawTab(object sender, DrawItemEventArgs e)
        {
            bool selected = (e.State & DrawItemState.Selected) != 0;
            Rectangle area = Rectangle.Inflate(e.Bounds, -1, -1);
            using (SolidBrush background = new SolidBrush(selected ? Theme.Sage : Theme.Surface)) e.Graphics.FillRectangle(background, e.Bounds);
            TextRenderer.DrawText(e.Graphics, tabs.TabPages[e.Index].Text, Font, area, selected ? Theme.Navy : Theme.Muted,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPrefix);
            if ((e.State & DrawItemState.Focus) != 0) ControlPaint.DrawFocusRectangle(e.Graphics, area, Theme.Focus, Theme.Sage);
        }
        protected override void OnShown(EventArgs e)
        {
            base.OnShown(e);
            Rectangle work = Screen.FromControl(this).WorkingArea;
            Size available = new Size(work.Width - 12, work.Height - 12);
            if (Width <= available.Width && Height <= available.Height) return;
            viewport.AutoScrollMinSize = ClientSize;
            Size = new Size(Math.Min(Width, available.Width), Math.Min(Height, available.Height));
            Location = new Point(Math.Max(work.Left, Math.Min(Left, work.Right - Width)),
                Math.Max(work.Top, Math.Min(Top, work.Bottom - Height)));
        }
        protected override void Dispose(bool disposing)
        {
            if (disposing && !IsDisposed && expiry != null) { expiry.Dispose(); StopLogin(); }
            base.Dispose(disposing);
        }
        private void SetNotice(string text, bool error) { if (!IsDisposed) { feedback.Text = text; feedback.ForeColor = error ? Theme.Danger : Theme.Muted; } }
        private void StopLogin() {
            generation++; login = null; credential = null; exchanging = false;
            savedLogin = null; sessionRecord = null;
            localLogoutPending = false; pendingLogoutId = null;
            usage = null; pendingResetRequest = null; pendingResetCard = null;
            if (workspaceRecords != null) workspaceRecords.Close();
            if (usageRequest != null) { usageRequest.Cancel(); usageRequest = null; }
            if (sessionRequest != null) { sessionRequest.Cancel(); sessionRequest = null; }
            cpa.Enabled = sub.Enabled = finish.Enabled = false; start.Enabled = mode.Enabled = true; start.Text = "打开官方网页";
            if (server != null) { server.Dispose(); server = null; }
            if (browser != null) { browser.Dispose(); browser = null; }
            rememberLogin.Enabled = true;
            callback.Clear(); ResetUsageNotice();
        }
        private bool LoginIsCurrent() { return LoginIsCurrent(current()); }
        private bool LoginIsCurrent(HistoryEntry entry) { return login != null && DateTime.UtcNow < login.Deadline && entry != null; }
        private bool CredentialIsCurrent() { return credential != null && CredentialIsCurrent(current()); }
        private bool CredentialIsCurrent(HistoryEntry record)
        {
            if (credential == null || credential.Expires <= DateTime.UtcNow || record == null) return false;
            if (savedLogin == null) return LoginIsCurrent(record);
            try { return sessions.IsCurrent(record, savedLogin); }
            catch (Exception error) { if (!MainForm.HistoryFailure(error)) throw; return false; }
        }
        private void ClearExpiredLogin()
        {
            StopLogin();
            SetNotice("记录失效或登录超时，请重新开始。", true);
            SetUsageNotice("记录失效或登录超时，请返回登录页。", true);
            SetWorkspaceNotice("记录失效或登录超时，请返回登录页。", true);
        }
        private bool StillCurrent(int stamp, LoginCredential target)
        {
            if (IsDisposed || Disposing || generation != stamp || !ReferenceEquals(credential, target)) return false;
            if (CredentialIsCurrent()) return true;
            ClearExpiredLogin();
            return false;
        }
        private void SetUsageNotice(string message, bool error)
        {
            usageNotice.Text = message;
            usageNotice.ForeColor = error ? Theme.Danger : Theme.Muted;
        }
        private void SetWorkspaceNotice(string message, bool error = false)
        {
            workspaceNotice.Text = message;
            workspaceNotice.ForeColor = error ? Theme.Danger : Theme.Muted;
        }
        private void ResetUsageNotice()
        {
            SetUsageNotice(credential == null ? "登录 ChatGPT 后可查询 Codex 套餐、用量和重置卡。" : "正在准备读取官方账号信息。", false);
            SetWorkspaceNotice("");
            UpdateUsageControls();
        }
        private void UpdateUsageControls()
        {
            DateTime now = DateTime.UtcNow;
            bool signedIn = credential != null && credential.Expires > now;
            accountIdentity.Text = credential == null ? "尚未登录" : "已登录  " + credential.DisplayIdentity;
            workspaceJump.Visible = signedIn;
            accountIdentity.Width = (signedIn ? workspaceJump.Left - workspaceSubscriptionStart.Height / 2 : subscription.Right) - accountIdentity.Left;
            string currentPlan = usage != null ? usage.Plan : "";
            string loginPlan = signedIn ? CodexUsageClient.CleanPlan(credential.Plan) : "";
            bool fromLogin = currentPlan.Length == 0 && loginPlan.Length > 0;
            string shownPlan = fromLogin ? loginPlan : currentPlan;
            plan.ShowPlan(shownPlan, fromLogin);
            subscription.Text = "套餐到期日期  ·  " + DisplayDate(usage == null ? null : usage.SubscriptionUntilUtc);
            ShowWorkspaceSubscription(shownPlan);
            ShowWindow("5 小时用量", fiveHour, fiveHourReset, fiveHourTrack, usage == null ? null : usage.FiveHours, now);
            ShowWindow("一周用量", oneWeek, oneWeekReset, oneWeekTrack, usage == null ? null : usage.OneWeek, now);
            string cards = "未提供";
            if (usage != null && usage.AvailableCredits.HasValue)
            {
                cards = "可用 " + usage.AvailableCredits.Value + " 张";
                if (usage.ApplicableCredits.HasValue) cards += "  ·  可用于当前账号 " + usage.ApplicableCredits.Value + " 张";
                if (usage.CreditUntilUtc.HasValue) cards += "  ·  最早到期 " + usage.CreditUntilUtc.Value.ToLocalTime().ToString("MM-dd HH:mm");
            }
            resetCredits.Text = "重置卡  ·  " + cards;
            bool idle = signedIn && usageRequest == null;
            bool canRefresh = sessionRequest == null && (idle || (sessionRecord != null && !localLogoutPending && usageRequest == null));
            refreshUsage.Enabled = canRefresh;
            useResetCredit.Text = pendingResetRequest.HasValue ? "重试同一重置请求" : "使用重置卡";
            useResetCredit.AccessibleName = useResetCredit.Text;
            useResetCredit.Enabled = idle && sessionRequest == null && (pendingResetRequest.HasValue || (usage != null && usage.CanRedeem(now)));
            cpa.Enabled = sub.Enabled = credential != null && credential.Expires > now && credential.CanExport && sessionRequest == null;
            signOut.Enabled = sessionRequest == null && (credential != null || sessionRecord != null);
            UpdateWorkspaceDetails(canRefresh);
        }
        private static string DisplayDate(DateTime? value, string format = "yyyy-MM-dd HH:mm")
        {
            return value.HasValue ? value.Value.ToLocalTime().ToString(format) : "未提供";
        }
        private void ShowWorkspaceSubscription(string shownPlan)
        {
            bool show = CodexUsageClient.IsWorkspacePlan(shownPlan);
            workspaceSubscriptionStart.Text = "工作空间订阅开始日期  ·  " + DisplayDate(usage == null ? null : usage.SubscriptionStartsUtc, "yyyy-MM-dd");
            workspaceEntitlementExpiry.Text = "工作空间权益到期日期  ·  " + DisplayDate(usage == null ? null : usage.WorkspaceEntitlementUntilUtc, "yyyy-MM-dd");
            if (show == workspaceSubscriptionVisible) return;
            workspaceSubscriptionVisible = show;
            workspaceSubscriptionStart.Visible = workspaceEntitlementExpiry.Visible = show;
            int offset = (workspaceSubscriptionStart.Height + Math.Max(1, workspaceSubscriptionStart.Height / 6)) * (show ? 1 : -1);
            identityCard.Height += offset;
            quotas.Top += offset;
            resetCard.Top += offset;
            refreshUsage.Top += offset;
            usageNotice.Top += offset;
        }
        private void OpenWorkspaceRecords(bool members)
        {
            if (!CredentialIsCurrent()) { ClearExpiredLogin(); return; }
            if (workspaceRecords != null) return;
            using (WorkspaceRecordsDialog detail = CreateWorkspaceRecordsDialog(members)) {
                workspaceRecords = detail;
                try { detail.ShowDialog(this); }
                finally { workspaceRecords = null; }
            }
        }
        private WorkspaceRecordsDialog CreateWorkspaceRecordsDialog(bool members)
        {
            int stamp = generation;
            string accountId = credential.AccountId;
            Func<bool> isCurrent = () => !IsDisposed && !Disposing && generation == stamp && credential != null &&
                credential.AccountId == accountId && CredentialIsCurrent();
            return new WorkspaceRecordsDialog(members, isCurrent, async (offset, refreshSummary, cancellation) => {
                CodexUsageSnapshot previousUsage = usage;
                if (refreshSummary) await RefreshUsage();
                cancellation.ThrowIfCancellationRequested();
                if (!isCurrent()) return null;
                LoginCredential target = credential;
                CodexWorkspace workspace = usage == null || (refreshSummary && ReferenceEquals(usage, previousUsage)) ? null : usage.Workspace;
                return await Task.Run(() => ReadWorkspaceRecords(members, target, workspace, offset, cancellation), cancellation);
            });
        }
        private WorkspaceRecordPage ReadWorkspaceRecords(bool members, LoginCredential target, CodexWorkspace workspace, int offset,
            CancellationToken cancellation)
        {
            if (members) {
                CodexMemberPage result = usageClient.ReadMemberPage(target, offset, cancellation);
                WorkspaceRecordPage page = new WorkspaceRecordPage(result.State, result.HasMore, result.Total);
                foreach (CodexWorkspaceMember member in result.Members)
                    page.Rows.Add(new string[] { Provided(member.Name) + (member.IsCurrentUser ? "（我）" : ""), Provided(member.Role), Provided(member.SeatType) });
                return page;
            }
            CodexInvoicePage invoices = usageClient.ReadInvoices(target, workspace, cancellation);
            WorkspaceRecordPage billing = new WorkspaceRecordPage(invoices.State, invoices.HasMore, null);
            foreach (CodexInvoice invoice in invoices.Invoices)
                billing.Rows.Add(new string[] { DisplayDate(invoice.CreatedUtc, "yyyy-MM-dd"), Provided(invoice.Status), Provided(invoice.Amount) });
            return billing;
        }
        private static string Provided(string text) { return String.IsNullOrWhiteSpace(text) ? "未提供" : text; }
        private static string Decision(bool? value, string yes, string no) { return !value.HasValue ? "未提供" : value.Value ? yes : no; }
        private static string CreditText(CodexUsageSnapshot value)
        {
            if (value == null) return "未提供";
            if (value.UnlimitedCodexCredits == true) return "不限";
            if (!String.IsNullOrWhiteSpace(value.CodexCreditBalance)) return value.CodexCreditBalance;
            return Decision(value.HasCodexCredits, "有可用额度", "无可用额度");
        }
        private void UpdateWorkspaceDetails(bool canRefresh)
        {
            LoginCredential target = credential;
            bool signedIn = target != null && target.Expires > DateTime.UtcNow;
            CodexUsageSnapshot snapshot = signedIn ? usage : null;
            CodexWorkspace active = snapshot == null ? null : snapshot.Workspace;
            if (active != null && active.Id != target.AccountId) active = null;
            bool canReadWorkspace = signedIn && !String.IsNullOrEmpty(target.AccountId);
            refreshWorkspace.Enabled = canRefresh;
            copyWorkspace.Enabled = canReadWorkspace;
            viewMembers.Enabled = viewInvoices.Enabled = canReadWorkspace && usageRequest == null && sessionRequest == null;
            workspaceName.Text = signedIn ? "名称 · " + Provided(active == null ? null : active.Name) : "登录 ChatGPT 后查看当前工作空间。";
            workspaceStatus.Text = signedIn ? "工作空间 ID · " + Provided(target.AccountId) : "";
            string liveStatus = active == null ? "未提供" : active.IsDeactivated == true ? "已停用" :
                Decision(active.CanAccessWithSession, "当前会话可访问", "当前会话无法访问");
            membersDetails.Text = "我的角色 " + Provided(active == null ? null : active.Role) +
                " · 我的席位 " + Provided(active == null ? null : active.SeatType) + "\n访问状态 " + liveStatus;
            if (snapshot == null) {
                billingDetails.Text = "订阅、账期和续费信息未提供。";
                codexDetails.Text = "Codex 额度与限制信息未提供。";
                return;
            }
            billingDetails.Text = "订阅 " + Decision(snapshot.SubscriptionActive, "有效", "无有效订阅") + " · 账期 " + Provided(snapshot.BillingPeriod) +
                " · 币种 " + Provided(snapshot.BillingCurrency) + "\n自动续费 " + Decision(snapshot.AutoRenew, "开启", "关闭") +
                " · 下次续费 " + DisplayDate(snapshot.RenewsUtc, "yyyy-MM-dd") + "\n欠费状态 " + Decision(snapshot.Delinquent, "欠费", "未欠费") +
                " · 宽限期至 " + DisplayDate(snapshot.GracePeriodEndUtc);
            codexDetails.Text = "Codex 额度余额 " + CreditText(snapshot) + "\n用量限制原因 " + Provided(snapshot.UsageRestriction);
        }
        private void CopyWorkspaceId()
        {
            if (!CredentialIsCurrent() || String.IsNullOrEmpty(credential.AccountId)) return;
            try { SensitiveClipboard.Write(credential.AccountId); copyWorkspace.ShowCopied(); }
            catch (System.Runtime.InteropServices.ExternalException) { SetWorkspaceNotice("剪贴板暂时不可用，请重试。", true); }
        }
        private static void ShowWindow(string name, Label balance, Label reset, ProgressTrack track, CodexUsageWindow window, DateTime now)
        {
            decimal? remaining = window == null ? null : window.Remaining;
            balance.Text = window == null ? "未提供" : window.BalanceText;
            reset.Text = window == null ? "重置时间未知" : window.ResetText(now);
            Color fill = Theme.Line, ink = Theme.Muted;
            if (remaining.HasValue) {
                if (remaining.Value >= 50) { fill = HighTrack; ink = HighInk; }
                else if (remaining.Value >= 25) { fill = MidTrack; ink = MidInk; }
                else { fill = LowTrack; ink = Theme.Danger; }
            }
            balance.ForeColor = ink;
            balance.AccessibleName = name + " · " + balance.Text;
            reset.AccessibleName = name + " · " + reset.Text;
            track.AccessibleName = balance.AccessibleName;
            track.BarColor = fill;
            track.Fraction = remaining.HasValue ? (float)(remaining.Value / 100m) : 0;
        }
        private void ShowRefreshedUsage()
        {
            string updated = "已更新于 " + usage.FetchedUtc.ToLocalTime().ToString("HH:mm:ss") + "。未返回的字段显示为未提供。";
            bool readWorkspace = usage.ReadWorkspace || usage.ReadSubscription || usage.WorkspaceEntitlementUntilUtc.HasValue;
            SetWorkspaceNotice(readWorkspace ? updated : "暂时无法读取工作空间详情，请稍后刷新。", !readWorkspace);
            if (pendingResetRequest.HasValue)
                SetUsageNotice("上次重置结果尚未确认。可重试同一请求，系统会沿用原重置卡和请求标识。", true);
            else if (!usage.ReadUsage && !usage.ReadCredits && !readWorkspace)
                SetUsageNotice("暂时无法读取官方账号信息，请稍后刷新。", true);
            else
                SetUsageNotice(updated, false);
        }
        private Task RefreshUsage() { return RefreshUsageCore(true); }
        private async Task RefreshUsageCore(bool recoverAuthorization)
        {
            if (usageRequest != null || sessionRequest != null) return;
            if (credential == null) { if (recoverAuthorization && sessionRecord != null && !localLogoutPending) await RestoreSavedLogin(); return; }
            if (recoverAuthorization && savedLogin != null && credential.Expires <= DateTime.UtcNow.AddMinutes(1)) {
                await RestoreSavedLogin(); return;
            }
            int stamp = generation; LoginCredential target = credential;
            if (!StillCurrent(stamp, target)) return;
            HistoryEntry record = current();
            bool retry = false;
            CancellationTokenSource request = new CancellationTokenSource();
            usageRequest = request; UpdateUsageControls(); SetUsageNotice("正在读取官方账号信息…", false);
            SetWorkspaceNotice("正在读取当前工作空间…");
            try {
                CodexUsageSnapshot result = await Task.Run(() => usageClient.Refresh(target, request.Token));
                if (!StillCurrent(stamp, target)) return;
                usage = result; ShowRefreshedUsage();
                DateTime? planExpiration = result.SubscriptionUntilUtc;
                if (saveSubscriptionExpiration != null && result.ReadSubscription && planExpiration > DateTime.UtcNow && record != null &&
                    record.ExpiresAtUtc != planExpiration) {
                    try { saveSubscriptionExpiration(record, planExpiration.Value); }
                    catch (Exception error) {
                        if (!MainForm.HistoryFailure(error)) throw;
                        SetUsageNotice(usageNotice.Text + " 本机保留时间保存失败。", true);
                    }
                }
            } catch (OperationCanceledException) { }
            catch (UnauthorizedAccessException) {
                if (StillCurrent(stamp, target)) {
                    if (recoverAuthorization && savedLogin != null) retry = true;
                    else {
                        ClearExpiredLogin();
                        SetUsageNotice("官方账号授权失效或不一致，请重新登录。", true);
                        SetWorkspaceNotice("官方账号授权失效或不一致，请重新登录。", true);
                    }
                }
            } finally { FinishUsageRequest(request); }
            if (retry) await RestoreSavedLogin(target.Access);
        }
        private void FinishUsageRequest(CancellationTokenSource request)
        {
            if (ReferenceEquals(usageRequest, request)) usageRequest = null;
            request.Dispose();
            if (!IsDisposed && !Disposing) UpdateUsageControls();
        }
        private async Task UseResetCredit()
        {
            if (usageRequest != null || sessionRequest != null || credential == null) return;
            int stamp = generation; LoginCredential target = credential;
            if (!StillCurrent(stamp, target)) return;
            bool retry = pendingResetRequest.HasValue;
            if (!retry && (usage == null || !usage.CanRedeem(DateTime.UtcNow))) return;
            CancellationTokenSource request = new CancellationTokenSource();
            string confirmedResult = null;
            usageRequest = request; UpdateUsageControls(); SetUsageNotice("正在重新确认重置卡状态…", false);
            try {
                CodexUsageSnapshot fresh = await Task.Run(() => usageClient.Refresh(target, request.Token, includeWorkspaceEntitlement: false));
                if (!StillCurrent(stamp, target)) return;
                KeepWorkspaceEntitlement(target, fresh);
                usage = fresh; UpdateUsageControls();
                if (!retry && !fresh.CanRedeem(DateTime.UtcNow)) {
                    SetUsageNotice("官方服务未确认有可用于此账号的重置卡。", true); return;
                }
                string confirmation = retry
                    ? "将为 " + target.Email + " 重试同一重置请求。若上次请求尚未生效，这次最多会消耗原请求的一张重置卡。"
                    : "为 " + target.Email + " 重置 Codex 用量？确认后可能消耗一张重置卡，并由官方服务决定可重置的用量窗口。";
                if (!confirmReset(confirmation)) { if (StillCurrent(stamp, target)) ShowRefreshedUsage(); return; }
                if (!StillCurrent(stamp, target)) return;
                DateTime now = DateTime.UtcNow;
                if (!retry && (!fresh.CanRedeem(now) || now < fresh.FetchedUtc || now - fresh.FetchedUtc > TimeSpan.FromMinutes(2))) {
                    SetUsageNotice("确认期间重置卡状态可能已变化，请重新点击查询。", true); return;
                }
                Guid requestId = pendingResetRequest ?? Guid.NewGuid();
                string card = retry ? pendingResetCard : fresh.CreditId;
                pendingResetRequest = requestId; pendingResetCard = card;
                SetUsageNotice("正在提交用户确认的重置请求…", false);
                string resultMessage;
                bool resultError;
                try {
                    DateTime? deadline = login == null ? (DateTime?)null : login.Deadline;
                    SavedLogin expected = savedLogin;
                    CodexResetOutcome outcome = await Task.Run(() => {
                        request.Token.ThrowIfCancellationRequested();
                        HistoryEntry entry = current();
                        if (entry == null || (expected != null ? !sessions.IsCurrent(entry, expected) : DateTime.UtcNow >= deadline))
                            throw new UnauthorizedAccessException();
                        return usageClient.Redeem(target, requestId, card, request.Token);
                    });
                    if (!StillCurrent(stamp, target)) return;
                    pendingResetRequest = null; pendingResetCard = null;
                    resultError = outcome == CodexResetOutcome.NoCredit || outcome == CodexResetOutcome.NothingToReset;
                    resultMessage = ResetOutcomeText(outcome);
                    confirmedResult = resultMessage;
                } catch (Exception error) {
                    if (!(error is IOException || error is FormatException)) throw;
                    if (!StillCurrent(stamp, target)) return;
                    resultError = true;
                    resultMessage = "官方服务尚未确认重置结果。可重试同一请求，应用会沿用原重置卡和请求标识。";
                }
                CodexUsageSnapshot after = await Task.Run(() => usageClient.Refresh(target, request.Token, includeWorkspaceEntitlement: false));
                if (!StillCurrent(stamp, target)) return;
                KeepWorkspaceEntitlement(target, after);
                usage = after; SetUsageNotice(resultMessage, resultError);
            } catch (OperationCanceledException) { }
            catch (UnauthorizedAccessException) {
                if (StillCurrent(stamp, target)) {
                    ClearExpiredLogin();
                    SetUsageNotice((confirmedResult ?? "") + "官方账号授权失效或不一致，请重新登录。", true);
                }
            } finally { FinishUsageRequest(request); }
        }
        private void FinishSessionRequest(CancellationTokenSource request)
        {
            if (ReferenceEquals(sessionRequest, request)) sessionRequest = null;
            request.Dispose();
            if (!IsDisposed && !Disposing) UpdateUsageControls();
        }
        private async Task RestoreSavedLogin(string rejectedAccess = null)
        {
            if (sessions == null || sessionRequest != null || localLogoutPending) return;
            HistoryEntry entry = current();
            if (entry == null) { if (credential != null) ClearExpiredLogin(); return; }
            int stamp = generation;
            bool opening = credential == null;
            Guid? expected = savedLogin == null ? (Guid?)null : savedLogin.SessionId;
            CancellationTokenSource request = new CancellationTokenSource();
            sessionRequest = request; nextRestore = DateTime.UtcNow.AddMinutes(1); UpdateUsageControls();
            bool restored = false;
            try {
                SavedLogin result = await Task.Run(() => sessions.Restore(entry, request.Token, rejectedAccess, expected, current));
                if (IsDisposed || stamp != generation || current() == null) return;
                if (result == null) { if (!opening) ClearExpiredLogin(); return; }
                if (credential != null && credential.AccountId != result.Credential.AccountId) {
                    ClearExpiredLogin();
                    SetUsageNotice("授权已在另一窗口更新，请重新打开账号信息。", true);
                    SetWorkspaceNotice("授权已在另一窗口更新，请重新打开账号信息。", true);
                    return;
                }
                savedLogin = result; sessionRecord = entry; credential = result.Credential;
                mode.Enabled = rememberLogin.Enabled = false;
                finish.Enabled = false; start.Text = "重新开始登录";
                SetNotice("已恢复本机 ChatGPT 登录。" + (credential.Email.Length == 0 ? "当前授权未返回邮箱，无法生成 CPA 或 sub2api 文件。" : ""), false);
                if (opening) tabs.SelectedTab = accountTab;
                restored = true;
            } catch (OperationCanceledException) { }
            catch (UnauthorizedAccessException) {
                if (!IsDisposed && generation == stamp) ClearExpiredLogin();
            } catch (Exception error) {
                if (!MainForm.HistoryFailure(error)) throw;
                if (!IsDisposed && generation == stamp) {
                    sessionRecord = entry;
                    SetUsageNotice("暂时无法恢复本机登录。可重试、退出本机登录或重新授权。", true);
                    SetWorkspaceNotice("暂时无法恢复本机登录，请刷新后重试。", true);
                    SetNotice("暂时无法恢复本机登录，请重试或重新授权。", true);
                }
            } finally { FinishSessionRequest(request); }
            if (restored && !IsDisposed && stamp == generation) await RefreshUsageCore(false);
        }
        private async Task SignOut()
        {
            HistoryEntry record = sessionRecord;
            Guid? expected = savedLogin == null ? pendingLogoutId : savedLogin.SessionId;
            StopLogin();
            int stamp = generation;
            if (sessions != null && record != null) {
                start.Enabled = false;
                try { await Task.Run(() => sessions.Remove(record, expected)); }
                catch (Exception error) {
                    if (!(MainForm.HistoryFailure(error) || error is InvalidOperationException)) throw;
                    if (!IsDisposed && stamp == generation) {
                        start.Enabled = true;
                        if (!(error is InvalidOperationException)) {
                            sessionRecord = record; pendingLogoutId = expected; localLogoutPending = true;
                            SetNotice("当前界面已退出，但本机凭据未能删除。请检查权限并重试。", true);
                            SetUsageNotice("当前界面已退出，但本机凭据未能删除。请重试。", true);
                        } else SetNotice("当前界面已退出。另一窗口中更新的登录仍保留。", true);
                        UpdateUsageControls();
                    }
                    return;
                }
            }
            if (IsDisposed || stamp != generation) return;
            start.Enabled = true;
            tabs.SelectedIndex = 0;
            SetNotice("已退出本应用的登录。", false);
        }
        private void KeepWorkspaceEntitlement(LoginCredential target, CodexUsageSnapshot fresh)
        {
            if (usage == null) return;
            string fallback = CodexUsageClient.CleanPlan(target.Plan);
            string previousPlan = usage.Plan.Length == 0 ? fallback : usage.Plan;
            string currentPlan = fresh.Plan.Length == 0 ? fallback : fresh.Plan;
            if (String.Equals(previousPlan, currentPlan, StringComparison.OrdinalIgnoreCase) && CodexUsageClient.IsWorkspacePlan(currentPlan) &&
                (usage.Workspace == null || usage.Workspace.Id == target.AccountId)) {
                fresh.WorkspaceEntitlementUntilUtc = usage.WorkspaceEntitlementUntilUtc;
                if (usage.Workspace != null) fresh.Workspace = usage.Workspace;
                fresh.ReadWorkspace = usage.ReadWorkspace;
                if (!fresh.SubscriptionActive.HasValue) fresh.SubscriptionActive = usage.SubscriptionActive;
                if (!fresh.AutoRenew.HasValue) fresh.AutoRenew = usage.AutoRenew;
                if (!fresh.Delinquent.HasValue) fresh.Delinquent = usage.Delinquent;
                if (String.IsNullOrEmpty(fresh.BillingPeriod)) fresh.BillingPeriod = usage.BillingPeriod;
                if (String.IsNullOrEmpty(fresh.BillingCurrency)) fresh.BillingCurrency = usage.BillingCurrency;
                if (fresh.AutoRenew == true && !fresh.RenewsUtc.HasValue) fresh.RenewsUtc = usage.RenewsUtc;
                if (!fresh.GracePeriodEndUtc.HasValue) fresh.GracePeriodEndUtc = usage.GracePeriodEndUtc;
            }
        }
        private static string ResetOutcomeText(CodexResetOutcome outcome)
        {
            switch (outcome) {
                case CodexResetOutcome.Reset: return "官方服务已确认重置。";
                case CodexResetOutcome.AlreadyRedeemed: return "官方服务确认此重置请求已经处理。";
                case CodexResetOutcome.NoCredit: return "官方服务未找到可用的重置卡。";
                default: return "官方服务判定当前没有可重置的用量。";
            }
        }
        private static OAuthLogin PrepareLogin(SignInMode method, HistoryEntry entry)
        {
            if (entry == null || String.IsNullOrWhiteSpace(entry.Account)) throw new FormatException("请先选择包含账号的未到期记录。");
            bool phone = OAuthLogin.IsPhoneAccount(entry.Account);
            bool autofill = method == SignInMode.Autofill;
            if (autofill && phone) throw new FormatException("这条记录使用手机号。请选择官方网页登录。");
            if (autofill && entry.Password.Length == 0) throw new FormatException("这条记录没有保存密码。请选择官方网页登录。");
            return new OAuthLogin(LoginProvider.OpenAI, entry.Account, includeLoginHint: autofill);
        }
        private async Task StartLogin() {
            StopLogin();
            SignInMode method = (SignInMode)mode.SelectedIndex;
            int stamp = generation;
            try {
                login = PrepareLogin(method, current());
                Action<string> onCallback = address => { if (!IsDisposed && IsHandleCreated) BeginInvoke((Action)(async delegate { if (stamp == generation) await Complete(address); })); };
                server = new LoginCallbackServer(login, onCallback);
                finish.Enabled = true; start.Text = "重新开始登录"; mode.Enabled = false;
                await OpenLoginPage(login, method, stamp, onCallback);
            } catch (Exception e) { if (stamp != generation || IsDisposed || exchanging || credential != null) return; StopLogin(); SetNotice(e is FormatException ? e.Message : e is SocketException ? "本机回调端口已被占用，请关闭其他登录窗口后重试。" : "无法打开或连接浏览器，请重试或选择官方网页登录。", true); }
        }
        private async Task OpenLoginPage(OAuthLogin flow, SignInMode method, int stamp, Action<string> onCallback)
        {
            if (method != SignInMode.Autofill) {
                openOfficialPage(flow.AuthorizationUrl);
                SetNotice("请在官方网页完成登录与授权，返回账号须与所选记录一致。", false);
                return;
            }
            browser = new LoginBrowser();
            await browser.Run(flow, current, onCallback, text => { if (stamp == generation) SetNotice(text, false); });
        }
        private async Task Complete(string address) {
            if (login == null || exchanging || credential != null) return;
            callback.Clear();
            if (!LoginIsCurrent()) { StopLogin(); SetNotice("记录失效或登录超时，请重新开始。", true); return; }
            try { login.ValidateCallback(address); } catch (FormatException e) { if (login.IsDenial(address)) StopLogin(); SetNotice(e.Message, true); return; }
            int stamp = generation; OAuthLogin flow = login; exchanging = true; start.Enabled = finish.Enabled = false; callback.Clear(); SetNotice("正在向官方授权服务交换凭据…", false);
            try {
                LoginCredential result = await Task.Run(() => flow.Exchange(address)); if (IsDisposed || stamp != generation) return;
                if (!LoginIsCurrent()) { StopLogin(); SetNotice("记录失效或登录超时，未保留授权结果。", true); return; }
                bool storeOnDisk = sessions != null && rememberLogin.Checked;
                HistoryEntry record = current();
                if (record == null) { ClearExpiredLogin(); return; }
                if (sessions != null) {
                    try {
                        SavedLogin saved = storeOnDisk ? await Task.Run(() => sessions.SaveNew(record, result, current)) : null;
                        if (!storeOnDisk) await Task.Run(() => sessions.Remove(record, null));
                        if (IsDisposed || stamp != generation || !LoginIsCurrent()) return;
                        savedLogin = saved; sessionRecord = saved != null ? record : null;
                    } catch (Exception error) {
                        if (!MainForm.HistoryFailure(error)) throw;
                        if (IsDisposed || stamp != generation || !LoginIsCurrent()) return;
                        sessionRecord = record;
                        SetNotice("登录成功，但未能更新本机登录存储。", true);
                    }
                }
                credential = result; start.Enabled = true; rememberLogin.Enabled = false;
                if (server != null) { server.Dispose(); server = null; } if (browser != null) { browser.Dispose(); browser = null; }
                if (!feedback.Text.Contains("未能更新")) {
                    string exportNotice = result.CanExport ? "可以分别生成两种文件；JSON 含可用登录令牌，请妥善保管。" :
                        result.Email.Length == 0 ? "当前授权未返回邮箱，无法生成 CPA 或 sub2api 文件。" : "重新授权当前工作空间后可导出凭据。";
                    SetNotice("登录成功：" + result.DisplayIdentity + "\n" + exportNotice, false);
                }
                ResetUsageNotice();
                tabs.SelectedTab = accountTab; await RefreshUsage();
            } catch (Exception e) { if (!IsDisposed && stamp == generation) { StopLogin(); SetNotice(e is FormatException ? e.Message : "登录失败，请检查网络后重新开始。", true); } }
            finally { if (!IsDisposed && stamp == generation) exchanging = false; }
        }
        private void Export(bool sub2api) {
            if (!CredentialIsCurrent()) { ClearExpiredLogin(); return; }
            LoginCredential target = credential; int stamp = generation;
            try {
                using (SaveFileDialog save = new SaveFileDialog { Title = "保存登录凭据（含明文令牌）", Filter = "JSON 文件 (*.json)|*.json", FileName = (sub2api ? "sub2api-" : "codex-") + DateTime.Now.ToString("yyyyMMdd-HHmmss") + ".json" }) {
                    if (save.ShowDialog(this) != DialogResult.OK) return;
                    if (!StillCurrent(stamp, target)) return;
                    string json = target.Export(sub2api), temporary = save.FileName + ".tmp." + Guid.NewGuid().ToString("N");
                    try { File.WriteAllText(temporary, json, new UTF8Encoding(false)); if (File.Exists(save.FileName)) File.Replace(temporary, save.FileName, null); else File.Move(temporary, save.FileName); } finally { if (File.Exists(temporary)) File.Delete(temporary); }
                }
                SetNotice((sub2api ? "sub2api" : "CPA") + " 文件已生成，可继续生成另一种格式。", false);
            } catch (Exception e) { SetNotice(e is FormatException ? e.Message : "文件保存失败，请重试。", true); }
        }
    }

    internal sealed class WorkspaceRecordPage
    {
        public readonly CodexDetailState State;
        public readonly bool HasMore;
        public readonly int? Total;
        public readonly List<string[]> Rows = new List<string[]>();

        public WorkspaceRecordPage(CodexDetailState state, bool hasMore, int? total)
        {
            State = state;
            HasMore = hasMore;
            Total = total;
        }
    }

    internal sealed class WorkspaceRecordsDialog : Form
    {
        private const int MemberPageSize = 25;
        private readonly bool members;
        private readonly Func<bool> isCurrent;
        private readonly Func<int, bool, CancellationToken, Task<WorkspaceRecordPage>> readPage;
        private readonly ListView records;
        private readonly Label status;
        private readonly ActionButton previous, next, reload;
        private readonly LinkLabel browser;
        private CancellationTokenSource request;
        private int offset;

        public WorkspaceRecordsDialog(bool members, Func<bool> isCurrent, Func<int, bool, CancellationToken, Task<WorkspaceRecordPage>> readPage)
        {
            this.members = members; this.isCurrent = isCurrent; this.readPage = readPage;
            Text = members ? "工作空间成员与席位" : "工作空间发票";
            ClientSize = new Size(556, 369); MinimumSize = new Size(462, 293);
            StartPosition = FormStartPosition.CenterParent; ShowInTaskbar = false;
            MinimizeBox = MaximizeBox = false; BackColor = Theme.Background; Font = Theme.Font(10, FontStyle.Regular);
            AutoScaleDimensions = new SizeF(96, 96); AutoScaleMode = AutoScaleMode.Dpi;

            records = new ListView { Bounds = new Rectangle(16, 16, 524, 218), View = View.Details, FullRowSelect = true,
                MultiSelect = false, HeaderStyle = ColumnHeaderStyle.Nonclickable, BackColor = Theme.Paper, ForeColor = Theme.Ink,
                AccessibleName = Text, Anchor = AnchorStyles.Top | AnchorStyles.Left | AnchorStyles.Right | AnchorStyles.Bottom };
            records.Columns.Add(members ? "成员" : "日期", 230);
            records.Columns.Add(members ? "角色" : "状态", 106);
            records.Columns.Add(members ? "席位" : "金额", 153);
            records.ClientSizeChanged += delegate {
                int first = records.ClientSize.Width - records.Columns[1].Width - records.Columns[2].Width - SystemInformation.VerticalScrollBarWidth;
                records.Columns[0].Width = Math.Max(90, first);
            };
            Controls.Add(records);
            status = new Label { Bounds = new Rectangle(16, 240, 524, 34), ForeColor = Theme.Muted, TextAlign = ContentAlignment.MiddleLeft,
                UseMnemonic = false, AutoEllipsis = true, Anchor = AnchorStyles.Bottom | AnchorStyles.Left | AnchorStyles.Right };
            Controls.Add(status);
            previous = MakeButton("上一页", 16, 84); previous.Visible = members;
            next = MakeButton("下一页", 108, 84); next.Visible = members;
            reload = MakeButton("刷新信息和本页", members ? 200 : 16, 144);
            previous.Click += async delegate { await LoadPage(Math.Max(0, offset - MemberPageSize)); };
            next.Click += async delegate { await LoadPage(offset + MemberPageSize); };
            reload.Click += async delegate { await LoadPage(offset, refreshSummary: true); };
            browser = new LinkLabel { Text = "在浏览器打开（需浏览器登录）", Bounds = new Rectangle(291, 326, 249, 28),
                Font = Theme.Font(9, FontStyle.Regular), LinkColor = Theme.Accent, ActiveLinkColor = Theme.Navy,
                Anchor = AnchorStyles.Bottom | AnchorStyles.Right, TextAlign = ContentAlignment.MiddleRight };
            browser.LinkClicked += delegate { OpenBrowser(); }; Controls.Add(browser);
            Shown += async delegate { await LoadPage(0); };
        }

        private ActionButton MakeButton(string text, int left, int width)
        {
            ActionButton button = new ActionButton { Text = text, Kind = ButtonKind.Secondary, Bounds = new Rectangle(left, 285, width, 36),
                Anchor = AnchorStyles.Bottom | AnchorStyles.Left, Enabled = false };
            Controls.Add(button);
            return button;
        }

        private async Task LoadPage(int position, bool refreshSummary = false)
        {
            if (request != null) return;
            if (!isCurrent()) { ShowInvalidSession(); return; }
            previous.Enabled = next.Enabled = reload.Enabled = false;
            status.ForeColor = Theme.Muted;
            status.Text = members ? "正在读取工作空间成员…" : "正在读取工作空间发票…";
            CancellationTokenSource pending = new CancellationTokenSource();
            request = pending;
            try {
                WorkspaceRecordPage page = await readPage(position, refreshSummary, pending.Token);
                if (IsDisposed || Disposing || pending.IsCancellationRequested) return;
                if (page == null || !isCurrent()) { ShowInvalidSession(); return; }
                offset = position;
                PresentPage(page);
            } catch (OperationCanceledException) { }
            catch (Exception error) {
                if (!(error is IOException || error is FormatException || error is UnauthorizedAccessException)) throw;
                if (!IsDisposed && !Disposing && !pending.IsCancellationRequested) {
                    records.Items.Clear();
                    status.Text = "暂时无法读取，请刷新后重试。";
                    status.ForeColor = Theme.Danger;
                    reload.Enabled = true;
                }
            } finally {
                if (ReferenceEquals(request, pending)) request = null;
                pending.Dispose();
            }
        }

        private void PresentPage(WorkspaceRecordPage page)
        {
            records.BeginUpdate();
            try {
                records.Items.Clear();
                if (page.State == CodexDetailState.Ready)
                    foreach (string[] row in page.Rows) records.Items.Add(new ListViewItem(row));
            } finally { records.EndUpdate(); }
            bool ready = page.State == CodexDetailState.Ready;
            previous.Enabled = ready && members && offset > 0;
            next.Enabled = ready && members && page.HasMore;
            reload.Enabled = true;
            status.ForeColor = ready ? Theme.Muted : Theme.Danger;
            switch (page.State) {
                case CodexDetailState.Ready:
                    if (page.Rows.Count == 0) status.Text = members ? "本页无成员。" : "当前工作空间无可显示的发票。";
                    else if (members) status.Text = "第 " + (offset / MemberPageSize + 1) + " 页" +
                        (page.Total.HasValue ? " · 共 " + page.Total.Value + " 名成员" : " · 本页 " + page.Rows.Count + " 名成员");
                    else status.Text = page.HasMore ? "显示最近发票。可在浏览器查看更早记录。" : "已读取发票 " + page.Rows.Count + " 张。";
                    break;
                case CodexDetailState.OwnerRequired: status.Text = "发票仅对已确认的工作空间所有者开放。"; break;
                case CodexDetailState.Denied: status.Text = "当前授权无法读取此详情。"; break;
                default: status.Text = "官方服务暂未返回详情，请刷新后重试。"; break;
            }
        }

        private void ShowInvalidSession()
        {
            records.Items.Clear();
            previous.Enabled = next.Enabled = reload.Enabled = browser.Enabled = false;
            status.ForeColor = Theme.Danger;
            status.Text = "当前授权已失效，请关闭此页并重新打开账号信息。";
        }

        private void OpenBrowser()
        {
            if (!isCurrent()) { ShowInvalidSession(); return; }
            string address = members ? "https://chatgpt.com/admin/members" : "https://chatgpt.com/admin/billing";
            try { Process.Start(new ProcessStartInfo(address) { UseShellExecute = true }); }
            catch (Exception error) {
                if (!(error is System.ComponentModel.Win32Exception || error is InvalidOperationException)) throw;
                status.ForeColor = Theme.Danger;
                status.Text = "无法打开官方页面，请在浏览器中登录 ChatGPT 后重试。";
            }
        }

        protected override void OnFormClosed(FormClosedEventArgs e)
        {
            if (request != null) request.Cancel();
            base.OnFormClosed(e);
        }
    }

    internal sealed class AccountPlanBadge : Control
    {
        public Color FillColor { get; private set; }
        private Color border, ink;

        public AccountPlanBadge()
        {
            SetStyle(ControlStyles.UserPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.AllPaintingInWmPaint |
                ControlStyles.SupportsTransparentBackColor | ControlStyles.ResizeRedraw, true);
            BackColor = Color.Transparent; TabStop = false; AccessibleRole = AccessibleRole.StaticText;
        }

        public void ShowPlan(string tier, bool fromLogin)
        {
            string label = String.IsNullOrEmpty(tier) ? "未提供" : tier + (fromLogin ? "（授权时）" : "");
            if (Text == label) return;
            switch (tier)
            {
                case "Business Premium":
                    FillColor = Color.FromArgb(229, 219, 241); ink = Color.FromArgb(84, 57, 118); border = Color.FromArgb(198, 179, 218); break;
                case "Business":
                    FillColor = Color.FromArgb(218, 235, 223); ink = Color.FromArgb(47, 87, 66); border = Color.FromArgb(168, 199, 177); break;
                case "Plus":
                    FillColor = Color.FromArgb(241, 231, 210); ink = Color.FromArgb(100, 74, 41); border = Color.FromArgb(213, 192, 154); break;
                default:
                    FillColor = Theme.Paper; ink = Theme.Muted; border = Theme.Line; break;
            }
            Text = label; AccessibleName = "套餐类型 · " + label;
            int contentWidth = TextRenderer.MeasureText(Text, Font, Size.Empty, TextFormatFlags.SingleLine | TextFormatFlags.NoPadding).Width;
            Width = Math.Min(Height * 6 + Height / 2, Math.Max(Height * 2, contentWidth + Height));
            Invalidate();
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
            using (GraphicsPath shape = Shapes.Round(new RectangleF(.5F, .5F, Width - 1, Height - 1), Height / 2F))
            using (SolidBrush fill = new SolidBrush(FillColor))
            using (Pen outline = new Pen(border))
            {
                e.Graphics.FillPath(fill, shape);
                e.Graphics.DrawPath(outline, shape);
            }
            Rectangle text = Rectangle.Inflate(ClientRectangle, -Height / 3, 0);
            TextRenderer.DrawText(e.Graphics, Text, Font, text, ink, TextFormatFlags.HorizontalCenter |
                TextFormatFlags.VerticalCenter | TextFormatFlags.EndEllipsis | TextFormatFlags.SingleLine | TextFormatFlags.NoPrefix);
        }
    }
}
