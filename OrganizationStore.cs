using System;
using System.Collections.Generic;
using System.Linq;

namespace AccountSplit2FA
{
    // Never display a confirmation while holding the history mutex. A retry must still
    // match the exact record the user confirmed, including its group and last use.
    internal sealed class ReplacementRequired : InvalidOperationException
    {
        internal readonly HistoryEntry Victim;
        internal ReplacementRequired(HistoryEntry victim) : base("已保存 10 条账号，需要先确认将替换的记录。")
        {
            Victim = victim;
        }
    }

    public sealed partial class HistoryStore
    {
        internal Category CreateCategory(bool group, string name)
        {
            Category created = null;
            Locked(delegate {
                List<HistoryEntry> next = ReadActive();
                Catalog updated = catalog.Copy();
                created = updated.Create(group, name);
                Write(next, updated);
            });
            return created;
        }

        // Passing null for the new name deletes just this category. The confirmation
        // covers a set of record IDs, not a count that could hide a concurrent move.
        internal void ChangeCategory(Category expected, string name, IEnumerable<Guid> confirmed)
        {
            Locked(delegate {
                List<HistoryEntry> next = ReadActive();
                Catalog updated = catalog.Copy();
                if (name == null) {
                    var affected = next.Where(e => e.Placement.Has(expected.Id)).Select(e => e.Id);
                    if (confirmed == null || !new HashSet<Guid>(confirmed).SetEquals(affected))
                        throw new InvalidOperationException("关联账号已变化，请重新确认删除。");
                }
                updated.Change(expected, name);
                Guid removing = name == null ? expected.Id : Guid.Empty;
                for (int i = 0; i < next.Count; i++)
                    next[i] = next[i].WithPlacement(next[i].Placement.Resolve(updated, removing));
                Write(next, updated);
                entries = next;
            });
        }

        internal HistoryEntry Classify(HistoryEntry expected, Placement selected, IEnumerable<Category> additions)
        {
            HistoryEntry result = null;
            Locked(delegate {
                List<HistoryEntry> next = ReadActive();
                int index = next.FindIndex(e => e.Id == expected.Id);
                if (index < 0) throw new InvalidOperationException("记录已删除或到期，请刷新后重试。");
                HistoryEntry latest = next[index];
                if (!latest.Placement.Same(expected.Placement))
                    throw new InvalidOperationException("此账号的分类已在其他窗口更改，请重新打开编辑。");
                Catalog updated = catalog.Copy();
                foreach (Category item in additions) updated.Add(item);
                Placement resolved = selected.Resolve(updated, Guid.Empty);
                if (!selected.Same(resolved)) throw new InvalidOperationException("所选分类已变更，请重新选择。");
                if (latest.IsExpired(clock())) throw new InvalidOperationException("此账号已到期。");
                next[index] = result = latest.WithPlacement(resolved);
                Write(next, updated);
                entries = next;
            });
            return result;
        }

        internal List<HistoryEntry> ForExport(IList<HistoryEntry> selected, AccountFilter filter)
        {
            List<HistoryEntry> result = new List<HistoryEntry>();
            Locked(delegate {
                List<HistoryEntry> visible = filter.Select(ReadActive(), clock());
                foreach (HistoryEntry expected in selected) {
                    HistoryEntry current = visible.Find(e => e.Id == expected.Id);
                    if (!expected.SameForExport(current) || result.Contains(current))
                        throw new InvalidOperationException("导出范围或记录已变更，请重新选择。");
                    result.Add(current);
                }
            });
            return result;
        }
    }
}
