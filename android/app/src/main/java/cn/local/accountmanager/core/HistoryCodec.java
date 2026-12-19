package cn.local.accountmanager.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class HistoryCodec {
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    private HistoryCodec() {}
    public static byte[] encode(List<HistoryEntry> entries) throws IOException {
        return encode(entries, Catalog.referenced(entries));
    }
    public static byte[] encode(List<HistoryEntry> entries, Catalog catalog) throws IOException {
        if (entries.size() > HistoryModel.LIMIT) throw new IOException("历史记录数量异常。");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(0x41564D48); out.writeInt(5); out.writeInt(entries.size());
            for (HistoryEntry e : entries) {
                writeText(out, e.id); writeText(out, e.account); writeText(out, e.password); writeText(out, e.secret);
                writeText(out, e.firstSeparator); writeText(out, e.lastSeparator);
                out.writeBoolean(e.automatic); out.writeLong(e.recognizedAt);
                writeText(out, e.kind.name()); writeText(out, e.issuer);
                writeText(out, e.hasOtp() ? e.otp.algorithm : "");
                out.writeInt(e.hasOtp() ? e.otp.digits : 0);
                out.writeInt(e.hasOtp() ? e.otp.period : 0);
                writeText(out, e.name); out.writeLong(e.expiresAt); out.writeBoolean(e.pinned);
            }
            CatalogCodec.write(out, catalog, entries);
        }
        if (bytes.size() > MAX_BYTES) throw new IOException("历史记录内容过大。");
        return bytes.toByteArray();
    }
    public record Snapshot(List<HistoryEntry> entries, Catalog catalog) {}
    public static List<HistoryEntry> decode(byte[] bytes) throws IOException {
        return decodeSnapshot(bytes).entries();
    }
    public static Snapshot decodeSnapshot(byte[] bytes) throws IOException {
        if (bytes.length > MAX_BYTES) throw new IOException("历史记录内容过大。");
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != 0x41564D48) throw new IOException("历史记录格式无效。");
            int version = in.readInt();
            if (version < 1 || version > 5) throw new IOException("历史记录版本不兼容。");
            int count = in.readInt();
            if (count < 0 || count > HistoryModel.LIMIT) throw new IOException("历史记录数量异常。");
            List<HistoryEntry> result = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            for (int i = 0; i < count; i++) {
                String id = readText(in), account = readText(in), password = readText(in), secret = readText(in), first = readText(in), last = readText(in);
                boolean automatic = in.readBoolean(); long time = in.readLong();
                UUID.fromString(id);
                if (!ids.add(id) || time < 0)
                    throw new IOException("历史记录字段无效。");
                AccountData.Kind kind = version == 1 ? AccountData.Kind.RECORD : AccountData.Kind.valueOf(readText(in));
                String issuer = version == 1 ? "" : readText(in);
                OtpParameters otp = OtpParameters.DEFAULT;
                if (version > 1) {
                    String algorithm = readText(in);
                    int digits = in.readInt(), period = in.readInt();
                    if (kind == AccountData.Kind.ACCOUNT_ONLY) {
                        if (version < 4 || automatic || !algorithm.isEmpty() || digits != 0 || period != 0)
                            throw new IOException("手动新增的账号记录字段无效。");
                        otp = null;
                    } else {
                        otp = new OtpParameters(algorithm, digits, period);
                    }
                }
                String name = version >= 3 ? readText(in) : "";
                long expires = version >= 4 ? in.readLong() : 0;
                boolean pinned = version >= 4 && in.readBoolean();
                try (AccountData data = new AccountData(account, password, secret, first, last, kind, issuer, otp)) {
                    result.add(HistoryEntry.fromData(id, data, automatic, time).withName(name).withManagement(expires, pinned));
                }
            }
            Catalog catalog = version >= 5 ? CatalogCodec.read(in, result, false) : new Catalog();
            if (in.available() != 0) throw new IOException("历史记录包含无效内容。");
            return new Snapshot(result, catalog);
        } catch (IllegalArgumentException e) { throw new IOException("历史记录字段无效。", e); }
    }
    private static void writeText(DataOutputStream out, String text) throws IOException {
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        if (b.length > 131072) throw new IOException("历史记录字段过长。");
        out.writeInt(b.length); out.write(b);
    }
    private static String readText(DataInputStream in) throws IOException {
        int size = in.readInt();
        if (size < 0 || size > 131072 || size > in.available()) throw new IOException("历史记录字段长度无效。");
        byte[] b = new byte[size]; in.readFully(b);
        return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b)).toString();
    }
}
