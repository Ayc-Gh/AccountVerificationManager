using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;

namespace AccountSplit2FA
{
    // The catalog owns immutable items. A record refers to at most one group and five tags.
    internal sealed class Category
    {
        public const int GroupLimit = 8, TagLimit = 20, PerRecord = 5, Colors = 5;
        internal readonly Guid Id;
        internal readonly string Name;
        internal readonly int Color;
        internal bool IsGroup { get { return Color == -1; } }

        internal Category(Guid id, string name, int color)
        {
            if (id == Guid.Empty || color < -1 || color >= Colors) throw new FormatException("分类标识或颜色无效。");
            Id = id;
            Color = color;
            string trimmed = (name ?? "").Trim();
            int limit = IsGroup ? 16 : 12;
            if (trimmed.Length == 0 || trimmed.Length > limit || name.Any(c => Char.IsControl(c) || c == '\u2028' || c == '\u2029'))
                throw new FormatException((IsGroup ? "分组" : "标签") + "名称需为 1 至 " + limit + " 个字符，且不含控制字符。");
            string key = Key(trimmed);
            if (key.Length == 0 || (IsGroup ? key == "全部" || key == "未分组" : key == "无标签"))
                throw new FormatException("该名称用于系统分类，请换一个名称。");
            Name = trimmed;
        }

        internal static string Key(string value)
        {
            try { return (value ?? "").Normalize(NormalizationForm.FormKC).Trim().ToUpperInvariant(); }
            catch (ArgumentException) { throw new FormatException("文字包含无效字符。"); }
        }

        internal bool Same(Category other)
        {
            return other != null && Id == other.Id && Name == other.Name && Color == other.Color;
        }
    }

    internal sealed class Placement
    {
        internal static readonly Placement Empty = new Placement(null, new Category[0]);
        internal readonly Category Group;
        internal readonly IList<Category> Tags;
        internal string GroupName { get { return Group == null ? "未分组" : Group.Name; } }
        internal Guid GroupId { get { return Group == null ? Guid.Empty : Group.Id; } }
        internal bool Has(Guid id) { return GroupId == id || Tags.Any(t => t.Id == id); }
        internal bool IsEmpty { get { return Group == null && Tags.Count == 0; } }

        internal Placement(Category group, IEnumerable<Category> tags)
        {
            Group = group;
            Tags = new List<Category>(tags).AsReadOnly();
            if ((group != null && !group.IsGroup) || Tags.Count > Category.PerRecord ||
                Tags.Any(t => t == null || t.IsGroup) || Tags.Select(t => t.Id).Distinct().Count() != Tags.Count)
                throw new FormatException("每个账号可选一个分组和最多 5 个不同的标签。");
        }

        internal bool Same(Placement other)
        {
            return other != null && GroupId == other.GroupId && (Group == null || Group.Same(other.Group))
                && Tags.Count == other.Tags.Count && Tags.Zip(other.Tags, (a, b) => a.Same(b)).All(s => s);
        }

        internal Placement Resolve(Catalog catalog, Guid removing)
        {
            Category group = Group == null || Group.Id == removing ? null : catalog.Require(Group.Id, true);
            return new Placement(group, Tags.Where(t => t.Id != removing).Select(t => catalog.Require(t.Id, false)));
        }
    }

