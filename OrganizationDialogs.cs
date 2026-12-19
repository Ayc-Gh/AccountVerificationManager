using System;
using System.Collections.Generic;
using System.Drawing;
using System.Linq;
using System.Windows.Forms;

namespace AccountSplit2FA
{
    // Shared scrollable dialog body. Cancel and the primary action always remain in view.
    internal abstract class OrganizerDialog : Form
    {
        protected readonly FlowLayoutPanel Body;
        protected readonly ActionButton Apply, Cancel, Secondary;
        protected readonly Label Feedback;
        protected int D(int n) { return (int)Math.Round(n * DeviceDpi / 96.0); }
        protected int RowWidth { get { return Body.ClientSize.Width - SystemInformation.VerticalScrollBarWidth - D(5); } }

        protected OrganizerDialog(string caption, string primary, int height)
        {
            Text = caption; Font = Theme.Font(9.5F, FontStyle.Regular);
            AutoScaleMode = AutoScaleMode.None;
            ShowInTaskbar = false; FormBorderStyle = FormBorderStyle.FixedDialog;
            MaximizeBox = MinimizeBox = false; StartPosition = FormStartPosition.CenterParent;
            BackColor = Theme.Paper; ForeColor = Theme.Ink;
            ClientSize = new Size(D(492), Math.Min(D(height), Math.Max(D(345), Screen.FromPoint(Cursor.Position).WorkingArea.Height - D(70))));
            int w = ClientSize.Width, h = ClientSize.Height;
            Label title = TextLine(caption, true);
            title.Font = Theme.Font(14, FontStyle.Bold);
            title.Bounds = new Rectangle(D(22), D(10), w - D(44), D(42));
            Body = new FlowLayoutPanel { Bounds = new Rectangle(D(22), D(57), w - D(29), h - D(163)),
                FlowDirection = FlowDirection.TopDown, WrapContents = false, AutoScroll = true, BackColor = Theme.Paper };
            Feedback = TextLine("", false); Feedback.AutoEllipsis = false;
            Feedback.Bounds = new Rectangle(D(22), h - D(104), w - D(44), D(42));
            Apply = Action(primary, ButtonKind.Primary, 144, delegate { Accept(); });
            Apply.Bounds = new Rectangle(w - D(166), h - D(55), D(144), D(38));
            Cancel = Action("取消", ButtonKind.Secondary, 83, delegate { DialogResult = DialogResult.Cancel; Close(); });
            Cancel.Bounds = new Rectangle(w - D(258), h - D(55), D(83), D(38));
            Secondary = Action("", ButtonKind.Ghost, 115, delegate { Extra(); });
            Secondary.Bounds = new Rectangle(D(16), h - D(55), D(134), D(38));
            Secondary.Visible = false;
            Controls.AddRange(new Control[] { title, Body, Feedback, Secondary, Cancel, Apply });
        }
        protected Label TextLine(string text, bool bold)
        {
            return new Label { Text = text, UseMnemonic = false, AutoEllipsis = true,
                ForeColor = bold ? Theme.Ink : Theme.Muted, Font = Theme.Font(bold ? 10 : 9, bold ? FontStyle.Bold : FontStyle.Regular),
                TextAlign = ContentAlignment.MiddleLeft, Margin = Padding.Empty };
        }
        protected ActionButton Action(string text, ButtonKind kind, int width, Action click)
        {
            ActionButton button = new ActionButton { Text = text, AccessibleName = text, Kind = kind, Size = new Size(D(width), D(34)),
                Font = Theme.Font(9, FontStyle.Regular), Margin = new Padding(0, 0, D(6), D(6)) };
            button.Click += delegate { click(); };
            return button;
        }
        protected Label Line(string text, bool bold, int height)
        {
            var line = TextLine(text, bold);
            line.Size = new Size(RowWidth, D(height));
            Body.Controls.Add(line); return line;
        }
        protected void Choices(IEnumerable<ActionButton> options)
        {
            FlowLayoutPanel box = new FlowLayoutPanel { Width = RowWidth, Margin = Padding.Empty, WrapContents = true };
            int used = 0, lines = 1;
            foreach (ActionButton button in options) {
                int full = button.Width + button.Margin.Horizontal;
                if (used + full > box.Width) { lines++; used = 0; }
                used += full;
                box.Controls.Add(button);
            }
            box.Height = lines * (D(34) + D(6));
            Body.Controls.Add(box);
        }
        protected ActionButton Pick(string text, bool selected, Action press, int color = -1)
        {
            ActionButton b = Action((selected ? "✓  " : "") + text, selected ? ButtonKind.Primary : ButtonKind.Secondary, 82, press);
            b.TagColor = color; b.Chosen = selected;
            b.AccessibleName = text + (selected ? "，已选" : "");
            b.Width = Math.Min(RowWidth - D(8), Math.Max(D(64), TextRenderer.MeasureText(text, b.Font).Width + D(36)));
            return b;
        }
        protected void Message(string text, bool error)
        {
            Feedback.Text = text;
            Feedback.ForeColor = error ? Theme.Danger : Theme.Muted;
        }
        protected void Guard(Action operation)
        {
            try { operation(); }
            catch (Exception e) {
                if (!MainForm.HistoryFailure(e) && !(e is InvalidOperationException)) throw;
                Message(e is FormatException || e is InvalidOperationException ? e.Message : "无法读写历史，原文件已保留。", true);
            }
        }
        protected void Rebuild()
        {
            int scroll = -Body.AutoScrollPosition.Y;
            string previous = null;
            foreach (Control row in Body.Controls) foreach (Control c in row.Controls)
                if (c.Focused) previous = c.AccessibleName;
            Body.SuspendLayout();
            try {
                Body.AutoScrollPosition = Point.Empty;
                OrganizerStyle.DisposeChildren(Body);
                Build();
            } finally { Body.ResumeLayout(true); }
            Body.AutoScrollPosition = new Point(0, scroll);
            if (previous != null) foreach (Control row in Body.Controls) foreach (Control c in row.Controls)
                if (c.CanFocus && c.AccessibleName != null && c.AccessibleName.Replace("，已选", "") == previous.Replace("，已选", "")) {
                    c.Focus(); return;
                }
        }
        protected abstract void Build();
        protected virtual void Extra() { }
        protected virtual void Accept() { DialogResult = DialogResult.OK; Close(); }
        protected override bool ProcessDialogKey(Keys key)
        {
            if (key == Keys.Escape) { DialogResult = DialogResult.Cancel; Close(); return true; }
            return base.ProcessDialogKey(key);
        }
    }

