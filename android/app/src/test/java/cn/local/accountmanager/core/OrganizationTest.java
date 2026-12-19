package cn.local.accountmanager.core;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class OrganizationTest {
    private static final long NOW = 3_000_000_000_000L;
    private static final String SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
    private final Catalog catalog = new Catalog();
    private final Category work = catalog.create(true, "工作");
    private final Category dev = catalog.create(false, "开发");
    private final Category frequent = catalog.create(false, "常用");
    private final Placement placement = new Placement(work, List.of(dev, frequent));

    private HistoryEntry entry(String address) {
        try (AccountData data = AccountData.accountOnly(address + "@example.com", "private-marker")) {
            return HistoryEntry.fromData(UUID.randomUUID().toString(), data, false, NOW);
        }
    }
    private HistoryEntry desk() {
        try (AccountData data = AccountParser.parse("desk@example.com|private-marker|otpauth://totp/Cloud:any?issuer=Cloud&secret=" + SECRET, "|")) {
            return HistoryEntry.fromData(UUID.randomUUID().toString(), data, false, NOW)
                    .withName("研发工作台").withPlacement(placement).withManagement(NOW + AccountFilter.WEEK, true);
        }
    }
    private HistoryEntry key() {
        try (AccountData data = SmartParser.parse(SECRET, null)) {
            return HistoryEntry.fromData(UUID.randomUUID().toString(), data, true, NOW);
        }
    }

    @Test public void catalogValidatesTrimmedUnicodeLengthsReservedNamesAndCaps() {
        Catalog limits = new Catalog();
        for (String bad : List.of("", "　", "全部", "未分组", " 全部 ", "a\u2028b", "a\nb", "a\u0000b", "a\ud800", "组".repeat(17)))
            assertThrows(IllegalArgumentException.class, () -> limits.create(true, bad));
        for (String bad : List.of("无标签", "a\u2029b", "😀".repeat(6) + "a", "签".repeat(13)))
            assertThrows(IllegalArgumentException.class, () -> limits.create(false, bad));
        Category full = limits.create(true, "　Ｄｅｖ  ");
        assertEquals("Ｄｅｖ", full.name());
        assertThrows(IllegalArgumentException.class, () -> limits.create(true, "dev"));
        limits.create(false, "dev");
        for (int i = 1; i < 8; i++) limits.create(true, "组" + i);
        for (int i = 1; i < 20; i++) limits.create(false, "标签" + i);
        assertThrows(IllegalArgumentException.class, () -> limits.create(true, "第九组"));
        assertThrows(IllegalArgumentException.class, () -> limits.create(false, "第二十一"));
        assertEquals(28, limits.items().size());
        assertThrows(IllegalArgumentException.class, () -> new Placement(null, List.of(dev, dev)));
        assertThrows(IllegalArgumentException.class, () -> new Placement(dev, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Placement(null, List.of(work)));
        assertThrows(IllegalArgumentException.class, () -> new Placement(work, limits.items(false).subList(0, 6)));
        assertEquals(5, new Placement(work, limits.items(false).subList(0, 5)).tags().size());
        assertThrows(UnsupportedOperationException.class, () -> placement.tags().clear());
    }

    @Test public void searchNeverUsesCredentialsFingerprintOrUriAndPreservesOrder() {
        HistoryEntry a = desk(), b = entry("other"), c = key();
        List<HistoryEntry> old = List.of(b, c, a);
        AccountFilter filter = new AccountFilter();
        assertEquals(List.of(a, b, c), filter.select(old, NOW));
        filter.query = "ＤＥＳＫ　工作台 \t clOud　工作 开发";
        assertEquals(List.of(a), filter.select(old, NOW));
        filter.groupId = "";
        assertTrue(filter.select(old, NOW).isEmpty());
        filter.groupId = null;
        String fingerprint = c.displayName().substring(c.displayName().lastIndexOf(' ') + 1);
        for (String secret : List.of(SECRET, "private-marker", "otpauth://", "issuer=", fingerprint, a.currentCode(123000))) {
            filter.query = secret;
            assertTrue(filter.select(old, NOW).isEmpty());
        }
        filter.query = "未分组";
        assertEquals(List.of(b, c), filter.select(old, NOW));
        filter.groupId = work.id();
        assertTrue(filter.select(old, NOW).isEmpty());
    }

    @Test public void andOrUntaggedExpiryPinAndOtpBoundariesAreIndependent() {
        HistoryEntry a = desk(), b = entry("b").withManagement(NOW + AccountFilter.WEEK + 1, false)
                .withPlacement(new Placement(null, List.of(dev))), c = key();
        List<HistoryEntry> old = List.of(a, b, c);
        AccountFilter filter = new AccountFilter(); filter.toggle(dev.id()); filter.toggle(frequent.id());
        assertEquals(1, filter.count()); assertEquals(List.of(a, b), filter.select(old, NOW));
        filter.matchAll = true;
        assertEquals(List.of(a), filter.select(old, NOW));
        AccountFilter draft = filter.copy(); draft.resetFilters(); draft.untagged = true;
        assertEquals(List.of(c), draft.select(old, NOW));
        assertEquals(2, filter.tags.size());
        draft.toggle(dev.id()); assertFalse(draft.untagged);
        filter.pinned = true; filter.otp = AccountFilter.Otp.CONFIGURED; filter.due = AccountFilter.Due.SOON;
        assertEquals(4, filter.count()); assertEquals(List.of(a), filter.select(old, NOW));
        assertTrue(filter.select(old, NOW - 1).isEmpty());
        assertTrue(filter.select(old, NOW + AccountFilter.WEEK).isEmpty());
        filter.resetFilters(); filter.due = AccountFilter.Due.SOON;
        assertEquals(List.of(a, b), filter.select(old, NOW + 1));
        filter.due = AccountFilter.Due.TIMED; filter.otp = AccountFilter.Otp.MISSING;
        assertEquals(List.of(b), filter.select(old, NOW));
        filter.resetFilters(); filter.due = AccountFilter.Due.FOREVER;
        assertEquals(List.of(c), filter.select(old, NOW));
    }

    @Test public void classificationKeepsLatestCredentialSettingsAndRejectsChangedPlacement() {
        HistoryEntry original = desk().withPlacement(Placement.EMPTY);
        HistoryEntry updated = HistoryModel.replaceOtp(List.of(original), original, "JBSWY3DPEHPK3PXP").get(0)
                .withName("并发修改").withManagement(NOW + 8000, false);
        List<HistoryEntry> result = HistoryModel.classify(List.of(updated), original, placement, List.of(), catalog.copy(), NOW);
        HistoryEntry saved = result.get(0);
        assertEquals(original.id, saved.id); assertEquals(updated.authorizationBinding(), saved.authorizationBinding());
        assertEquals(updated.recognizedAt, saved.recognizedAt); assertEquals(updated.expiresAt, saved.expiresAt);
        assertFalse(saved.pinned); assertEquals(updated.name, saved.name); assertEquals(placement, saved.placement);
        assertThrows(IllegalArgumentException.class, () -> HistoryModel.classify(result, original, Placement.EMPTY, List.of(), catalog.copy(), NOW));
        assertThrows(IllegalArgumentException.class, () -> HistoryModel.classify(result, saved, Placement.EMPTY, List.of(), catalog.copy(), NOW + 8000));
        assertThrows(IllegalArgumentException.class, () -> HistoryModel.classify(List.of(), original, placement, List.of(), catalog.copy(), NOW));
        HistoryEntry undo = HistoryModel.classify(result, saved, Placement.EMPTY, List.of(), catalog.copy(), NOW).get(0);
        assertTrue(undo.sameForExport(updated));
    }

    @Test public void stableIdRenameDeleteAndPruneNeverDeleteAccounts() {
        HistoryEntry a = desk();
        Catalog draft = catalog.copy();
        List<HistoryEntry> next = HistoryModel.changeCategory(List.of(a), work, "研发", null, draft, NOW);
        assertEquals(work.id(), next.get(0).placement.groupId());
        assertEquals("研发", next.get(0).placement.groupName());
        assertThrows(IllegalArgumentException.class, () -> draft.change(work, "旧名"));
        assertThrows(IllegalArgumentException.class, () -> HistoryModel.changeCategory(next, dev, null, Set.of("other"), draft, NOW));
        AccountFilter filter = new AccountFilter(); filter.groupId = work.id(); filter.toggle(dev.id());
        List<HistoryEntry> untag = HistoryModel.changeCategory(next, dev, null, Set.of(a.id), draft, NOW);
        filter.prune(draft);
        assertTrue(filter.tags.isEmpty()); assertEquals(work.id(), filter.groupId);
        HistoryEntry ungroup = HistoryModel.changeCategory(untag, draft.find(work.id()), null, Set.of(a.id), draft, NOW).get(0);
        filter.prune(draft);
        assertNull(filter.groupId); assertEquals("", ungroup.placement.groupId());
        assertEquals(List.of(frequent), ungroup.placement.tags()); assertEquals(a.id, ungroup.id);
        assertEquals(a.authorizationBinding(), ungroup.authorizationBinding());
    }

    @Test public void confirmedReplacementMustBeCurrentAndNotPinned() {
        List<HistoryEntry> full = new ArrayList<>();
        for (int i = 0; i < 10; i++) full.add(entry("user" + i));
        HistoryEntry victim = full.get(9);
        try (AccountData data = AccountData.accountOnly("new@example.com", "")) {
            assertSame(victim, HistoryModel.replacement(full, data, NOW));
            assertThrows(IllegalArgumentException.class, () -> HistoryModel.confirmedRecord(full, data, false, NOW, 0, "", catalog, work, null));
            assertThrows(IllegalArgumentException.class, () -> HistoryModel.confirmedRecord(full, data, false, NOW, 0, "", catalog, work, victim.withName("changed")));
            List<HistoryEntry> next = HistoryModel.confirmedRecord(full, data, false, NOW, 0, "", catalog, work, victim);
            assertEquals(10, next.size()); assertFalse(next.contains(victim)); assertEquals(work.id(), next.get(0).placement.groupId());
            assertNull(HistoryModel.replacement(next, data, NOW));
            HistoryEntry duplicate = HistoryModel.confirmedRecord(next, data, false, NOW + 1, 0, "", catalog, null, null).get(0);
            assertEquals(next.get(0).id, duplicate.id); assertEquals(work.id(), duplicate.placement.groupId());
            full.replaceAll(e -> e.withManagement(0, true));
            assertThrows(IllegalArgumentException.class, () -> HistoryModel.replacement(full, data, NOW));
        }
    }

    @Test public void codecReadsV4AndV5KeepsEmptyCatalogAndRejectsDamagedLinks() throws Exception {
        HistoryEntry a = desk();
        byte[] noCategories = HistoryCodec.encode(List.of(a.withPlacement(Placement.EMPTY)));
        byte[] old = Arrays.copyOf(noCategories, noCategories.length - 3); old[7] = 4;
        HistoryCodec.Snapshot v4 = HistoryCodec.decodeSnapshot(old);
        assertTrue(v4.entries().get(0).placement.empty()); assertTrue(v4.catalog().items().isEmpty());
        assertTrue(v4.entries().get(0).sameForExport(a.withPlacement(Placement.EMPTY)));
        catalog.create(true, "空组");
        byte[] encoded = HistoryCodec.encode(List.of(a), catalog);
        HistoryCodec.Snapshot snapshot = HistoryCodec.decodeSnapshot(encoded);
        assertEquals(catalog.items(), snapshot.catalog().items()); assertTrue(snapshot.entries().get(0).sameForExport(a));
        assertEquals(5, encoded[7]);
        for (int[] change : new int[][]{{1, 0}, {1, 255}, {1, 1}, {1, 2}, {3, 6}, {4, 2}}) {
            byte[] damaged = encoded.clone(); damaged[damaged.length - change[0]] = (byte)change[1];
            assertThrows(IOException.class, () -> HistoryCodec.decodeSnapshot(damaged));
        }
        assertThrows(IOException.class, () -> HistoryCodec.decodeSnapshot(Arrays.copyOf(encoded, encoded.length + 1)));
        assertThrows(IOException.class, () -> HistoryCodec.decodeSnapshot(Arrays.copyOf(encoded, encoded.length - 1)));
        assertEquals(catalog.items(), HistoryCodec.decodeSnapshot(HistoryCodec.encode(List.of(), catalog)).catalog().items());
    }

    @Test public void importWhenAnEntryExpiresCanChangeTheContentsAtConstantSize() {
        List<HistoryEntry> before = List.of(entry("old").withManagement(NOW, false));
        List<HistoryEntry> after = HistoryModel.importEntries(before, List.of(desk()), NOW, catalog.copy());
        assertEquals(before.size(), after.size());
        assertNotEquals(before, after);
        assertEquals(desk().account, after.get(0).account);
        assertEquals(placement, after.get(0).placement);
        assertEquals(after, HistoryModel.importEntries(after, List.of(desk()), NOW, catalog.copy()));
    }

    @Test public void filterSelectionMustStillMatchAtExport() {
        HistoryEntry old = desk(); AccountFilter filter = new AccountFilter(); filter.groupId = work.id();
        assertEquals(List.of(old), HistoryModel.verifyExport(List.of(old), List.of(old), filter, NOW));
        try (AccountData data = old.open()) {
            List<HistoryEntry> updated = HistoryModel.record(List.of(old), data, old.automatic, NOW + 1);
            assertThrows(IllegalArgumentException.class, () -> HistoryModel.verifyExport(updated, List.of(old), filter, NOW + 1));
        }
        for (HistoryEntry change : List.of(old.withName("changed"), old.withPlacement(Placement.EMPTY),
                old.withManagement(0, true), HistoryModel.replaceOtp(List.of(old), old, "JBSWY3DPEHPK3PXP").get(0)))
            assertThrows(IllegalArgumentException.class, () -> HistoryModel.verifyExport(List.of(change), List.of(old), filter, NOW));
        assertThrows(IllegalArgumentException.class, () -> HistoryModel.verifyExport(List.of(), List.of(old), filter, NOW));
        assertThrows(IllegalArgumentException.class, () -> HistoryModel.verifyExport(List.of(old), List.of(old, old), filter, NOW));
        assertThrows(IllegalArgumentException.class, () -> HistoryModel.verifyExport(List.of(old), List.of(old), filter, old.expiresAt));
    }

    @Test public void encryptedTransferAuthenticatesVersionAndMergesOnlyReferencedClassifications() throws Exception {
        HistoryEntry a = desk();
        String password = "测试-🔑-备份";
        byte[] current = HistoryTransfer.encrypt(List.of(a), password);
        assertEquals("AVMX0002", new String(current, 0, 8, StandardCharsets.US_ASCII));
        List<HistoryEntry> incoming = HistoryTransfer.decrypt(current, password);
        assertEquals(placement, incoming.get(0).placement);
        byte[] header = current.clone(); header[7] = '1';
        assertThrows(IOException.class, () -> HistoryTransfer.decrypt(header, password));
        byte[] tampered = current.clone(); tampered[tampered.length - 1] ^= 1;
        assertThrows(IOException.class, () -> HistoryTransfer.decrypt(tampered, password));
        byte[] compatible = HistoryTransfer.encrypt(List.of(a), password, false);
        assertEquals("AVMX0001", new String(compatible, 0, 8, StandardCharsets.US_ASCII));
        assertTrue(HistoryTransfer.decrypt(compatible, password).get(0).placement.empty());
        Catalog target = new Catalog();
        Category local = target.create(true, "工作");
        target.create(false, "现有"); Category alternate = target.create(false, "开发");
        HistoryEntry saved = HistoryModel.importEntries(List.of(), incoming, NOW, target).get(0);
        assertEquals(local, saved.placement.group()); assertEquals(alternate, saved.placement.tags().get(0));
        assertNotEquals(frequent.id(), saved.placement.tags().get(1).id());
        HistoryEntry modified = saved.withPlacement(Placement.EMPTY);
        assertEquals(List.of(modified), HistoryModel.importEntries(List.of(modified), incoming, NOW, target));
        Catalog limits = new Catalog();
        for (int i = 0; i < 20; i++) limits.create(false, "本机" + i);
        assertThrows(IllegalArgumentException.class, () -> HistoryModel.importEntries(List.of(), incoming, NOW, limits.copy()));
        assertEquals(20, limits.items().size()); assertTrue(limits.items(true).isEmpty());
    }
}
