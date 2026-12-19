using System;
using System.Collections.Generic;
using System.Drawing;
using System.Linq;
using System.IO;
using System.Runtime.InteropServices;
using System.Windows.Forms;

namespace AccountSplit2FA
{
    internal static class OrganizerStyle
    {
        internal static readonly Color[] Fills = {
            Color.FromArgb(221,239,227), Color.FromArgb(227,237,251), Color.FromArgb(238,232,251),
            Color.FromArgb(248,234,222), Color.FromArgb(252,229,235)
        };
        internal static readonly Color[] Inks = {
            Color.FromArgb(30,91,70), Color.FromArgb(35,83,150), Color.FromArgb(103,67,153),
            Color.FromArgb(135,68,19), Color.FromArgb(153,48,78)
        };
        internal static readonly string[] Due = { "不限", "7 天内到期", "有期限", "永久保留" };
        internal static readonly string[] Otp = { "不限", "已设置", "未设置" };
        internal static void DisposeChildren(Control owner)
        {
            while (owner.Controls.Count > 0) {
                Control child = owner.Controls[owner.Controls.Count - 1];
                owner.Controls.Remove(child);
                child.Dispose();
            }
        }
    }

    internal sealed class SearchField : TextBox
    {
        internal bool Composing { get; private set; }
        internal event Action Committed;
        [DllImport("user32.dll", CharSet = CharSet.Unicode)]
        private static extern IntPtr SendMessage(IntPtr hwnd, int message, IntPtr wParam, string text);

        protected override void OnHandleCreated(EventArgs e)
        {
            base.OnHandleCreated(e);
            SendMessage(Handle, 0x1501, new IntPtr(1), "搜索名称、账号、服务、分组或标签");
        }
        protected override void WndProc(ref Message m)
        {
            if (m.Msg == 0x10d) Composing = true; // WM_IME_STARTCOMPOSITION
            base.WndProc(ref m);
            if (m.Msg == 0x10e) {
                Composing = false;
                if (Committed != null) Committed();
            }
        }
    }

    public partial class MainForm
    {
        private TableLayoutPanel navigation, organizerLayout;
        private FlowLayoutPanel historyCommands, groupStrip, conditions;
        private ActionButton categoriesButton, filterButton, clearQuery, viewEdited, undoEdit;
        private SearchField searchBox;
        private DeferredContextMenu groupsMenu;
        private Catalog displayedCatalog = new Catalog();
        private AccountFilter filter = new AccountFilter();
        private DateTime previousViewTime, nextDueRefresh, editUntil;
        private bool updatingSearch, renderingHistory;
        private HistoryEntry editedAfter;
        private Placement editedBefore;
        internal Func<HistoryEntry, bool> ConfirmReplacement { get; set; }

        private int Px(int n) { return (int)Math.Round(n * DeviceDpi / 96.0); }

        private FlowLayoutPanel OrganizationCommands()
        {
            FlowLayoutPanel commands = new FlowLayoutPanel { Dock = DockStyle.Fill, Margin = new Padding(0),
                FlowDirection = FlowDirection.RightToLeft, WrapContents = false, BackColor = Color.Transparent };
            commands.Controls.Add(historyToggle);
            ActionButton import = Button("加密导入", ButtonKind.Secondary, 85);
            ActionButton export = Button("多选导出", ButtonKind.Secondary, 85);
            addAccount = Button("添加账号", ButtonKind.Primary, 90);
            categoriesButton = Button("管理分类", ButtonKind.Ghost, 84);
            import.Click += delegate { ImportHistory(); };
            export.Click += delegate { ExportHistory(); };
            addAccount.Click += delegate { PromptAddAccount(); };
            categoriesButton.Click += delegate { ManageCatalog(); };
            foreach (ActionButton b in new[] { export, import, addAccount, categoriesButton }) {
                b.Height = 34; b.Margin = new Padding(0, 8, 6, 0); b.Visible = false;
                commands.Controls.Add(b);
            }
            return commands;
        }

        private void ToggleCommands(bool visible)
        {
            navigation.SuspendLayout();
            navigation.ColumnStyles[2].Width = Px(visible ? 474 : 130);
            historyToggle.Width = Px(visible ? 96 : 128);
            foreach (Control button in historyCommands.Controls) if (button != historyToggle) button.Visible = visible;
            navigation.ResumeLayout(true);
        }

