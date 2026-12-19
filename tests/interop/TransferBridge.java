import cn.local.accountmanager.core.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.io.IOException;
import java.time.Instant;
import java.util.*;

public final class TransferBridge {
    private static final String PASSWORD = "跨端演示🔑-QA-2026";
    private static void verify(boolean ok, String label) { if (!ok) throw new AssertionError(label); }
    private static void reject(byte[] file) throws Exception {
        try {
            HistoryTransfer.decrypt(file, PASSWORD);
            throw new AssertionError("Invalid or unsupported file was accepted");
        } catch (IOException expected) { /* entire backup rejected */ }
    }
    public static void main(String[] args) throws Exception {
        byte[] file = Files.readAllBytes(Path.of("windows-v2.avmx"));
        List<HistoryEntry> incoming = HistoryTransfer.decrypt(file, PASSWORD);
        verify("AVMX0002".equals(new String(file, 0, 8, StandardCharsets.US_ASCII)) && incoming.size() == 3, "Windows v2 file");
        HistoryEntry e = incoming.get(0);
        verify(e.name.equals("跨端核对") && e.account.equals("应用+qa@example.invalid") && e.password.equals("  QA|demo  "), "Unicode and whitespace");
        verify(e.pinned && e.expiresAt == Instant.parse("2099-01-01T00:00:00Z").toEpochMilli() && !e.automatic, "management");
        verify(e.otp.equals(new OtpParameters("SHA256", 8, 45)) && e.issuer.equals("QA"), "OTP settings");
        verify(incoming.get(1).currentCode(59).equals("287082") && !incoming.get(2).hasOtp(), "secret and manual kinds");
        Catalog local = new Catalog();
        Category work = local.create(true, "work");
        local.create(false, "不导出"); Category tag = local.create(false, "常用");
        List<HistoryEntry> rows = HistoryModel.importEntries(List.of(), incoming, System.currentTimeMillis(), local);
        Placement links = rows.get(0).placement;
        verify(work.equals(links.group()) && tag.equals(links.tags().get(0)) && "跨端🔑".equals(links.tags().get(1).name()), "local classification wins");
        verify(local.items().size() == 4 && HistoryModel.importEntries(rows, incoming, System.currentTimeMillis(), local).size() == 3, "scoped merge");
        List<HistoryEntry> legacy = HistoryTransfer.decrypt(Files.readAllBytes(Path.of("windows-v1.avmx")), PASSWORD);
        verify(legacy.size() == 3 && legacy.stream().allMatch(row -> row.placement.empty()), "Windows legacy compatibility");
        file[40] ^= 1; reject(file);
        reject(Files.readAllBytes(Path.of("windows-hotp.avmx")));
        System.out.println("PASS: Android core read Windows v1/v2 and rejected tampering and mixed HOTP backups.");
        try (AccountData data = SmartParser.parse("otpauth://totp/Example:new?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&digits=8&issuer=Example", null)) {
            rows.add(HistoryEntry.fromData(UUID.randomUUID().toString(), data, true, System.currentTimeMillis()).withName("来自安卓")
                    .withPlacement(new Placement(local.create(true, "个人"), List.of(local.create(false, "测试")))));
        }
        Files.write(Path.of("android-v2.avmx"), HistoryTransfer.encrypt(rows, PASSWORD));
        Files.write(Path.of("android-v1.avmx"), HistoryTransfer.encrypt(rows, PASSWORD, false));
    }
}
