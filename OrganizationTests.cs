using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using AccountSplit2FA;

internal static partial class HistoryTests
{
    private static readonly Category[] NoAdditions = new Category[0];

    private static void Reject<T>(Action operation, string reason) where T : Exception
    {
        bool failed = false;
        try { operation(); } catch (T) { failed = true; }
        Check(failed, reason);
    }

    private static void OrganizationChecks(string folder)
    {
        for (int version = 1; version <= 4; version++)
        {
            string file = Path.Combine(folder, "organization-legacy-" + version + ".bin");
            Guid id = Guid.NewGuid();
            LegacyFile(file, id, version);
            byte[] before = File.ReadAllBytes(file);
            HistoryStore legacy = new HistoryStore(file); legacy.Load();
            Check(legacy.Find(id).Placement.IsEmpty && legacy.Categories.Items.Count == 0, "read legacy ungrouped v" + version);
            Check(before.SequenceEqual(File.ReadAllBytes(file)), "opening an unexpired legacy file never rewrites v" + version);
            legacy.CreateCategory(true, "空组");
            legacy.Load();
            Check(legacy.Categories.Groups.Single().Name == "空组" && legacy.Find(id).Placement.IsEmpty &&
                legacy.Find(id).Name == (version >= 3 ? "旧版名称" : ""), "first explicit edit keeps legacy identity and empty group v" + version);
        }
        Catalog limits = new Catalog();
        foreach (string bad in new[] { "", " ", "全\0部", "未分组", "全部", "　全部　", new string('测', 17), "\ud800", "a\u2028b" })
            Reject<FormatException>(() => limits.Create(true, bad), "reject invalid group name");
        foreach (string bad in new[] { "无标签", "\n测试", "a\u2029b", new string('a', 13), "😀😀😀😀😀😀a" })
            Reject<FormatException>(() => limits.Create(false, bad), "reject invalid tag name");
        Category full = limits.Create(true, "  Ｄｅｖ  ");
        Check(full.Name == "Ｄｅｖ", "store trimmed display name without normalizing its appearance");
        Reject<FormatException>(() => limits.Create(true, "dev"), "case and NFKC deduplication");
        limits.Create(false, "dev");
        while (limits.Groups.Count() < 8) limits.Create(true, "组" + limits.Groups.Count());
        while (limits.Tags.Count() < 20) limits.Create(false, "标签" + limits.Tags.Count());
        Reject<FormatException>(() => limits.Create(true, "超额"), "group limit");
        Reject<FormatException>(() => limits.Create(false, "超额"), "tag limit");
        Category t = limits.Tags.First();
        Reject<FormatException>(() => new Placement(full, new[] { t, t }), "duplicate link");
        Reject<FormatException>(() => new Placement(t, NoAdditions), "tag cannot serve as group");
        Reject<FormatException>(() => new Placement(null, new[] { full }), "group cannot serve as tag");
        Reject<FormatException>(() => new Placement(null, limits.Tags.Take(6)), "record tag limit");
        Check(new Placement(full, limits.Tags.Take(5)).Tags.Count == 5, "five tags accepted");
        Check(limits.Items.Count == 28, "invalid categories never mutate catalog");
        QueryChecks(folder);
        CategoryTransactionChecks(folder);
        CapacityChecks(folder);
        CategoryTransferChecks(folder);
    }