    internal sealed class FilterDialog : OrganizerDialog
    {
        private readonly Catalog catalog;
        private readonly Func<IList<HistoryEntry>> records;
        internal readonly AccountFilter Draft;
        private readonly Timer refresh = new Timer { Interval = 1000 };
        internal FilterDialog(AccountFilter current, Catalog options, Func<IList<HistoryEntry>> records)
            : base("筛选账号", "查看结果", 550)
        {
            catalog = options; this.records = records; Draft = current.Copy();
            Secondary.Text = Secondary.AccessibleName = "重置筛选"; Secondary.Visible = true;
            Rebuild(); refresh.Tick += delegate { ShowCount(); }; refresh.Start();
        }
        private void ShowCount()
        {
            int count = Draft.Select(records(), DateTime.UtcNow).Count;
            Apply.Text = Apply.AccessibleName = "查看 " + count + " 个账号";
            Apply.Invalidate();
            Message(count > 0 ? "筛选仅改变当前列表，不会修改账号。" : "当前组合没有匹配项，可减少条件。", count == 0);
        }
        protected override void Extra() { Draft.ResetFilters(); Rebuild(); }
        protected override void Build()
        {
            string scope = !Draft.GroupId.HasValue ? "全部" : Draft.GroupId.Value == Guid.Empty ? "未分组" : catalog.Require(Draft.GroupId.Value, true).Name;
            Line("当前范围  " + scope + (String.IsNullOrWhiteSpace(Draft.Query) ? "" : "   ·   已输入关键词"), false, 28);
            Line("标签", true, 32);
            var tags = new List<ActionButton>();
            if (catalog.Tags.Any()) {
                Choices(new[] {
                    Pick("任一", !Draft.MatchAll, delegate { Draft.MatchAll = false; Rebuild(); }),
                    Pick("全部", Draft.MatchAll, delegate { Draft.MatchAll = true; Rebuild(); })
                });
            }
            foreach (Category tag in catalog.Tags) tags.Add(Pick(tag.Name, Draft.Tags.Contains(tag.Id),
                delegate { Draft.Toggle(tag.Id); Rebuild(); }, tag.Color));
            tags.Add(Pick("无标签", Draft.Untagged, delegate { Draft.Untagged = !Draft.Untagged; Draft.Tags.Clear(); Rebuild(); }));
            Choices(tags);
            Line("保存期限", true, 34);
            Choices(OrganizerStyle.Due.Select((s, i) => Pick(s, (int)Draft.Due == i, delegate { Draft.Due = (DueFilter)i; Rebuild(); })));
            Line("2FA 验证", true, 34);
            Choices(OrganizerStyle.Otp.Select((s, i) => Pick(s, (int)Draft.Otp == i, delegate { Draft.Otp = (OtpFilter)i; Rebuild(); })));
            CheckBox pin = new CheckBox { Text = "仅看置顶账号", Checked = Draft.Pinned, Size = new Size(RowWidth, D(36)), Margin = Padding.Empty };
            pin.CheckedChanged += delegate { Draft.Pinned = pin.Checked; ShowCount(); };
            Body.Controls.Add(pin);
            ShowCount();
        }
        protected override void Dispose(bool disposing) { if (disposing) refresh.Dispose(); base.Dispose(disposing); }
    }

