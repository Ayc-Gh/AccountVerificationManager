using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Windows.Forms;
using AccountSplit2FA;

internal static partial class UiChecks
{
    private static IEnumerable<Control> DescendantsOf(Control parent)
    {
        foreach (Control child in parent.Controls)
        {
            yield return child;
            foreach (Control nested in DescendantsOf(child)) yield return nested;
        }
    }

    private static void PressControl(Control c)
    {
        Check(c != null && c.Visible && c.Enabled, "visible enabled control " + (c == null ? "(missing)" : c.Text));
        InvokeUiCallback(() => typeof(Control).GetMethod("OnClick", BindingFlags.Instance | BindingFlags.NonPublic)
            .Invoke(c, new object[] { EventArgs.Empty }));
        Application.DoEvents();
    }

    private static void PressCaption(Control parent, string text)
    {
        Control target = DescendantsOf(parent).FirstOrDefault(c => c.Visible && c is ActionButton &&
            (c.Text == text || c.Text == "✓  " + text || c.AccessibleName == text));
        if (target == null) throw new Exception("Missing UI action " + text + " on " + parent.GetType().Name);
        PressControl(target);
    }
    private static void EnterCategoryName(Form owner, string trigger, string name)
    {
        InspectOwnedDialog<CategoryNameDialog>(owner, () => PressCaption(owner, trigger), dialog => {
            Field<TextBox>(dialog, "nameField").Text = name;
            Call(dialog, "SaveName");
            Check(dialog.DialogResult == DialogResult.OK, "new category form accepted valid name");
        });
    }

