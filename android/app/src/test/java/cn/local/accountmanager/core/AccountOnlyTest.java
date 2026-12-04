package cn.local.accountmanager.core;

import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import static org.junit.Assert.*;

public class AccountOnlyTest {
    private static final String ACCOUNT = "manual@example.com";
    private static final String PASSWORD = "  Demo | 测试 🔑 \t  ";
    private static final String SECRET = "JBSWY3DPEHPK3PXP";

    @Test public void manualCredentialsPreservePasswordAndHaveNoLocalCode() {
        try (AccountData data = AccountData.accountOnly("\u3000 " + ACCOUNT + "\u00A0", PASSWORD);
             AccountData spaces = AccountData.accountOnly(ACCOUNT, "   ")) {
            assertEquals(AccountData.Kind.ACCOUNT_ONLY, data.kind);
            assertEquals(ACCOUNT, data.account);
            assertEquals(PASSWORD, data.password);
            assertEquals("   ", spaces.password);
            assertFalse(data.hasOtp());
            assertNull(data.otp);
            assertEquals("", data.secret);
            assertEquals("", data.issuer);
            assertEquals("", data.code(840));
            assertEquals("", data.originalText());
            assertEquals("账号：" + ACCOUNT + "\n密码：" + PASSWORD, data.copyGroup(840));
            assertEquals(data.copyGroup(840), data.copyAll(840));
            assertThrows(IllegalArgumentException.class, () -> AuthenticatorUri.format(data));
            assertThrows(IllegalArgumentException.class, () -> data.replaceOtp(SECRET));
            assertThrows(IllegalArgumentException.class, () -> SmartParser.parse(ACCOUNT + "----" + PASSWORD, null));
        }
    }

    @Test public void invalidManualFieldsAreRejectedWithoutChangingLegacyParsing() {
        for (String account : Arrays.asList(null, "", "\u00A0\u3000", "x\nx", "a\u0080b", "\uD800", "x".repeat(32769))) {
            assertThrows(IllegalArgumentException.class, () -> AccountData.accountOnly(account,PASSWORD));
        }
        for (String password : Arrays.asList(null, "a\rb", "a\nb", "a\0b", "\uDC00", "x".repeat(32769))) {
            assertThrows(IllegalArgumentException.class, () -> AccountData.accountOnly(ACCOUNT,password));
        }
        try (AccountData boundary = AccountData.accountOnly("x".repeat(32768), "y".repeat(32768))) {
            assertEquals(32768, boundary.account.length());
            assertEquals(32768, boundary.password.length());
        }
        assertThrows(IllegalArgumentException.class, () -> new AccountData(" " + ACCOUNT, PASSWORD, "", "",
                "", AccountData.Kind.ACCOUNT_ONLY, "", null));
        assertThrows(IllegalArgumentException.class, () -> new AccountData(ACCOUNT, PASSWORD, SECRET, "",
                "", AccountData.Kind.ACCOUNT_ONLY, "", null));
    }

    @Test public void passwordFreeRecordRoundTripsAndCopiesOnlyAccount() throws Exception {
        try (AccountData data = AccountData.accountOnly(ACCOUNT,"")) {
            assertEquals("账号：" + ACCOUNT, data.copyAll(840));
            assertEquals(data.copyAll(840), data.copyGroup(840));
            List<HistoryEntry> input = Collections.singletonList(
                    HistoryEntry.fromData(UUID.randomUUID().toString(),data,false,1000));
            HistoryEntry entry = HistoryCodec.decode(HistoryCodec.encode(input)).get(0);
            assertEquals("",entry.password);
            assertFalse(entry.hasOtp());
            assertEquals(input.get(0).authorizationBinding(),entry.authorizationBinding());
            byte[] encrypted = HistoryTransfer.encrypt(input,"synthetic test phrase");
            HistoryEntry restored = HistoryTransfer.decrypt(encrypted,"synthetic test phrase").get(0);
            assertEquals("",restored.password);
            assertEquals(ACCOUNT,restored.account);
            assertEquals("",restored.currentCode(840));
        }
    }

    @Test public void historyAndAuthorizationBindingKeepManualRecordIdentity() throws Exception {
        try (AccountData account = AccountData.accountOnly(ACCOUNT,PASSWORD);
             AccountData changedPassword = AccountData.accountOnly(ACCOUNT,PASSWORD + " ");
             AccountData otp = AccountParser.parse(ACCOUNT + "----" + PASSWORD + "----" + SECRET,null)) {
            List<HistoryEntry> saved = HistoryModel.record(Collections.emptyList(), account, false, 10, 300,"Manual label");
            HistoryEntry first = saved.get(0);
            saved = HistoryModel.manage(saved, first.id,null,true,20);
            saved = HistoryModel.record(saved,account, true, 30, 600,"No overwrite");
            HistoryEntry repeated = saved.get(0);
            assertEquals(first.id,repeated.id);
            assertEquals("Manual label",repeated.name);
            assertEquals(300,repeated.expiresAt);
            assertTrue(repeated.pinned);
            assertFalse(repeated.automatic);
            assertEquals(first.authorizationBinding(),repeated.authorizationBinding());
            assertNotEquals(first.authorizationBinding(),
                    HistoryEntry.fromData(first.id, changedPassword,false,10).authorizationBinding());
            HistoryEntry previous = HistoryEntry.fromData(UUID.randomUUID().toString(),otp,true,10);
            assertEquals(previous.originalText(), previous.authorizationBinding());
            saved = HistoryModel.record(saved,otp,true,40);
            assertEquals(2,saved.size());
            assertThrows(IllegalArgumentException.class,
                    () -> HistoryModel.replaceOtp(Collections.singletonList(repeated),repeated,SECRET));
            List<HistoryEntry> decoded = HistoryCodec.decode(HistoryCodec.encode(saved));
            assertFalse(decoded.get(0).hasOtp());
            assertNull(decoded.get(0).otp);
            assertEquals(PASSWORD,decoded.get(0).password);
            assertTrue(decoded.get(1).hasOtp());
            assertFalse(decoded.get(1).currentCode(840).isEmpty());
            assertTrue(HistoryModel.active(decoded,300).stream().noneMatch(row -> row.id.equals(first.id)));
        }
    }

    @Test public void historyCodecRejectsNoncanonicalAccountOnlyOtpFields() throws Exception {
        for (byte[] invalid : new byte[][]{manualV4(4, true, "", 0, 0),
                manualV4(4, false, "SHA1", 6, 30), manualV4(3, false, "", 0, 0)}) {
            assertThrows(IOException.class, () -> HistoryCodec.decode(invalid));
        }
        assertNull(HistoryCodec.decode(manualV4(4, false, "", 0, 0)).get(0).otp);
    }

    private static byte[] manualV4(int version, boolean automatic, String algorithm, int digits, int period)
            throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(0x41564D48);
            out.writeInt(version);
            out.writeInt(1);
            for (String text : Arrays.asList(UUID.randomUUID().toString(), ACCOUNT, PASSWORD, "", "", "")) {
                writeText(out,text);
            }
            out.writeBoolean(automatic);
            out.writeLong(123456789L);
            writeText(out, "ACCOUNT_ONLY");
            writeText(out, "");
            writeText(out, algorithm);
            out.writeInt(digits);
            out.writeInt(period);
            writeText(out, "");
            if (version == 4) {
                out.writeLong(0);
                out.writeBoolean(false);
            }
        }
        return bytes.toByteArray();
    }

    private static void writeText(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }
}