    internal sealed class PlacementDialog : OrganizerDialog
    {
        private readonly HistoryStore store;
        private readonly HistoryEntry expected;
        private readonly AccountFilter filter;
        private readonly Catalog draft;
        private readonly List<Category> additions = new List<Category>();
        private readonly List<Category> tags;
        private Category group;
        private readonly Timer refresh = new Timer { Interval = 1000 };
        internal HistoryEntry Saved { get; private set; }

        internal PlacementDialog(HistoryStore store, HistoryEntry entry, AccountFilter filter)
            : base("编辑分组与标签", "保存分类", 489)
        {
            this.store = store; this.filter = filter; expected = entry;
            draft = store.Categories;
            group = entry.Placement.Group;
            tags = new List<Category>(entry.Placement.Tags);
            Rebuild(); refresh.Tick += delegate { ValidateDraft(); }; refresh.Start();
        }
        private void ValidateDraft()
        {
            HistoryEntry latest = store.Entries.FirstOrDefault(e => e.Id == expected.Id);
            Apply.Enabled = latest != null && !latest.IsExpired(DateTime.UtcNow) && latest.Placement.Same(expected.Placement);
            if (!Apply.Enabled) Message("账号已到期、删除或分类已变化，请重新打开编辑。", true);
        }
        private void Add(bool isGroup)
        {
            using (CategoryNameDialog dialog = new CategoryNameDialog(isGroup, null, name => {
                Category created = draft.Create(isGroup, name);
                additions.Add(created);
                if (isGroup) group = created; else tags.Add(created);
            })) {
                if (dialog.ShowDialog(this) == DialogResult.OK) Rebuild();
            }
        }
        protected override void Build()
        {
            Line(expected.DisplayName, true, 32);
            Line(expected.Name.Length == 0 ? "只修改本条账号的分类。" : expected.DefaultDisplayName, false, 24);
            Line("所属分组   ·   单选", true, 37);
            var folders = new List<ActionButton>();
            foreach (Category item in draft.Groups)
                folders.Add(Pick(item.Name, item.Same(group), delegate { group = item; Rebuild(); }));
            folders.Add(Pick("未分组", group == null, delegate { group = null; Rebuild(); }));
            if (draft.Groups.Count() < Category.GroupLimit) folders.Add(Action("＋ 新建分组", ButtonKind.Ghost, 106, delegate { Add(true); }));
            Choices(folders);
            Line("标签   ·   已选 " + tags.Count + " / 5", true, 37);
            var choices = new List<ActionButton>();
            foreach (Category tag in draft.Tags) {
                bool selected = tags.Exists(t => t.Id == tag.Id);
                ActionButton button = Pick(tag.Name, selected, delegate {
                    if (selected) tags.RemoveAll(t => t.Id == tag.Id); else tags.Add(tag);
                    Rebuild();
                }, tag.Color);
                button.Enabled = selected || tags.Count < Category.PerRecord; choices.Add(button);
            }
            if (draft.Tags.Count() < Category.TagLimit && tags.Count < Category.PerRecord)
                choices.Add(Action("＋ 新建标签", ButtonKind.Ghost, 106, delegate { Add(false); }));
            Choices(choices);
            HistoryEntry preview = expected.WithPlacement(new Placement(group, tags));
            bool hidden = filter.Select(new[] { preview }, DateTime.UtcNow).Count == 0;
            Message(hidden ? "保存后，此账号将移出当前结果。可查看或撤销。" : "本次新建的分类将在保存时一并写入。", hidden);
            ValidateDraft();
        }
        protected override void Accept()
        {
            Guard(delegate {
                Placement result = new Placement(group, tags);
                Saved = store.Classify(expected, result, additions.Where(c => result.Has(c.Id)));
                base.Accept();
            });
        }
        protected override void Dispose(bool disposing) { if (disposing) refresh.Dispose(); base.Dispose(disposing); }
    }

