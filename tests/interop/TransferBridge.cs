using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using AccountSplit2FA;

// Synthetic interoperability fixture. Only use an empty, temporary working directory.
internal static class TransferBridge
{
    private const string Password = "跨端演示🔑-QA-2026";
    private const string Rfc = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
    private static readonly DateTime Expires = new DateTime(2099, 1, 1, 0, 0, 0, DateTimeKind.Utc);
    private static void Verify(bool ok, string reason) { if (!ok) throw new Exception(reason); }
    private static void Export()
    {
        HistoryStore store = new HistoryStore("source.bin");
        Category work = store.CreateCategory(true, "Ｗｏｒｋ");
        Category tag = store.CreateCategory(false, "常用"), extra = store.CreateCategory(false, "跨端🔑");
        store.CreateCategory(true, "不导出");
        using (var manual = AccountData.CreateAccountOnly("social@example.invalid", "")) store.Record(manual, false);
        using (var key = SmartParser.Parse(Rfc)) store.Record(key, true);
        using (var data = SmartParser.Parse("应用+qa@example.invalid|  QA|demo  |otpauth://totp/QA:inner?secret=" +
            Rfc + "&issuer=QA&algorithm=SHA256&digits=8&period=45", "|"))
        {
            var saved = store.Record(data, false, Expires);
            store.Rename(saved.Id, "跨端核对"); store.SetPinned(saved.Id, true);
            store.Classify(saved, new Placement(work, new[] {tag, extra}), new Category[0]);
        }
        store.Load();
        Verify(store.Entries[0].Name == "跨端核对" && store.Entries[1].CurrentCode(59) == "287082", "source snapshot");
        File.WriteAllBytes("windows-v2.avmx", HistoryTransfer.Encrypt(store.Entries, Password));
        File.WriteAllBytes("windows-v1.avmx", HistoryTransfer.Encrypt(store.Entries, Password, false));
        using (var value = SmartParser.Parse("otpauth://hotp/Counter?secret=" + Rfc + "&counter=1")) store.Record(value, true);
        File.WriteAllBytes("windows-hotp.avmx", HistoryTransfer.Encrypt(store.Entries, Password));
        var mixed = HistoryTransfer.Decrypt(File.ReadAllBytes("windows-hotp.avmx"), Password);
        Verify(mixed.Single(e => e.OtpKind == OtpKind.Hotp).Counter == 1, "Windows mixed HOTP counter");
        Console.WriteLine("PASS: Windows produced AVMX0001, AVMX0002 and a mixed HOTP fixture.");
    }
    private static void Import()
    {
        var target = new HistoryStore("destination.bin");
        var existing = target.CreateCategory(true, "WORK");
        var local = target.CreateCategory(false, "常用");
        byte[] data = File.ReadAllBytes("android-v2.avmx");
        var rows = HistoryTransfer.Decrypt(data, Password);
        Verify(Encoding.ASCII.GetString(data, 0, 8) == "AVMX0002" && rows.Count == 4, "new Android file");
        Verify(rows[0].ExpiresAtUtc == Expires && rows[0].Pinned && rows[0].Password == "  QA|demo  " &&
            rows[0].Digits == 8 && rows[0].Period == 45 && rows[0].Algorithm == "SHA256", "credentials and settings");
        Verify(rows[1].CurrentCode(59) == "287082" && rows[2].Password == "" && !rows[2].HasOtp, "secret and manual kinds");
        Verify(rows[3].Name == "来自安卓" && rows[3].CurrentCode(59) == "94287082", "new Android OTP");
        Verify(target.Import(rows) == 4 && target.Import(rows) == 0, "atomic import and duplicate skip");
        target.Load();
        var links = target.Entries.First().Placement;
        Verify(links.GroupId == existing.Id && links.Tags[0].Same(local) && links.Tags[1].Name == "跨端🔑", "local category identity and color");
        Verify(target.Categories.Items.Count == 5 && target.Entries[3].Placement.GroupName == "个人" &&
            target.Entries[3].Placement.Tags.Single().Name == "测试", "merge Android additions and omit unreferenced categories");
        var legacy = HistoryTransfer.Decrypt(File.ReadAllBytes("android-v1.avmx"), Password);
        Verify(legacy.Count == 4 && legacy.All(e => e.Placement.IsEmpty), "Android legacy compatibility");
        data[40] ^= 1;
        bool rejected = false;
        try { HistoryTransfer.Decrypt(data, Password); } catch (FormatException) { rejected = true; }
        Verify(rejected, "modified Android file");
        Console.WriteLine("PASS: Windows read Android v1/v2, retained local category IDs and colors, and rejected tampering.");
    }
    public static int Main(string[] args)
    {
        try { if (args[0] == "out") Export(); else Import(); return 0; }
        catch (Exception e) { Console.Error.WriteLine(e.Message); return 1; }
    }
}
