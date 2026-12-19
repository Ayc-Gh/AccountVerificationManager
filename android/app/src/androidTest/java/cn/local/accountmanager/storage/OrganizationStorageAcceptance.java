package cn.local.accountmanager.storage;

import android.content.Context;
import android.util.AtomicFile;
import cn.local.accountmanager.core.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.util.*;
import javax.crypto.SecretKey;

/** Exercises the device's Keystore without launching activities, invoking other apps or using the clipboard. */
public final class OrganizationStorageAcceptance {
    private static final String FILE = "classification-acceptance.bin";
    private static final String KEY = "classification-acceptance-v1";
    private static final String SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
    private int passed;
    private void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
        passed++;
    }
    public int run(Context target) throws Exception {
        check("cn.local.accountmanager.qa".equals(target.getPackageName()), "requires QA context");
        EncryptedHistoryStore store = new EncryptedHistoryStore(target, FILE, KEY);
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore"); keys.load(null);
        try {
            store.clear();
            SecretKey key = (SecretKey)keys.getKey(KEY, null);
            check(key != null && key.getEncoded() == null, "Keystore encryption key");
            HistoryEntry fixture;
            try (AccountData data = AccountParser.parse("desk@example.invalid----HiddenMarker----" + SECRET, null)) {
                fixture = HistoryEntry.fromData(UUID.randomUUID().toString(), data, true, System.currentTimeMillis())
                        .withName("研发工作台").withManagement(System.currentTimeMillis() + 86_400_000, true);
            }
            byte[] v5 = HistoryCodec.encode(Collections.singletonList(fixture));
            byte[] v4 = Arrays.copyOf(v5, v5.length - 3); v4[7] = 4;
            byte[] encrypted = HistoryCipher.encrypt(v4, key);
            Files.write(store.file().toPath(), encrypted);
            check(store.load().get(0).sameForExport(fixture), "v4 opens without categories");
            check(Arrays.equals(encrypted, Files.readAllBytes(store.file().toPath())), "no migration write on read");
            store.createCategory(true, "设备分组");
            store.createCategory(false, "测试标签");
            store.createCategory(true, "空分组");
            Category work = store.catalog().items(true).get(0);
            Category dev = store.catalog().items(false).get(0);
            Placement placement = new Placement(work, Collections.singletonList(dev));
            HistoryEntry assigned = store.classify(fixture, placement, Collections.emptyList()).get(0);
            check(assigned.authorizationBinding().equals(fixture.authorizationBinding()), "authorization preserved");
            check(assigned.pinned && assigned.expiresAt == fixture.expiresAt && assigned.recognizedAt == fixture.recognizedAt, "management preserved");
            EncryptedHistoryStore another = new EncryptedHistoryStore(target, FILE, KEY);
            check(another.load().get(0).sameForExport(assigned), "persistent category links");
            check(another.catalog().items().size() == 3, "empty group kept");
            byte[] committed = Files.readAllBytes(store.file().toPath());
            String raw = new String(committed, StandardCharsets.UTF_8);
            for (String marker : new String[]{"desk@example.invalid", "HiddenMarker", SECRET, "研发工作台", "设备分组", "测试标签", "空分组"})
                check(!raw.contains(marker), "no plaintext account or category");
            AccountFilter filter = new AccountFilter();
            filter.groupId = work.id(); filter.toggle(dev.id()); filter.due = AccountFilter.Due.SOON;
            filter.pinned = true; filter.otp = AccountFilter.Otp.CONFIGURED;
            filter.query = "ＤＥＳＫ 研发 测试标签";
            check(filter.select(another.load(), System.currentTimeMillis()).size() == 1, "combined Android search");
            filter.query = "HiddenMarker";
            check(filter.select(another.load(), System.currentTimeMillis()).isEmpty(), "no password match");
            boolean failed = false;
            try { store.classify(fixture, Placement.EMPTY, Collections.emptyList()); }
            catch (IllegalArgumentException expected) { failed = true; }
            check(failed && Arrays.equals(committed, Files.readAllBytes(store.file().toPath())), "stale draft refused");
            another.rename(assigned.id, "最新名称");
            HistoryEntry undone = store.classify(assigned, Placement.EMPTY, Collections.emptyList()).get(0);
            check(undone.name.equals("最新名称") && undone.placement.empty(), "undo preserves current name");
            HistoryEntry restored = store.classify(undone, placement, Collections.emptyList()).get(0);
            store.changeCategory(work, "新组名", null);
            HistoryEntry latest = another.load().get(0);
            check(latest.placement.groupName().equals("新组名") && latest.placement.groupId().equals(work.id()), "rename all by id");
            byte[] backup = HistoryTransfer.encrypt(Collections.singletonList(latest), "Test-🔑-sample");
            List<HistoryEntry> decoded = HistoryTransfer.decrypt(backup, "Test-🔑-sample");
            check(decoded.get(0).placement.equals(latest.placement), "AVMX0002 on device");
            store.changeCategory(latest.placement.group(), null, Collections.singleton(latest.id));
            check(another.load().get(0).placement.group() == null, "detach group only");
            store.changeCategory(dev, null, Collections.singleton(restored.id));
            check(another.load().get(0).placement.empty(), "remove tag only");
            check(store.importEntries(decoded).get(0).placement.empty(), "duplicate keeps local metadata");
            store.clear(); store.importEntries(decoded);
            HistoryEntry imported = another.load().get(0);
            check(another.catalog().items().size() == 2 && !imported.placement.groupId().equals(work.id()), "fresh local category ids");
            byte[] good = Files.readAllBytes(store.file().toPath());
            byte[] plain = HistoryCipher.decrypt(good, key); plain[plain.length - 1] = (byte)255;
            byte[] invalid = HistoryCipher.encrypt(plain, key); Arrays.fill(plain, (byte)0);
            Files.write(store.file().toPath(), invalid);
            failed = false;
            try { store.createCategory(false, "阻止覆盖"); } catch (IOException expected) { failed = true; }
            check(failed && Arrays.equals(invalid, Files.readAllBytes(store.file().toPath())), "broken reference blocks writes");
            store.clear(); check(another.load().isEmpty() && another.catalog().items().isEmpty(), "clear empties catalog");
            return passed;
        } finally {
            new AtomicFile(store.file()).delete(); keys.deleteEntry(KEY);
        }
    }
}