    internal sealed class CatalogDialog : OrganizerDialog
    {
        private readonly HistoryStore store;
        private bool groups = true;
        internal CatalogDialog(HistoryStore store) : base("管理分类", "完成", 502)
        {
            this.store = store;
            Cancel.Visible = false; Secondary.Visible = true;
            Rebuild();
        }
        protected override void Build()
        {
            Catalog catalog = store.Categories;
            Choices(new[] {
                Pick("分组  " + catalog.Groups.Count() + " / 8", groups, delegate { groups = true; Rebuild(); }),
                Pick("标签  " + catalog.Tags.Count() + " / 20", !groups, delegate { groups = false; Rebuild(); })
            });
            Secondary.Text = Secondary.AccessibleName = groups ? "＋ 新建分组" : "＋ 新建标签";
            Secondary.Enabled = groups ? catalog.Groups.Count() < Category.GroupLimit : catalog.Tags.Count() < Category.TagLimit;
            Secondary.Invalidate();
            var items = groups ? catalog.Groups : catalog.Tags;
            if (!items.Any()) Line(groups ? "还没有自定义分组，可新建「工作」或「个人」。" : "还没有标签，可新建「常用」或「开发」。", false, 64);
            foreach (Category item in items) {
                Category current = item;
                int count = store.Entries.Count(e => e.Placement.Has(current.Id));
                Panel row = new Panel { Size = new Size(RowWidth, D(49)), Margin = Padding.Empty };
                Label name = TextLine(item.Name, true); name.Bounds = new Rectangle(0, D(5), RowWidth - D(212), D(35));
                if (!groups) name.ForeColor = OrganizerStyle.Inks[item.Color];
                Label size = TextLine(count + " 个账号", false);
                size.Bounds = new Rectangle(RowWidth - D(205), D(5), D(72), D(35));
                ActionButton rename = Action("改名", ButtonKind.Secondary, 62, delegate { Rename(current); });
                rename.Location = new Point(RowWidth - D(130), D(5));
                ActionButton delete = Action("删除", ButtonKind.Danger, 60, delegate { Remove(current); });
                delete.Location = new Point(RowWidth - D(61), D(5));
                rename.AccessibleName = "重命名 " + item.Name; delete.AccessibleName = "删除 " + item.Name;
                row.Controls.AddRange(new Control[] { name, size, rename, delete });
                Body.Controls.Add(row);
            }
            Message(groups ? "删除分组后账号移到「未分组」，标签保留。" : "修改标签名称会同步更新所有关联账号。", false);
        }
        protected override void Extra() { Rename(null); }
        private void Rename(Category item)
        {
            using (CategoryNameDialog dialog = new CategoryNameDialog(groups, item, name => {
                if (item == null) store.CreateCategory(groups, name);
                else store.ChangeCategory(item, name, null);
            })) {
                if (dialog.ShowDialog(this) == DialogResult.OK) Rebuild();
            }
        }
        private void Remove(Category item)
        {
            Guard(delegate {
                store.Load();
                Guid[] ids = store.Entries.Where(e => e.Placement.Has(item.Id)).Select(e => e.Id).ToArray();
                string type = item.IsGroup ? "分组" : "标签";
                string impact = item.IsGroup ? "其中的 " + ids.Length + " 个账号将移到「未分组」，原有标签保留。" :
                    "将解除与 " + ids.Length + " 个账号的关联，其他标签保留。";
                if (MessageBox.Show(this, "确定删除" + type + "「" + item.Name + "」？\r\n\r\n" + impact + "账号本身不会被删除。",
                    "删除" + type, MessageBoxButtons.OKCancel, MessageBoxIcon.Warning, MessageBoxDefaultButton.Button2) != DialogResult.OK) return;
                store.ChangeCategory(item, null, ids); Rebuild();
            });
        }
    }