    private static void CheckOrganizationUi(string checks, string folder)
    {
        string path = Path.Combine(folder, "organization-ui.bin");
        HistoryStore store = new HistoryStore(path);
        Category work = store.CreateCategory(true, "工作"), other = store.CreateCategory(true, "个人");
        Category dev = store.CreateCategory(false, "开发"), frequent = store.CreateCategory(false, "常用"), admin = store.CreateCategory(false, "管理");
        HistoryEntry desk, mail, otherEntry;
        using (AccountData d = AccountParser.Parse("desk@example.com|PrivateMarker|otpauth://totp/Cloud:desk?issuer=Cloud&secret=" + Secret, "|"))
            desk = store.Record(d, false, DateTime.UtcNow.AddDays(4));
        store.Rename(desk.Id, "研发工作台"); store.SetPinned(desk.Id, true);
        store.Classify(desk, new Placement(work, new[] {dev, frequent, admin}), new Category[0]);
        using (AccountData d = AccountData.CreateAccountOnly("personal@example.com", "")) mail = store.Record(d, false);
        store.Rename(mail.Id, "个人邮箱");
        store.Classify(mail, new Placement(other, new[] {frequent}), new Category[0]);
        using (AccountData d = AccountParser.Parse("service@example.com----private----" + Secret))
            otherEntry = store.Record(d, true, DateTime.UtcNow.AddHours(5));
        store.Rename(otherEntry.Id, "代码托管");
        store.Classify(otherEntry, new Placement(work, new[] { dev }), new Category[0]);
        using (AccountData d = AccountData.CreateAccountOnly("ungrouped@example.com", "demo")) store.Record(d, false);
        using (MainForm form = new MainForm(path, value => {}))
        {
            ShowOffscreen(form);
            form.ClientSize = new Size(860, 660); Call(form, "ToggleHistory"); Layout(form);
            TextBox search = Field<TextBox>(form, "searchBox");
            FlowLayoutPanel list = Field<FlowLayoutPanel>(form, "historyList");
            FlowLayoutPanel groups = Field<FlowLayoutPanel>(form, "groupStrip");
            FlowLayoutPanel conditions = Field<FlowLayoutPanel>(form, "conditions");
            Func<AccountFilter> active = () => Field<AccountFilter>(form, "filter");
            Func<Guid[]> ids = () => list.Controls.Cast<Control>().Where(c => c.Tag is Guid).Select(c => (Guid)c.Tag).ToArray();
            Action<Keys> key = k => typeof(Control).GetMethod("OnKeyDown", BindingFlags.Instance | BindingFlags.NonPublic)
                .Invoke(form, new object[]{new KeyEventArgs(k)});
            Check(ids().Length == 4 && ids()[0] == desk.Id, "four rows, pinned first");
            Preview(form, checks, "windows-v1.11.0-organize.png");
            search.Text = "  ＤＥＳＫ 开发　工作台 cloud";
            Check(ids().Single() == desk.Id, "search terms across fields on screen");
            key(Keys.Control | Keys.K); Check(search.SelectionLength == search.TextLength && search.ContainsFocus, "Ctrl+K selects query");
            search.Text = "PrivateMarker"; Check(ids().Length == 0, "no password matching");
            Click(form, "clearQuery"); Check(ids().Length == 4, "clear text restores rows");
            PressCaption(groups, "工作  2"); search.Text = "个人邮箱";
            Check(ids().Length == 0, "narrow group empty state");
            Preview(form, checks, "windows-v1.11.0-no-matches.png");
            PressCaption(list, "在全部分组查找");
            Check(ids().Single() == mail.Id && search.Text == "个人邮箱", "all groups link preserves search");
            key(Keys.Escape);
            PressCaption(list, "按标签筛选 开发");
            Check(ids().Length == 2 && active().Tags.Single() == dev.Id, "click card tag filters both matching records");
            InspectOwnedDialog<FilterDialog>(form, () => Click(form, "filterButton"), dialog => {
                PressCaption(dialog, "常用"); PressCaption(dialog, "全部");
                PressCaption(dialog, "7 天内到期"); PressCaption(dialog, "已设置");
                Check(dialog.Draft.Select(store.Entries, DateTime.UtcNow).Single().Id == desk.Id, "filter preview AND with due and OTP");
                Check(active().Count == 1 && active().Tags.Count == 1, "filter preview isolated from page");
                Preview(dialog, checks, "windows-v1.11.0-filter.png");
                PressCaption(dialog, "重置筛选");
                Check(dialog.Draft.Count == 0 && active().Count == 1, "reset only edits draft");
                PressCaption(dialog, "取消");
            });
            Check(ids().Length == 2 && active().Tags.Single() == dev.Id, "cancel discards filter draft");
            InspectOwnedDialog<FilterDialog>(form, () => Click(form, "filterButton"), dialog => {
                PressCaption(dialog, "常用"); PressCaption(dialog, "全部"); PressCaption(dialog, "管理");
                PressCaption(dialog, "7 天内到期"); PressCaption(dialog, "已设置");
                DescendantsOf(dialog).OfType<CheckBox>().Single().Checked = true;
                PressCaption(dialog, "查看 1 个账号");
            });
            Check(ids().Single() == desk.Id && active().Count == 4 && active().Tags.Count == 3, "apply all dimensions");
            Check(conditions.Controls.Cast<Control>().Any(c => c.Text.Contains("3 个标签")), "three active tags collapse to summary");
            form.Width = form.MinimumSize.Width; Layout(form);
            Check(conditions.Controls.Cast<Control>().All(Fits), "all active filters reachable at minimum width");
            Check(groups.Controls.Cast<Control>().All(Fits), "group strip fits at minimum width");
            Preview(form, checks, "windows-v1.11.0-minimum.png");
            InspectOwnedDialog<TransferSelectionDialog>(form, () => Call(form, "ExportHistory"), dialog => {
                CheckedListBox records = Field<CheckedListBox>(dialog, "list");
                Check(records.Items.Count == 1 && records.CheckedItems.Count == 0, "export current results unchecked");
                PressCaption(dialog, "全选当前结果");
                Check(records.CheckedItems.Count == 1 && Field<CheckBox>(dialog, "legacy").Visible, "select visible only with legacy option");
                Preview(dialog, checks, "windows-v1.11.0-export.png");
                PressCaption(dialog, "取消");
            });
            PressCaption(groups, "工作  2"); search.Text = "研发"; key(Keys.Escape);
            Check(search.Text == "" && active().Count == 4 && active().GroupId == work.Id, "Escape clears query first");
            key(Keys.Escape); Check(active().Count == 0 && active().GroupId == work.Id && ids().Length == 2, "Escape then clears filters");
            InspectOwnedDialog<AddAccountDialog>(form, () => Call(form, "PromptAddAccount"), dialog => {
                Check(Field<ComboBox>(dialog, "groupBox").SelectedItem.ToString().Contains("工作"), "new account defaults to active group");
                Preview(dialog, checks, "windows-v1.11.0-add.png");
            });
            InspectOwnedDialog<PlacementDialog>(form, () => PressCaption(list, "编辑分组与标签 研发工作台"), dialog => {
                EnterCategoryName(dialog, "＋ 新建标签", "未保存标签");
                Preview(dialog, checks, "windows-v1.11.0-classify.png");
                PressCaption(dialog, "取消");
            });
            store.Load();
            Check(store.Categories.Tags.Count() == 3 && store.Find(desk.Id).Placement.GroupId == work.Id, "cancel category draft creates nothing");
            InspectOwnedDialog<PlacementDialog>(form, () => PressCaption(list, "编辑分组与标签 研发工作台"), dialog => {
                PressCaption(dialog, "个人"); EnterCategoryName(dialog, "＋ 新建标签", "临时");
                PressCaption(dialog, "保存分类");
            });
            store.Load();
            Check(!ids().Contains(desk.Id) && store.Find(desk.Id).Placement.GroupId == other.Id &&
                store.Find(desk.Id).Placement.Tags.Count == 4 && Field<Control>(form, "viewEdited").Visible, "move out of view offers reveal");
            Preview(form, checks, "windows-v1.11.0-undo.png");
            Click(form, "viewEdited");
            Check(ids().Contains(desk.Id) && !active().GroupId.HasValue && Field<Control>(form, "undoEdit").Visible, "reveal preserves undo");
            store.Rename(desk.Id, "刚改的名称");
            Click(form, "undoEdit"); store.Load();
            Check(store.Find(desk.Id).Name == "刚改的名称" && store.Find(desk.Id).Placement.GroupId == work.Id &&
                store.Find(desk.Id).Placement.Tags.Count == 3, "undo placement preserves concurrent name");
            InspectOwnedDialog<CatalogDialog>(form, () => Click(form, "categoriesButton"), dialog => {
                EnterCategoryName(dialog, "＋ 新建分组", "项目");
                EnterCategoryName(dialog, "重命名 项目", "项目归档");
                Preview(dialog, checks, "windows-v1.11.0-groups.png");
                PressCaption(dialog, "完成");
            });
            store.Load(); Check(store.Categories.Groups.Any(c => c.Name == "项目归档"), "manage and rename group");
            Category last = null;
            while (store.Categories.Groups.Count() < 8)
                last = store.CreateCategory(true, "长分组名称与可访问性验证" + store.Categories.Groups.Count());
            PollHistory(form); Layout(form);
            PressCaption(groups, "显示全部分组");
            ContextMenuStrip menu = Field<ContextMenuStrip>(form, "groupsMenu");
            Check(menu.Items.Count == 8, "overflow menu contains all groups");
            menu.Items[7].PerformClick(); Application.DoEvents(); Layout(form);
            Check(active().GroupId == last.Id && groups.Controls.Cast<Control>().All(Fits), "deferred overflow selection visible at minimum width");
            Check(groups.Controls.Cast<Control>().Any(c => c.AccessibleName.Contains(last.Name)), "full accessible name on long group");
            key(Keys.Escape); Check(!active().GroupId.HasValue && Field<bool>(form, "historyExpanded"), "Escape restores all groups");
            search.Text = "研发"; Call(form, "ToggleHistory"); Call(form, "ToggleHistory");
            Check(search.TextLength == 0 && !search.CanUndo && active().Count == 0, "history page forgets query and text undo");
            form.Close();
        }

        for (int i = store.Entries.Count; i < 10; i++)
            using (AccountData account = AccountData.CreateAccountOnly("ui" + i + "@example.com", "")) store.Record(account, false);
        byte[] original = File.ReadAllBytes(path); Guid lastId = store.Entries.Last().Id;
        using (MainForm form = new MainForm(path, value => {}))
        {
            ShowOffscreen(form); bool asked = false;
            form.ConfirmReplacement = victim => { asked = victim.Id == lastId; return false; };
            Field<TextBox>(form, "input").Text = "full@example.com----Demo----" + Secret;
            Call(form, "ParseInput");
            Check(asked && original.SequenceEqual(File.ReadAllBytes(path)), "full-history cancellation protected even for parse");
            form.ConfirmReplacement = victim => victim.Id == lastId;
            Call(form, "ParseInput"); store.Load();
            Check(store.Entries.Count == 10 && store.Find(lastId) == null && store.Entries.Any(e => e.Account == "full@example.com"),
                "accept replaces only named victim");
            form.Close();
        }
    }
}