        private Card CreateHistoryCard()
        {
            Card card = new Card { Dock = DockStyle.Fill, Padding = new Padding(15, 10, 15, 7), Margin = Padding.Empty };
            organizerLayout = Table(1, 5); organizerLayout.Dock = DockStyle.Fill;
            foreach (int h in new[] { 42, 41, 0 }) organizerLayout.RowStyles.Add(new RowStyle(SizeType.Absolute, h));
            organizerLayout.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            organizerLayout.RowStyles.Add(new RowStyle(SizeType.Absolute, 35));
            card.Controls.Add(organizerLayout);

            TableLayoutPanel tools = Table(2, 1); tools.Dock = DockStyle.Fill;
            tools.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            tools.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 104));
            InputFrame frame = new InputFrame { Dock = DockStyle.Fill, FillColor = Theme.Surface, Padding = new Padding(12, 5, 6, 5), Margin = new Padding(0, 0, 10, 2) };
            TableLayoutPanel field = Table(3, 1); field.Dock = DockStyle.Fill;
            field.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            field.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 34));
            field.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 60));
            searchBox = new SearchField { AccessibleName = "搜索名称、账号、服务、分组或标签", MaxLength = 256,
                BorderStyle = BorderStyle.None, Font = Theme.Font(10, FontStyle.Regular), ForeColor = Theme.Ink,
                BackColor = frame.FillColor, Anchor = AnchorStyles.Left | AnchorStyles.Right, Margin = Padding.Empty };
            frame.Watch(searchBox);
            searchBox.TextChanged += delegate { if (!searchBox.Composing) SearchChanged(); };
            searchBox.Committed += SearchChanged;
            field.Controls.Add(searchBox, 0, 0);
            clearQuery = Button("×", ButtonKind.Ghost, 32);
            clearQuery.AccessibleName = "清空搜索内容"; clearQuery.Dock = DockStyle.Fill;
            clearQuery.Click += delegate { searchBox.Clear(); searchBox.Focus(); };
            field.Controls.Add(clearQuery, 1, 0);
            Label key = Label("Ctrl + K", 8, FontStyle.Regular, Theme.Muted);
            key.TextAlign = ContentAlignment.MiddleCenter;
            field.Controls.Add(key, 2, 0);
            frame.Controls.Add(field); tools.Controls.Add(frame, 0, 0);
            filterButton = Button("筛选", ButtonKind.Secondary, 99);
            filterButton.Margin = new Padding(0, 0, 0, 2); filterButton.Dock = DockStyle.Fill;
            filterButton.Click += delegate { OpenFilter(); };
            tools.Controls.Add(filterButton, 1, 0);
            organizerLayout.Controls.Add(tools, 0, 0);

            TableLayoutPanel scopes = Table(2, 1); scopes.Dock = DockStyle.Fill;
            scopes.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            scopes.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 100));
            groupStrip = Strip("按分组查看账号");
            scopes.Controls.Add(groupStrip, 0, 0);
            historyCount = Label("", 8.5F, FontStyle.Regular, Theme.Muted);
            historyCount.TextAlign = ContentAlignment.MiddleRight;
            scopes.Controls.Add(historyCount, 1, 0);
            organizerLayout.Controls.Add(scopes, 0, 1);
            conditions = Strip("已应用的搜索和筛选条件");
            conditions.WrapContents = true;
            organizerLayout.Controls.Add(conditions, 0, 2);
            historyList = new FlowLayoutPanel { Dock = DockStyle.Fill, AutoScroll = true, WrapContents = true,
                FlowDirection = FlowDirection.LeftToRight, BackColor = Theme.Paper, Margin = Padding.Empty };
            historyList.SizeChanged += delegate { ResizeHistoryItems(); };
            organizerLayout.Controls.Add(historyList, 0, 3);

            TableLayoutPanel footer = Table(4, 1); footer.Dock = DockStyle.Fill;
            footer.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            foreach (int w in new[] { 65, 65, 142 }) footer.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, w));
            historyStatus = Label("名称与记录在本机加密保存", 8.5F, FontStyle.Regular, Theme.Muted);
            historyStatus.AutoEllipsis = true;
            footer.Controls.Add(historyStatus, 0, 0);
            viewEdited = Button("查看", ButtonKind.Secondary, 60);
            undoEdit = Button("撤销", ButtonKind.Ghost, 60);
            undoEdit.Click += delegate { UndoPlacement(); };
            viewEdited.Click += delegate { RevealEdited(); };
            viewEdited.Dock = undoEdit.Dock = DockStyle.Fill;
            viewEdited.Visible = undoEdit.Visible = false;
            footer.Controls.Add(viewEdited, 1, 0); footer.Controls.Add(undoEdit, 2, 0);
            clearHistory = Button("清空全部账号", ButtonKind.Danger, 138);
            clearHistory.Dock = DockStyle.Fill;
            clearHistory.Click += delegate {
                if (MessageBox.Show(this, "确定清空全部分组中的账号、分组和标签？当前搜索和筛选范围不限制清空操作。已打开的记录也会清除。",
                    "清空所有已保存记录", MessageBoxButtons.YesNo, MessageBoxIcon.Warning, MessageBoxDefaultButton.Button2) != DialogResult.Yes) return;
                try {
                    history.Clear(); if (selectedRecord != null) InvalidateSavedResult();
                    ClearEditActions(); ClearView(true); RefreshHistory(); SetStatus("全部账号和分类已清空。", false);
                }
                catch (Exception error) { if (!HistoryFailure(error)) throw; SetStatus("无法清空历史记录，请检查文件是否可写。", true); }
            };
            footer.Controls.Add(clearHistory, 3, 0);
            organizerLayout.Controls.Add(footer, 0, 4);
            return card;
        }

        private static FlowLayoutPanel Strip(string label)
        {
            return new FlowLayoutPanel { AccessibleName = label, Dock = DockStyle.Fill, WrapContents = false,
                BackColor = Color.Transparent, Margin = Padding.Empty };
        }

        private void SearchChanged()
        {
            if (updatingSearch || historyList == null || searchBox.IsDisposed) return;
            filter.Query = searchBox.Text;
            RenderOrganization();
        }
        private void EscapeHistory()
        {
            if (searchBox.TextLength > 0) { searchBox.Clear(); searchBox.Focus(); }
            else if (filter.Count > 0) { filter.ResetFilters(); RenderOrganization(); }
            else if (filter.GroupId.HasValue) SelectScope(null);
            else SetHistoryPage(false);
        }
        private void ClearView(bool allGroups)
        {
            filter = new AccountFilter { GroupId = allGroups ? null : filter.GroupId };
            updatingSearch = true;
            try { searchBox.Clear(); searchBox.ClearUndo(); }
            finally { updatingSearch = false; }
            RenderOrganization();
        }
        private List<HistoryEntry> VisibleEntries()
        {
            return filter.Select(history.Entries, DateTime.UtcNow);
        }

        private void RenderOrganization()
        {
            if (renderingHistory || historyList == null || IsDisposed || Disposing) return;
            renderingHistory = true;
            historyList.SuspendLayout(); organizerLayout.SuspendLayout();
            try {
                previousViewTime = DateTime.UtcNow;
                nextDueRefresh = DateTime.MaxValue;
                foreach (HistoryEntry entry in history.Entries) if (entry.ExpiresAtUtc.HasValue) {
                    DateTime at = entry.ExpiresAtUtc.Value;
                    if (at > previousViewTime && at - previousViewTime > TimeSpan.FromDays(7))
                        at = at.AddDays(-7);
                    else if (at - previousViewTime > TimeSpan.FromDays(1))
                        at = at.AddDays(1 - Math.Ceiling((at - previousViewTime).TotalDays));
                    else if (at - previousViewTime > TimeSpan.FromHours(1))
                        at = at.AddHours(-1);
                    if (at > previousViewTime && at < nextDueRefresh) nextDueRefresh = at;
                }
                List<HistoryEntry> rows = VisibleEntries();
                historyCount.Text = "已存 " + history.Entries.Count + " / 10";
                clearHistory.Enabled = history.Entries.Count > 0 || File.Exists(history.FilePath);
                clearQuery.Visible = searchBox.TextLength > 0;
                filterButton.Text = filter.Count == 0 ? "筛选" : "筛选  ·  " + filter.Count;
                filterButton.Kind = filter.Count == 0 ? ButtonKind.Secondary : ButtonKind.Copy;
                filterButton.Invalidate();
                UpdateScopes();
                UpdateConditions(rows.Count);
                historyList.AutoScrollPosition = Point.Empty;
                OrganizerStyle.DisposeChildren(historyList);
                if (rows.Count == 0) historyList.Controls.Add(EmptyResults());
                foreach (HistoryEntry entry in rows) historyList.Controls.Add(CreateHistoryItem(entry));
                ResizeHistoryItems();
            } finally {
                organizerLayout.ResumeLayout(true);
                historyList.ResumeLayout(true);
                renderingHistory = false;
            }
        }

        private void ResizeHistoryItems()
        {
            if (historyList == null || historyList.IsDisposed) return;
            int gap = Px(8);
            int available = Math.Max(Px(170), historyList.ClientSize.Width - SystemInformation.VerticalScrollBarWidth - 2);
            int columns = available >= Px(640) ? 2 : 1;
            for (int i = 0; i < historyList.Controls.Count; i++) {
                Control item = historyList.Controls[i];
                bool empty = !(item.Tag is Guid);
                item.Width = empty ? available : (available - (columns - 1) * gap) / columns;
                item.Margin = new Padding(0, 0, !empty && columns == 2 && i % 2 == 0 ? gap : 0, gap);
            }
            if (conditions != null && conditions.Controls.Count > 0) {
                int width = Math.Max(Px(600), organizerLayout.ClientSize.Width);
                int n = 1, used = 0;
                foreach (Control c in conditions.Controls) {
                    int size = c.Width + c.Margin.Horizontal;
                    if (used + size > width) { used = 0; n++; }
                    used += size;
                }
                int desired = Px(34) * n;
                if (organizerLayout.RowStyles[2].Height != desired) organizerLayout.RowStyles[2].Height = desired;
            }
        }

        private void SelectScope(Guid? id)
        {
            filter.GroupId = id;
            RenderOrganization();
            foreach (Control c in groupStrip.Controls) if (Equals(c.Tag, id)) { c.Focus(); break; }
        }
        private ActionButton Chip(string name, int minWidth, int maxWidth, bool selected, Action press)
        {
            ActionButton chip = Button(name, selected ? ButtonKind.Primary : ButtonKind.Ghost, 80);
            chip.Font = Theme.Font(9, selected ? FontStyle.Bold : FontStyle.Regular);
            chip.AccessibleName = name + (selected ? "，已选" : "");
            chip.Width = Math.Min(Px(maxWidth), Math.Max(Px(minWidth), TextRenderer.MeasureText(name, chip.Font).Width + Px(15)));
            chip.Height = Px(30); chip.Margin = new Padding(0, Px(3), Px(5), Px(1));
            chip.Click += delegate { press(); };
            return chip;
        }
        private void UpdateScopes()
        {
            groupStrip.SuspendLayout(); OrganizerStyle.DisposeChildren(groupStrip);
            List<Category> items = displayedCatalog.Groups.ToList();
            bool compact = items.Count > 3 || items.Sum(g => g.Name.Length) > 12;
            AddScope(null, "全部");
            foreach (Category g in items) {
                if (compact && g.Id != filter.GroupId && groupStrip.Controls.Count >= (filter.GroupId.HasValue ? 2 : 3)) continue;
                AddScope(g.Id, g.Name);
            }
            AddScope(Guid.Empty, "未分组");
            if (compact) {
                ActionButton more = null;
                more = Chip("更多 ▾", 65, 86, false, delegate {
                    groupsMenu.ResetActions();
                    foreach (Category group in displayedCatalog.Groups) {
                        Category item = group;
                        groupsMenu.AddAction(item.Name.Replace("&", "&&") + "  (" + CountIn(item.Id) + ")", delegate { SelectScope(item.Id); });
                    }
                    groupsMenu.Show(more, new Point(0, more.Height));
                });
                more.AccessibleName = "显示全部分组";
                groupStrip.Controls.Add(more);
            }
            groupStrip.ResumeLayout(true);
        }
        private int CountIn(Guid? id) { return history.Entries.Count(e => !id.HasValue || e.Placement.GroupId == id.Value); }
        private void AddScope(Guid? id, string name)
        {
            int count = CountIn(id);
            ActionButton tab = Chip(name + "  " + count, 69, 126, filter.GroupId == id, delegate { SelectScope(id); });
            tab.Tag = id;
            groupStrip.Controls.Add(tab);
        }
        private void UpdateConditions(int count)
        {
            conditions.SuspendLayout(); OrganizerStyle.DisposeChildren(conditions);
            if (filter.Count == 0 && String.IsNullOrWhiteSpace(filter.Query)) {
                organizerLayout.RowStyles[2].Height = 0;
                conditions.ResumeLayout(); return;
            }
            Label hits = Label("找到 " + count + " 条", 9, FontStyle.Bold, Theme.Navy);
            hits.Dock = DockStyle.None; hits.Size = new Size(Px(82), Px(32)); conditions.Controls.Add(hits);
            if (filter.Tags.Count >= 3) {
                conditions.Controls.Add(Chip((filter.MatchAll ? "全部" : "任一") + " · " + filter.Tags.Count + " 个标签 ▾", 96, 148, false, OpenFilter));
            } else {
                if (filter.Tags.Count == 2) conditions.Controls.Add(Chip(filter.MatchAll ? "包含全部" : "包含任一", 72, 90, false, OpenFilter));
                foreach (Guid id in filter.Tags.ToArray()) {
                    Category tag = displayedCatalog.Find(id);
                    if (tag != null) AddCondition(tag.Name, delegate { filter.Toggle(tag.Id); });
                }
            }
            if (filter.Untagged) AddCondition("无标签", delegate { filter.Untagged = false; });
            if (filter.Due != 0) AddCondition(OrganizerStyle.Due[(int)filter.Due], delegate { filter.Due = 0; });
            if (filter.Otp != 0) AddCondition(filter.Otp == OtpFilter.Configured ? "已设 2FA" : "未设 2FA", delegate { filter.Otp = 0; });
            if (filter.Pinned) AddCondition("仅置顶", delegate { filter.Pinned = false; });
            conditions.Controls.Add(Chip("清除条件", 72, 90, false, delegate { ClearView(false); searchBox.Focus(); }));
            conditions.ResumeLayout(true);
        }
        private void AddCondition(string text, Action remove)
        {
            var b = Chip(text + "  ×", 65, 168, false, delegate { remove(); RenderOrganization(); filterButton.Focus(); });
            b.Kind = ButtonKind.Copy; b.AccessibleName = "移除筛选 " + text;
            conditions.Controls.Add(b);
        }
        private Control EmptyResults()
        {
            bool empty = history.Entries.Count == 0;
            bool emptyGroup = !empty && filter.GroupId.HasValue && CountIn(filter.GroupId) == 0 && filter.Count == 0 && String.IsNullOrWhiteSpace(filter.Query);
            int other = filter.GroupId.HasValue ? filter.Select(history.Entries, DateTime.UtcNow, true).Count : 0;
            TableLayoutPanel box = Table(1, 3); box.Height = Px(154); box.Padding = new Padding(0, Px(25), 0, 0);
            box.RowStyles.Add(new RowStyle(SizeType.Absolute, Px(36)));
            box.RowStyles.Add(new RowStyle(SizeType.Absolute, Px(35)));
            box.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            Label title = Label(empty ? "暂无已保存记录" : emptyGroup ? "这个分组还没有账号" : "没有符合条件的账号", 12, FontStyle.Bold, Theme.Ink);
            Label detail = Label(empty ? "可以添加账号，或从解析页识别并保存 2FA。" :
                emptyGroup ? "可以添加账号，或在已有账号的「分类」中调整分组。" : other > 0 ?
                "其他分组中有 " + other + " 条符合当前条件。" : "试试缩短关键词，或移除部分筛选条件。", 9, FontStyle.Regular, Theme.Muted);
            title.TextAlign = detail.TextAlign = ContentAlignment.MiddleCenter;
            box.Controls.Add(title, 0, 0); box.Controls.Add(detail, 0, 1);
            FlowLayoutPanel actions = Strip("空结果操作"); actions.AutoSize = true; actions.Dock = DockStyle.None; actions.Anchor = AnchorStyles.Top;
            if (empty || emptyGroup) actions.Controls.Add(Chip("添加账号", 112, 140, true, PromptAddAccount));
            if (other > 0 || emptyGroup) actions.Controls.Add(Chip("在全部分组查找", 140, 168, true, delegate { SelectScope(null); }));
            if (!empty && !emptyGroup) actions.Controls.Add(Chip("清除条件", 104, 120, false, delegate { ClearView(false); }));
            box.Controls.Add(actions, 0, 2); return box;
        }
    }
}
