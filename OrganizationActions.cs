using System;
using System.Collections.Generic;
using System.Drawing;
using System.Linq;
using System.Windows.Forms;

namespace AccountSplit2FA
{
    public partial class MainForm
    {
        private Label RetentionBadge(HistoryEntry entry)
        {
            DateTime now = DateTime.UtcNow;
            bool soon = entry.ExpiresAtUtc.HasValue && (entry.ExpiresAtUtc.Value - now).TotalDays <= 7;
            string caption = "永久保留";
            if (entry.ExpiresAtUtc.HasValue) {
                TimeSpan left = entry.ExpiresAtUtc.Value - now;
                caption = left.TotalHours <= 1 ? "1 小时内到期" : left.TotalDays <= 1 ? "24 小时内到期" :
                    soon ? Math.Ceiling(left.TotalDays) + " 天内到期" : "有期限";
            }
            Label badge = Label(caption, 8, FontStyle.Regular, soon ? OrganizerStyle.Inks[3] : Theme.Muted);
            if (soon) badge.BackColor = OrganizerStyle.Fills[3];
            badge.TextAlign = ContentAlignment.MiddleCenter;
            return badge;
        }

        private Control PlacementRow(HistoryEntry entry)
        {
            Placement p = entry.Placement;
            TableLayoutPanel row = Table(4, 1); row.Dock = DockStyle.Fill;
            row.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 31));
            row.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 69));
            row.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, p.Tags.Count > 2 ? Px(38) : 0));
            row.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, Px(55)));
            ActionButton scope = Button(p.GroupName, ButtonKind.Ghost, Px(90));
            scope.Dock = DockStyle.Fill; scope.AlignLeft = true; scope.Font = Theme.Font(8.5f, FontStyle.Regular);
            scope.AccessibleName = "查看分组 " + p.GroupName;
            scope.Click += delegate { SelectScope(p.GroupId); };
            row.Controls.Add(scope, 0, 0);
            TableLayoutPanel labels = Table(2, 1); labels.Dock = DockStyle.Fill;
            labels.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, p.Tags.Count == 0 ? 100 : 50));
            labels.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, p.Tags.Count == 0 ? 0 : 50));
            if (p.Tags.Count == 0) {
                ActionButton add = Button("＋ 添加标签", ButtonKind.Ghost, 96);
                add.Font = Theme.Font(8, FontStyle.Regular); add.AlignLeft = true; add.Dock = DockStyle.Fill;
                add.Click += delegate { EditPlacement(entry.Id); };
                labels.Controls.Add(add, 0, 0);
            }
            int column = 0;
            foreach (Category tag in p.Tags.Take(2)) {
                bool on = filter.Tags.Contains(tag.Id);
                ActionButton label = Button((on ? "✓ " : "") + tag.Name, ButtonKind.Ghost, 72);
                label.TagColor = tag.Color; label.Chosen = on; label.Margin = new Padding(0, Px(1), Px(4), Px(1));
                label.Dock = DockStyle.Fill; label.Font = Theme.Font(8, FontStyle.Regular);
                label.AccessibleName = "按标签筛选 " + tag.Name + (on ? "，已选" : "");
                label.Click += delegate { filter.Toggle(tag.Id); RenderOrganization(); filterButton.Focus(); };
                labels.Controls.Add(label, column++, 0);
            }
            row.Controls.Add(labels, 1, 0);
            if (p.Tags.Count > 2) {
                ActionButton extra = Button("+" + (p.Tags.Count - 2), ButtonKind.Ghost, 35);
                extra.Dock = DockStyle.Fill; extra.AccessibleName = "查看其他标签 " + String.Join("、", p.Tags.Skip(2).Select(t => t.Name));
                extra.Click += delegate { EditPlacement(entry.Id); }; row.Controls.Add(extra, 2, 0);
            }
            ActionButton edit = Button("分类", ButtonKind.Ghost, 55);
            edit.Font = Theme.Font(8.5f, FontStyle.Bold); edit.Dock = DockStyle.Fill;
            edit.AccessibleName = "编辑分组与标签 " + entry.DisplayName;
            edit.Click += delegate { EditPlacement(entry.Id); };
            row.Controls.Add(edit, 3, 0);
            return row;
        }

        private HistoryEntry SaveWithCapacity(Form owner, AccountData item, bool auto, RetentionPeriod retention, Category group)
        {
            HistoryEntry confirmed = null;
            while (true) {
                try { return history.SaveConfirmed(item, auto, retention, group, confirmed); }
                catch (ReplacementRequired request) {
                    HistoryEntry victim = request.Victim;
                    string identity = victim.DisplayName;
                    if (identity.Length > 100) identity = identity.Substring(0, 100) + "…";
                    string text = "全部分组已存满 10 条。继续保存将移除以下未置顶账号及其本机登录记录。\r\n\r\n" +
                        "「" + victim.Placement.GroupName + "」  " + identity + "\r\n上次保存 " +
                        victim.RecognizedAtUtc.ToLocalTime().ToString("yyyy-MM-dd HH:mm:ss") + "\r\n\r\n确定替换并保存新账号？";
                    bool accepted = ConfirmReplacement != null ? ConfirmReplacement(victim) :
                        MessageBox.Show(owner, text, "确认替换一条账号", MessageBoxButtons.YesNo, MessageBoxIcon.Warning,
                            MessageBoxDefaultButton.Button2) == DialogResult.Yes;
                    if (!accepted) throw new InvalidOperationException("已取消保存，保留全部原有账号。");
                    confirmed = victim;
                }
            }
        }

        private void OpenFilter()
        {
            using (FilterDialog dialog = new FilterDialog(filter, displayedCatalog, delegate { return history.Entries; })) {
                if (dialog.ShowDialog(this) != DialogResult.OK) return;
                filter = dialog.Draft;
            }
            filter.Prune(history.Categories);
            RenderOrganization(); filterButton.Focus();
        }

        private void ManageCatalog()
        {
            ClearEditActions();
            try {
                history.Load();
                using (CatalogDialog dialog = new CatalogDialog(history)) dialog.ShowDialog(this);
                SynchronizeHistory(true);
            } catch (Exception error) {
                if (!HistoryFailure(error) && !(error is InvalidOperationException)) throw;
                TransferError(error);
            }
        }

        private void EditPlacement(Guid id)
        {
            try {
                HistoryEntry before = history.Find(id);
                if (before == null) { SynchronizeHistory(true); SetStatus("记录已到期或删除。", true); return; }
                using (PlacementDialog dialog = new PlacementDialog(history, before, filter.Copy())) {
                    if (dialog.ShowDialog(this) != DialogResult.OK) return;
                    SynchronizeHistory(true);
                    ShowEditActions(before.Placement, dialog.Saved);
                    SetStatus(viewEdited.Visible ? "分类已保存，当前条件下不可见。" : "已更新分组与标签。", false);
                }
            } catch (Exception error) {
                if (!HistoryFailure(error) && !(error is InvalidOperationException)) throw;
                TransferError(error);
            }
        }

        private void ShowEditActions(Placement before, HistoryEntry after)
        {
            editedBefore = before; editedAfter = after; editUntil = DateTime.UtcNow.AddSeconds(12);
            viewEdited.Visible = !VisibleEntries().Exists(e => e.Id == after.Id);
            undoEdit.Visible = before != null;
        }
        private void ClearEditActions()
        {
            editedBefore = null; editedAfter = null;
            undoEdit.Visible = viewEdited.Visible = false;
        }
        private void UndoPlacement()
        {
            if (editedBefore == null || editedAfter == null) return;
            try {
                history.Classify(editedAfter, editedBefore, new Category[0]);
                SynchronizeHistory(true);
                SetStatus("已撤销本次分类修改。", false);
            } catch (Exception error) {
                if (!HistoryFailure(error) && !(error is InvalidOperationException)) throw;
                SetStatus("记录或分类已变化，无法撤销。请重新检查。", true);
            } finally { ClearEditActions(); }
        }
        private void RevealEdited()
        {
            if (editedAfter == null) return;
            Guid id = editedAfter.Id;
            ClearView(true);
            foreach (Control c in historyList.Controls) if (Equals(c.Tag, id)) {
                historyList.ScrollControlIntoView(c);
                var card = c as Card;
                if (card != null) { card.BorderColor = Theme.Accent; card.Invalidate(); }
                c.SelectNextControl(null, true, true, true, true);
                break;
            }
            viewEdited.Visible = false;
        }
    }
}