    private static void QueryChecks(string folder)
    {
        DateTime now = new DateTime(2034, 2, 1, 12, 0, 0, DateTimeKind.Utc);
        HistoryStore s = new HistoryStore(Path.Combine(folder, "organization-query.bin"), () => now);
        Category work = s.CreateCategory(true, "工作"), dev = s.CreateCategory(false, "开发"), frequent = s.CreateCategory(false, "常用");
        HistoryEntry a, b, c;
        using (AccountData data = AccountParser.Parse("desk@example.com|private-marker|otpauth://totp/Cloud:any?issuer=Cloud&secret=" + Secret, "|"))
            a = s.Record(data, false, now.AddDays(7));
        s.Rename(a.Id, "研发工作台");
        s.SetPinned(a.Id, true);
        a = s.Classify(a, new Placement(work, new[] { dev, frequent }), NoAdditions);
        using (AccountData data = AccountData.CreateAccountOnly("other@example.com", "private-marker"))
            b = s.Record(data, false, now.AddDays(7).AddTicks(1));
        b = s.Classify(b, new Placement(null, new[] { dev }), NoAdditions);
        using (AccountData data = SmartParser.Parse(Secret)) c = s.Record(data, true);
        var f = new AccountFilter();
        Check(f.Select(s.Entries, now).Select(e => e.Id).SequenceEqual(new[] {a.Id, c.Id, b.Id}), "stable pinned-first ordering");
        f.Query = "　研發　";
        Check(f.Select(s.Entries, now).Count == 0, "no fuzzy matching");
        f.Query = "  ＤＥＳＫ　工作台 \t cLOUd  工作 开发 ";
        Check(f.Select(s.Entries, now).Single().Id == a.Id, "NFKC AND search across independent allowed fields");
        f.GroupId = Guid.Empty;
        Check(f.Select(s.Entries, now).Count == 0 && f.Select(s.Entries, now, true).Single().Id == a.Id, "widen scope without resetting query");
        f.GroupId = null;
        foreach (string forbidden in new[] { "private-marker", Secret, "otpauth://", "issuer=", c.DisplayName.Split(' ').Last(), a.CurrentCode(123000) })
        {
            f.Query = forbidden;
            Check(f.Select(s.Entries, now).Count == 0, "credentials, code, URI and key fingerprint excluded");
        }
        f.Query = ""; f.Toggle(dev.Id); f.Toggle(frequent.Id);
        Check(f.Select(s.Entries, now).Count == 2 && f.Count == 1, "tag OR and filter count");
        f.MatchAll = true;
        Check(f.Select(s.Entries, now).Single().Id == a.Id, "tag AND");
        AccountFilter draft = f.Copy(); draft.ResetFilters(); draft.Untagged = true;
        Check(draft.Select(s.Entries, now).Single().Id == c.Id && f.Tags.Count == 2, "independent untagged draft");
        draft.Toggle(dev.Id);
        Check(!draft.Untagged && draft.Select(s.Entries, now).Count == 2, "tag and untagged exclusive");
        f.Due = DueFilter.Soon; f.Otp = OtpFilter.Configured; f.Pinned = true;
        Check(f.Count == 4 && f.Select(s.Entries, now).Single().Id == a.Id, "four dimensions including exactly 168 hours");
        Check(f.Select(s.Entries, now.AddTicks(-1)).Count == 0, "one tick beyond seven days excluded");
        Check(f.Select(s.Entries, now.AddDays(7)).Count == 0, "pinned expired excluded at exact instant");
        f.ResetFilters(); f.Due = DueFilter.Soon;
        Check(f.Select(s.Entries, now.AddTicks(1)).Count == 2, "time crossing boundary changes results");
        f.Due = DueFilter.Timed; f.Otp = OtpFilter.Missing;
        Check(f.Select(s.Entries, now).Single().Id == b.Id, "timed with missing OTP");
        f.ResetFilters(); f.Due = DueFilter.Forever;
        Check(f.Select(s.Entries, now).Single().Id == c.Id, "permanent only");
        Reject<InvalidOperationException>(() => s.ForExport(new[] { a }, f), "hidden record not exportable");
        Check(s.ForExport(new[] { c }, f).Single().Id == c.Id, "exact selection export");
        Reject<InvalidOperationException>(() => s.ForExport(new[] { c, c }, f), "reject repeated export selection");
        HistoryEntry oldSelection = c;
        now = now.AddTicks(1);
        using (AccountData data = SmartParser.Parse(Secret)) c = s.Record(data, true);
        Reject<InvalidOperationException>(() => s.ForExport(new[] { oldSelection }, f), "re-recognition invalidates export");
        now = now.AddTicks(-1);
        s.ReplaceOtp(c, "JBSWY3DPEHPK3PXP");
        Reject<InvalidOperationException>(() => s.ForExport(new[] { c }, f), "changed credentials invalidate export");
        now = now.AddDays(7);
        Reject<InvalidOperationException>(() => s.Classify(a, Placement.Empty, NoAdditions), "expired draft cannot resurrect account");
        Check(s.Find(a.Id) == null, "expiry cleanup persists before failed edit");
        s.Load(); Check(s.Categories.Groups.Single().Id == work.Id, "expiry retains empty catalog groups");
    }