    internal sealed class Catalog
    {
        private readonly List<Category> items = new List<Category>();
        internal IList<Category> Items { get { return items.AsReadOnly(); } }
        internal IEnumerable<Category> Groups { get { return items.Where(x => x.IsGroup); } }
        internal IEnumerable<Category> Tags { get { return items.Where(x => !x.IsGroup); } }
        internal Catalog Copy() { Catalog result = new Catalog(); result.items.AddRange(items); return result; }
        internal bool Same(Catalog other)
        {
            return other != null && items.Count == other.items.Count && items.Zip(other.items, (a, b) => a.Same(b)).All(s => s);
        }
        internal Category Find(Guid id) { return items.Find(x => x.Id == id); }
        internal Category Require(Guid id, bool group)
        {
            Category item = Find(id);
            if (item == null || item.IsGroup != group) throw new FormatException("分类已变更或引用无效，请刷新后重试。");
            return item;
        }
        private Category Named(Category item)
        {
            string key = Category.Key(item.Name);
            return items.Find(x => x.IsGroup == item.IsGroup && Category.Key(x.Name) == key);
        }
        internal Category Create(bool group, string name)
        {
            Category item = new Category(Guid.NewGuid(), name, group ? -1 : Tags.Count() % Category.Colors);
            Add(item);
            return item;
        }
        internal void Add(Category item)
        {
            if (Find(item.Id) != null || Named(item) != null) throw new FormatException("分类标识或名称重复。");
            if (item.IsGroup ? Groups.Count() >= Category.GroupLimit : Tags.Count() >= Category.TagLimit)
                throw new FormatException(item.IsGroup ? "最多创建 8 个分组。" : "最多创建 20 个标签。");
            items.Add(item);
        }
        internal void Change(Category expected, string name)
        {
            Category item = Find(expected.Id);
            if (!expected.Same(item)) throw new InvalidOperationException("分类已变更，请刷新后重试。");
            int index = items.IndexOf(item);
            if (name == null) { items.RemoveAt(index); return; }
            Category updated = new Category(item.Id, name, item.Color);
            Category other = Named(updated);
            if (other != null && other.Id != item.Id) throw new FormatException("已有同名分类，请换一个名称。");
            items[index] = updated;
        }
        private Category Merge(Category incoming)
        {
            if (incoming == null) return null;
            Category existing = Named(incoming);
            if (existing != null) return existing;
            Category created = new Category(Guid.NewGuid(), incoming.Name, incoming.Color);
            Add(created);
            return created;
        }
        internal Placement Import(Placement p) { return new Placement(Merge(p.Group), p.Tags.Select(Merge)); }

        internal static Catalog Referenced(IEnumerable<HistoryEntry> entries)
        {
            Catalog result = new Catalog();
            foreach (HistoryEntry entry in entries) {
                Placement p = entry.Placement;
                if (p.Group != null && result.Find(p.Group.Id) == null) result.Add(p.Group);
                foreach (Category t in p.Tags) if (result.Find(t.Id) == null) result.Add(t);
                if (!p.Same(p.Resolve(result, Guid.Empty))) throw new FormatException("所选记录的分类状态不一致。");
            }
            return result;
        }
    }

    // Shared v5/AVMX0002 suffix. Counts, colors, UTF-8 byte lengths and one-based references
    // each occupy a single unsigned byte. Zero is reserved for an ungrouped record.
    internal static class CatalogCodec
    {
        private static readonly Encoding Utf8 = new UTF8Encoding(false, true);
        private static void Text(BinaryWriter output, string value)
        {
            byte[] bytes = Utf8.GetBytes(value);
            if (bytes.Length > 255) throw new FormatException("分类字段过长。");
            output.Write((byte)bytes.Length);
            output.Write(bytes);
        }
        private static string Text(BinaryReader input)
        {
            int length = input.ReadByte();
            byte[] bytes = input.ReadBytes(length);
            if (bytes.Length != length) throw new EndOfStreamException();
            return Utf8.GetString(bytes);
        }
        internal static void Write(BinaryWriter output, Catalog catalog, IList<HistoryEntry> entries)
        {
            IList<Category> items = catalog.Items;
            output.Write((byte)items.Count);
            foreach (Category item in items) {
                output.Write((byte)(item.IsGroup ? 255 : item.Color));
                Text(output, item.Id.ToString("D"));
                Text(output, item.Name);
            }
            foreach (HistoryEntry entry in entries) {
                Placement links = entry.Placement;
                Placement resolved = links.Resolve(catalog, Guid.Empty);
                if (!resolved.Same(links)) throw new FormatException("分类已变化，请重新选择。");
                output.Write((byte)(resolved.Group == null ? 0 : items.IndexOf(resolved.Group) + 1));
                output.Write((byte)resolved.Tags.Count);
                foreach (Category tag in resolved.Tags) output.Write((byte)(items.IndexOf(tag) + 1));
            }
        }
        private static Category Ref(IList<Category> items, int n)
        {
            if (n < 1 || n > items.Count) throw new FormatException("分类引用无效。");
            return items[n - 1];
        }
        internal static Catalog Read(BinaryReader input, IList<HistoryEntry> entries, bool transfer)
        {
            Catalog catalog = new Catalog();
            int count = input.ReadByte();
            if (count > Category.GroupLimit + Category.TagLimit) throw new FormatException("分类数量过多。");
            for (int i = 0; i < count; i++) {
                int color = input.ReadByte();
                Guid id;
                string raw = Text(input), name = Text(input);
                if (!Guid.TryParseExact(raw, "D", out id) || id.ToString("D") != raw || name != name.Trim())
                    throw new FormatException("分类字段无效。");
                catalog.Add(new Category(id, name, color == 255 ? -1 : color));
            }
            IList<Category> items = catalog.Items;
            for (int i = 0; i < entries.Count; i++) {
                int group = input.ReadByte(), n = input.ReadByte();
                if (n > Category.PerRecord) throw new FormatException("单条记录的标签过多。");
                List<Category> tags = new List<Category>();
                for (int k = 0; k < n; k++) tags.Add(Ref(items, input.ReadByte()));
                entries[i] = entries[i].WithPlacement(new Placement(group == 0 ? null : Ref(items, group), tags));
            }
            if (transfer && Catalog.Referenced(entries).Items.Count != count) throw new FormatException("文件含未引用的分类。");
            return catalog;
        }
    }