    internal sealed class CategoryNameDialog : Form
    {
        private readonly Action<string> commit;
        private readonly TextBox nameField;
        private readonly Label feedback;
        internal CategoryNameDialog(bool group, Category item, Action<string> commit)
        {
            this.commit = commit;
            string type = group ? "分组" : "标签";
            Text = (item == null ? "新建" : "重命名") + type;
            ClientSize = new Size(394, 194); Font = Theme.Font(10, FontStyle.Regular);
            AutoScaleDimensions = new SizeF(96, 96); AutoScaleMode = AutoScaleMode.Dpi;
            MaximizeBox = MinimizeBox = ShowInTaskbar = false; StartPosition = FormStartPosition.CenterParent;
            FormBorderStyle = FormBorderStyle.FixedDialog; BackColor = Theme.Paper;
            Label prompt = new Label { Text = type + "名称（最多 " + (group ? 16 : 12) + " 个字符）", ForeColor = Theme.Ink, Bounds = new Rectangle(20, 18, 352, 28) };
            nameField = new TextBox { Text = item == null ? "" : item.Name, AccessibleName = type + "名称",
                Bounds = new Rectangle(22, 50, 350, 32), MaxLength = 80, ForeColor = Theme.Ink, BorderStyle = BorderStyle.FixedSingle };
            feedback = new Label { Bounds = new Rectangle(20, 82, 352, 44), ForeColor = Theme.Danger, UseMnemonic = false };
            ActionButton save = new ActionButton { Text = item == null ? "新建" : "保存", Kind = ButtonKind.Primary, Bounds = new Rectangle(270, 134, 102, 37) };
            ActionButton cancel = new ActionButton { Text = "取消", Kind = ButtonKind.Secondary, Bounds = new Rectangle(164, 134, 95, 37) };
            save.Click += delegate { SaveName(); }; cancel.Click += delegate { DialogResult = DialogResult.Cancel; Close(); };
            Controls.AddRange(new Control[] { prompt, nameField, feedback, cancel, save });
            Shown += delegate { nameField.Focus(); nameField.SelectAll(); };
        }
        private void SaveName()
        {
            try { commit(nameField.Text); DialogResult = DialogResult.OK; Close(); }
            catch (Exception error) {
                if (!MainForm.HistoryFailure(error) && !(error is InvalidOperationException)) throw;
                feedback.Text = error is FormatException || error is InvalidOperationException ? error.Message : "保存失败，原文件已保留。";
            }
        }
        protected override bool ProcessDialogKey(Keys key)
        {
            if (key == Keys.Escape) { DialogResult = DialogResult.Cancel; Close(); return true; }
            if (key == Keys.Enter) { SaveName(); return true; }
            return base.ProcessDialogKey(key);
        }
    }
}