    private static void CategoryTransactionChecks(string folder)
    {
        string file = Path.Combine(folder, "organization-transactions.bin");
        HistoryStore a = new HistoryStore(file), b = new HistoryStore(file);
        Category work = a.CreateCategory(true, "工作");
        Category tag = a.CreateCategory(false, "开发");
        SmartRecord(a, "otpauth://hotp/qa@example.com?secret=" + Secret + "&counter=3");
        HistoryEntry original = a.Entries.Single();
        b.Load(); b.Rename(original.Id, "并发改名"); b.AdvanceCounter(original); b.SetPinned(original.Id, true);
        DateTime expires = DateTime.UtcNow.AddDays(9);
        b.SetExpiration(original.Id, expires);
        Placement desired = new Placement(work, new[] { tag });
        HistoryEntry edited = a.Classify(original, desired, NoAdditions);
        Check(edited.Id == original.Id && edited.RecognizedAtUtc == original.RecognizedAtUtc && edited.Name == "并发改名"
                && edited.Pinned && edited.ExpiresAtUtc == expires && edited.Counter == 4, "classification preserves concurrent HOTP, rename, pin and expiry");
        b.Load(); Check(b.Find(original.Id).Placement.Same(desired), "placement persists in encrypted file");
        byte[] before = File.ReadAllBytes(file);
        Reject<InvalidOperationException>(() => b.Classify(original, Placement.Empty, NoAdditions), "stale placement rejected");
        Reject<InvalidOperationException>(() => b.ChangeCategory(work, null, new[] {Guid.NewGuid()}), "same count different IDs rejected");
        Check(before.SequenceEqual(File.ReadAllBytes(file)), "stale operations never write");
        b.ChangeCategory(work, "团队", null);
        Reject<InvalidOperationException>(() => a.ChangeCategory(work, "旧窗口", null), "stale category name rejected");
        a.Load(); HistoryEntry latest = a.Find(original.Id);
        Check(latest.Placement.GroupId == work.Id && latest.Placement.GroupName == "团队", "rename follows stable ID");
        AccountFilter f = new AccountFilter { GroupId = work.Id }; f.Toggle(tag.Id);
        b.ChangeCategory(tag, null, new[] {original.Id}); f.Prune(b.Categories);
        Check(f.Tags.Count == 0 && f.GroupId == work.Id && b.Find(original.Id).Placement.Tags.Count == 0, "tag delete detaches, prunes only matching filter");
        b.ChangeCategory(latest.Placement.Group, null, new[] {original.Id}); f.Prune(b.Categories);
        Check(f.GroupId == null && b.Find(original.Id).Placement.IsEmpty && b.Find(original.Id).Counter == 4, "group delete unassigns without deleting data");
        Catalog draft = b.Categories; Category temp = draft.Create(false, "草稿");
        b.Delete(original.Id);
        Reject<InvalidOperationException>(() => b.Classify(edited, new Placement(null, new[] {temp}), new[] {temp}), "deleted record cannot commit new tag");
        b.Load(); Check(b.Categories.Items.Count == 0, "cancelled draft has no remnants");
        Record(a, "one@example.com", "Fixture");
        HistoryEntry current = a.Entries.Single();
        a.Classify(current, new Placement(null, new[] {temp}), new[] {temp});
        Record(a, "one@example.com", "Fixture");
        Check(a.Entries.Single().Id == current.Id && a.Entries.Single().Placement.Has(temp.Id), "duplicate keeps classification");
        Record(a, "one@example.com", "Different");
        Check(a.Entries.Count == 2 && a.Entries.First().Placement.IsEmpty, "same address does not merge different credentials");
        HistoryEntry otpChanged = a.ReplaceOtp(a.Find(current.Id), "JBSWY3DPEHPK3PXP");
        Check(otpChanged.Placement.Has(temp.Id), "OTP replacement preserves labels");
        a.Clear(); a.Load(); Check(a.Categories.Items.Count == 0 && a.Entries.Count == 0, "explicit clear removes categories");
    }

    private static void CapacityChecks(string folder)
    {
        string file = Path.Combine(folder, "organized-full.bin");
        HistoryStore a = new HistoryStore(file), b = new HistoryStore(file);
        Category group = a.CreateCategory(true, "最早记录");
        using (AccountData oldest = AccountData.CreateAccountOnly("first@example.com", ""))
            a.SaveConfirmed(oldest, false, null, group, null);
        for (int n = 1; n < 10; n++) Record(a, "capacity" + n, "fixture");
        HistoryEntry victim = a.Entries.Last();
        byte[] before = File.ReadAllBytes(file);
        using (AccountData newValue = AccountData.CreateAccountOnly("new@example.com", ""))
        {
            Reject<ReplacementRequired>(() => a.Record(newValue, false), "no silent removal");
            Check(before.SequenceEqual(File.ReadAllBytes(file)) && victim.Placement.GroupId == group.Id, "cancel keeps hidden victim");
            b.SetPinned(victim.Id, true);
            Reject<ReplacementRequired>(() => a.SaveConfirmed(newValue, false, null, group, victim), "stale confirmation cannot remove a different account");
            a.Load(); HistoryEntry next = a.Entries.Last();
            HistoryEntry saved = a.SaveConfirmed(newValue, false, null, group, next);
            Check(a.Find(victim.Id).Pinned && a.Find(next.Id) == null && a.Find(saved.Id).Placement.GroupId == group.Id && a.Entries.Count == 10,
                    "confirmed exact removal, initial group and pinned retention");
            HistoryEntry duplicate = a.SaveConfirmed(newValue, false, null, null, null);
            Check(duplicate.Id == saved.Id && duplicate.Placement.GroupId == group.Id, "duplicate at capacity requires no replacement");
        }
        foreach (HistoryEntry e in a.Entries.ToArray()) a.SetPinned(e.Id, true);
        using (AccountData value = AccountData.CreateAccountOnly("overflow@example.com", ""))
            Reject<InvalidOperationException>(() => a.SaveConfirmed(value, false, null, null, a.Entries.Last()), "cannot confirm away fully pinned set");
    }