    internal enum DueFilter { All, Soon, Timed, Forever }
    internal enum OtpFilter { All, Configured, Missing }

    internal sealed class AccountFilter
    {
        internal Guid? GroupId; // null = all, Guid.Empty = ungrouped
        internal string Query = "";
        internal List<Guid> Tags = new List<Guid>();
        internal bool MatchAll, Untagged, Pinned;
        internal DueFilter Due;
        internal OtpFilter Otp;
        internal int Count { get { return (Tags.Count != 0 || Untagged ? 1 : 0) + (Due != 0 ? 1 : 0) + (Otp != 0 ? 1 : 0) + (Pinned ? 1 : 0); } }
        internal AccountFilter Copy()
        {
            AccountFilter result = (AccountFilter)MemberwiseClone();
            result.Tags = new List<Guid>(Tags);
            return result;
        }
        internal void Prune(Catalog catalog)
        {
            if (GroupId.HasValue && GroupId != Guid.Empty && catalog.Find(GroupId.Value) == null) GroupId = null;
            Tags.RemoveAll(id => catalog.Find(id) == null);
        }
        internal void ResetFilters()
        {
            Tags.Clear(); MatchAll = Untagged = Pinned = false; Due = DueFilter.All; Otp = OtpFilter.All;
        }
        internal void Toggle(Guid id)
        {
            Untagged = false;
            if (!Tags.Remove(id)) Tags.Add(id);
        }
        internal List<HistoryEntry> Select(IEnumerable<HistoryEntry> source, DateTime now, bool allGroups = false)
        {
            string[] terms;
            try { terms = Category.Key(Query).Split((char[])null, StringSplitOptions.RemoveEmptyEntries); }
            catch (FormatException) { return new List<HistoryEntry>(); }
            List<HistoryEntry> matches = new List<HistoryEntry>();
            foreach (HistoryEntry e in source) {
                Placement p = e.Placement;
                if (e.IsExpired(now) || (!allGroups && GroupId.HasValue && p.GroupId != GroupId.Value) ||
                    (Pinned && !e.Pinned) || (Otp == OtpFilter.Configured && !e.HasOtp) ||
                    (Otp == OtpFilter.Missing && e.HasOtp)) continue;
                if ((Due == DueFilter.Forever && e.ExpiresAtUtc.HasValue) ||
                    (Due == DueFilter.Timed && !e.ExpiresAtUtc.HasValue) ||
                    (Due == DueFilter.Soon && (!e.ExpiresAtUtc.HasValue || e.ExpiresAtUtc.Value - now > TimeSpan.FromDays(7)))) continue;
                if (Untagged ? p.Tags.Count != 0 : Tags.Count != 0 && !(MatchAll ? Tags.All(p.Has) : Tags.Any(p.Has))) continue;
                if (terms.Length != 0 && !Matches(terms, e.Name, e.Account, e.Issuer, p)) continue;
                matches.Add(e);
            }
            return matches.OrderByDescending(e => e.Pinned).ToList();
        }

        // Deliberately avoid DisplayName, which can include a fingerprint of the OTP key.
        private static bool Matches(string[] words, string name, string account, string issuer, Placement p)
        {
            var fields = new List<string>();
            foreach (string value in new[] { name, account, issuer, p.GroupName }.Concat(p.Tags.Select(t => t.Name))) {
                try { fields.Add(Category.Key(value)); }
                catch (FormatException) { /* An unnormalizable legacy field must not interrupt a search. */ }
            }
            return words.All(word => fields.Any(field => field.IndexOf(word, StringComparison.Ordinal) >= 0));
        }
    }
}
