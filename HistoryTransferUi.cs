using System;
using System.Collections.Generic;
using System.Drawing;
using System.Windows.Forms;

namespace AccountSplit2FA
{
    internal sealed class TransferSelectionDialog : Form
    {
        private readonly CheckedListBox list;
        private readonly List<HistoryEntry> entries;
        private readonly Label selectionStatus;
        public List<HistoryEntry> Selected { get; private set; }
        private readonly CheckBox legacy;
        internal bool IncludeCategories { get { return !legacy.Checked && Selected.Exists(e => !e.Placement.IsEmpty); } }
        public TransferSelectionDialog(string title, IList<HistoryEntry> source, bool exporting = false)
        {
            Text = title; Font = Theme.Font(10, FontStyle.Regular); ClientSize = new Size(528, 451); BackColor = Theme.Background;
            AutoScaleDimensions = new SizeF(96, 96); AutoScaleMode = AutoScaleMode.Dpi;
            StartPosition = FormStartPosition.CenterParent; MinimizeBox = MaximizeBox = false; FormBorderStyle = FormBorderStyle.FixedDialog;
            ShowInTaskbar = false;
            entries = new List<HistoryEntry>(); foreach (HistoryEntry e in source) if (!e.IsExpired(DateTime.UtcNow)) entries.Add(e);
            Controls.Add(new Label { Text = title, Bounds = new Rectangle(24, 18, 480, 33), Font = Theme.Font(16, FontStyle.Bold), ForeColor = Theme.Ink, UseMnemonic = false });
            Controls.Add(new Label { Text = "备份包含账号、密码、2FA 密钥、otpauth 链接及历史设置。\n导入时保留本机的重复记录，已到期的记录会跳过。", Bounds = new Rectangle(24, 56, 480, 51), ForeColor = Theme.Muted });
            Card records = new Card { Bounds = new Rectangle(24, 111, 480, exporting ? 209 : 250), Padding = new Padding(12, 10, 12, 10), FillColor = Theme.Paper, Radius = 12 };
            list = new CheckedListBox { CheckOnClick = true, Dock = DockStyle.Fill, BorderStyle = BorderStyle.None, HorizontalScrollbar = true,
                IntegralHeight = false, BackColor = Theme.Paper, ForeColor = Theme.Ink, AccessibleName = "可选历史记录" };
            foreach (HistoryEntry e in entries) list.Items.Add(e.DisplayName + " · " + e.Placement.GroupName + (e.Pinned ? " · 已置顶" : "") + (e.ExpiresAtUtc.HasValue ? " · " + e.ExpiresAtUtc.Value.ToLocalTime().ToString("MM-dd HH:mm") + " 到期" : " · 永久"), false);
            records.Controls.Add(list); Controls.Add(records);
            legacy = new CheckBox { Text = "兼容 1.10.x 旧版（省略分组和标签）", Bounds = new Rectangle(24, 327, 480, 32),
                ForeColor = Theme.Ink, BackColor = Theme.Background, Visible = exporting };
            Controls.Add(legacy);
            selectionStatus = new Label { Bounds = new Rectangle(24, 368, 480, 22), ForeColor = Theme.Muted };
            Controls.Add(selectionStatus);
            ShowCount(0);
            list.ItemCheck += delegate(object sender, ItemCheckEventArgs args) {
                int change = (args.NewValue == CheckState.Checked ? 1 : 0) - (args.CurrentValue == CheckState.Checked ? 1 : 0);
                ShowCount(list.CheckedItems.Count + change);
            };
            ActionButton all = new ActionButton { Text = exporting ? "全选当前结果" : "全选 / 取消", AccessibleName = exporting ? "全选当前结果或取消" : "全选或取消全选", Kind = ButtonKind.Secondary, Bounds = new Rectangle(24, 395, 130, 36) };
            all.Click += delegate { bool check = list.CheckedItems.Count != list.Items.Count; for (int i = 0; i < list.Items.Count; i++) list.SetItemChecked(i, check); if (exporting) all.Text = check ? "取消全选" : "全选当前结果"; };
            ActionButton cancel = new ActionButton { Text = "取消", AccessibleName = "取消", Kind = ButtonKind.Ghost, Bounds = new Rectangle(268, 395, 108, 36) };
            cancel.Click += delegate { Close(); };
            ActionButton ok = new ActionButton { Text = "继续", AccessibleName = "继续", Kind = ButtonKind.Primary, Bounds = new Rectangle(394, 395, 110, 36) };
            ok.Click += delegate {
                Selected = new List<HistoryEntry>();
                foreach (int i in list.CheckedIndices) {
                    if (entries[i].IsExpired(DateTime.UtcNow)) {
                        selectionStatus.Text = "所选记录已到期，请取消勾选后重试。";
                        selectionStatus.ForeColor = Theme.Danger;
                        return;
                    }
                    Selected.Add(entries[i]);
                }
                if (Selected.Count == 0) {
                    selectionStatus.Text = "请选择至少一条未到期记录。";
                    selectionStatus.ForeColor = Theme.Danger;
                    list.Focus();
                    return;
                }
                DialogResult = DialogResult.OK; Close();
            };
            Controls.AddRange(new Control[]{all, cancel, ok});
            Shown += delegate { list.Focus(); };
        }
        private void ShowCount(int selectedCount)
        {
            selectionStatus.ForeColor = Theme.Muted;
            selectionStatus.Text = "已选 " + selectedCount + " / " + entries.Count + " 条";
        }
        protected override bool ProcessDialogKey(Keys key) { if (key == Keys.Escape) { Close(); return true; } return base.ProcessDialogKey(key); }
    }
    internal sealed class TransferPasswordDialog : Form
    {
        private readonly TextBox password, confirmation;
        private readonly Label feedback;
        private readonly bool exporting;
        public string Password { get; private set; }
        public TransferPasswordDialog(bool exporting)
        {
            this.exporting = exporting; Text = exporting ? "设置导出文件密码" : "输入导入文件密码";
            ClientSize = new Size(464, exporting ? 325 : 244); BackColor = Theme.Background; Font = Theme.Font(10, FontStyle.Regular);
            AutoScaleDimensions = new SizeF(96, 96); AutoScaleMode = AutoScaleMode.Dpi;
            StartPosition = FormStartPosition.CenterParent; FormBorderStyle = FormBorderStyle.FixedDialog; MinimizeBox = MaximizeBox = false;
            ShowInTaskbar = false;
            Controls.Add(new Label { Text = Text, Bounds = new Rectangle(24, 17, 416, 31), Font = Theme.Font(16, FontStyle.Bold), ForeColor = Theme.Ink });
            Controls.Add(new Label { Text = exporting ? "请记住导出文件的密码，以备导入时使用。" : "请输入创建这份加密备份时使用的密码。",
                Bounds = new Rectangle(24, 53, 416, 26), ForeColor = Theme.Muted });
            password = PasswordField("文件密码", 86);
            if (exporting) confirmation = PasswordField("再次输入文件密码", 163);
            int footer = exporting ? 266 : 185;
            feedback = new Label { Bounds = new Rectangle(24, footer - 29, 416, 26), ForeColor = Theme.Danger, UseMnemonic = false };
            ActionButton cancel = new ActionButton { Text = "取消", AccessibleName = "取消", Kind = ButtonKind.Secondary, Bounds = new Rectangle(206, footer, 104, 36) };
            cancel.Click += delegate { Close(); };
            ActionButton ok = new ActionButton { Text = "继续", AccessibleName = "继续", Kind = ButtonKind.Primary, Bounds = new Rectangle(326, footer, 114, 36) };
            ok.Click += delegate { Save(); };
            Controls.AddRange(new Control[]{feedback, cancel, ok}); Shown += delegate { password.Focus(); };
        }
        private TextBox PasswordField(string name, int top)
        {
            Controls.Add(new Label { Text = name, Bounds = new Rectangle(24, top, 416, 22), ForeColor = Theme.Ink });
            InputFrame frame = new InputFrame { Bounds = new Rectangle(24, top + 24, 416, 42), FillColor = Theme.Paper, Padding = new Padding(12, 10, 12, 8) };
            TextBox field = new TextBox { UseSystemPasswordChar = true, MaxLength = 1024, Dock = DockStyle.Fill, BorderStyle = BorderStyle.None,
                AccessibleName = name, BackColor = Theme.Paper, ForeColor = Theme.Ink };
            field.TextChanged += delegate { if (feedback != null) feedback.Text = ""; };
            frame.Controls.Add(field); frame.Watch(field); Controls.Add(frame);
            return field;
        }
        private void Save() {
            if (password.TextLength == 0) { feedback.Text = "请输入文件密码。"; password.Focus(); return; }
            if (exporting && password.Text != confirmation.Text) { feedback.Text = "两次输入的文件密码不同。"; confirmation.Focus(); return; }
            Password = password.Text; password.Clear(); if (confirmation != null) confirmation.Clear(); DialogResult = DialogResult.OK; Close();
        }
        protected override bool ProcessDialogKey(Keys key) { if (key == Keys.Enter) { Save(); return true; } if (key == Keys.Escape) { Close(); return true; } return base.ProcessDialogKey(key); }
    }
}