    private static void CategoryTransferChecks(string folder)
    {
        HistoryStore origin = new HistoryStore(Path.Combine(folder, "organized-transfer.bin"));
        Category group = origin.CreateCategory(true, "Ｗｏｒｋ");
        origin.CreateCategory(true, "空组不导出");
        Category dev = origin.CreateCategory(false, "开发");
        Category common = origin.CreateCategory(false, "常用");
        Record(origin, "bridge@example.com", "Fixture");
        HistoryEntry entry = origin.Classify(origin.Entries.Single(), new Placement(group, new[] {dev, common}), NoAdditions);
        const string password = "Fixture-🔑-transit";
        byte[] bytes = HistoryTransfer.Encrypt(origin.Entries, password);
        Check(Encoding.ASCII.GetString(bytes, 0, 8) == "AVMX0002", "categorized export version");
        List<HistoryEntry> imported = HistoryTransfer.Decrypt(bytes, password);
        Check(imported.Single().Placement.Same(entry.Placement), "v2 round trip preserves placement");
        byte[] corrupted = (byte[])bytes.Clone(); corrupted[7] = (byte)'1';
        Reject<FormatException>(() => HistoryTransfer.Decrypt(corrupted, password), "v2 header protected by MAC");
        corrupted = (byte[])bytes.Clone(); corrupted[corrupted.Length - 1] ^= 1;
        Reject<FormatException>(() => HistoryTransfer.Decrypt(corrupted, password), "v2 MAC corruption rejected");
        byte[] legacy = HistoryTransfer.Encrypt(origin.Entries, password, false);
        Check(Encoding.ASCII.GetString(legacy, 0, 8) == "AVMX0001" &&
            HistoryTransfer.Decrypt(legacy, password).Single().Placement.IsEmpty, "explicit compatibility export omits labels");
        HistoryStore target = new HistoryStore(Path.Combine(folder, "organized-target.bin"));
        Category local = target.CreateCategory(true, "work");
        target.CreateCategory(false, "备用");
        Category localTag = target.CreateCategory(false, "开发");
        Check(target.Import(imported) == 1, "organized import");
        target.Load();
        Placement links = target.Entries.Single().Placement;
        Check(links.GroupId == local.Id && links.Tags[0].Same(localTag) && links.Tags[1].Id != common.Id && target.Categories.Items.Count == 4,
              "match by normalized name, retain local IDs and colors, omit unrelated categories");
        target.Classify(target.Entries.Single(), Placement.Empty, NoAdditions);
        Check(target.Import(imported) == 0 && target.Entries.Single().Placement.IsEmpty, "duplicate import retains complete local classification");
        HistoryStore full = new HistoryStore(Path.Combine(folder, "organized-metadata-overflow.bin"));
        for (int i = 0; i < 20; i++) full.CreateCategory(false, "本地" + i);
        byte[] unchanged = File.ReadAllBytes(full.FilePath);
        Reject<FormatException>(() => full.Import(imported), "metadata overflow rejects import");
        full.Load();
        Check(full.Entries.Count == 0 && full.Categories.Groups.Count() == 0 && File.ReadAllBytes(full.FilePath).SequenceEqual(unchanged),
              "metadata overflow leaves no partial category or record");
        byte[] entropy = Encoding.UTF8.GetBytes("AccountVerificationManager.History.v1");
        byte[] plain = ProtectedData.Unprotect(File.ReadAllBytes(origin.FilePath), entropy, DataProtectionScope.CurrentUser);
        plain[plain.Length - 1] = 255;
        byte[] damaged = ProtectedData.Protect(plain, entropy, DataProtectionScope.CurrentUser);
        Array.Clear(plain, 0, plain.Length);
        File.WriteAllBytes(origin.FilePath, damaged);
        Reject<FormatException>(() => origin.Load(), "bad category reference rejected");
        Reject<FormatException>(() => origin.CreateCategory(true, "阻止覆盖"), "corrupt history blocks catalog mutation");
        Check(damaged.SequenceEqual(File.ReadAllBytes(origin.FilePath)), "failed load preserves corrupt bytes");
    }
}
