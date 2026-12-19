package cn.local.accountmanager.storage;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import cn.local.accountmanager.core.*;

public final class EncryptedHistoryStore {
    private final AtomicFile file;
    private final String alias;
    private Catalog catalog = new Catalog();
    synchronized Catalog catalog() { return catalog.copy(); }

    public EncryptedHistoryStore(Context context) { this(context, "history.bin", "account-manager-history-v1"); }
    public EncryptedHistoryStore(Context context, String filename, String alias) {
        file = new AtomicFile(new File(context.getNoBackupFilesDir(), filename));
        this.alias = alias;
    }
    public File file() { return file.getBaseFile(); }

    public synchronized List<HistoryEntry> load() throws IOException, GeneralSecurityException {
        byte[] encrypted;
        // openRead also restores AtomicFile's previous version after an interrupted write.
        try (InputStream in = file.openRead(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                if (out.size() > HistoryCodec.MAX_BYTES + 128) throw new IOException("历史文件大小异常。");
            }
            encrypted = out.toByteArray();
        } catch (FileNotFoundException e) {
            File base = file.getBaseFile();
            if (base.exists() || new File(base.getPath() + ".bak").exists()) throw e;
            catalog = new Catalog();
            return new ArrayList<>();
        }
        SecretKey key = key(false);
        byte[] plain = HistoryCipher.decrypt(encrypted, key);
        try {
            HistoryCodec.Snapshot snapshot = HistoryCodec.decodeSnapshot(plain);
            List<HistoryEntry> old = snapshot.entries();
            catalog = snapshot.catalog();
            List<HistoryEntry> next = HistoryModel.active(old, System.currentTimeMillis());
            if (next.size() != old.size()) write(next);
            return next;
        }
        finally { Arrays.fill(plain, (byte) 0); }
    }

    public synchronized List<HistoryEntry> record(AccountData data, boolean automatic) throws IOException, GeneralSecurityException {
        return record(data, automatic, 0);
    }
    public synchronized List<HistoryEntry> record(AccountData data, boolean automatic, long expires) throws IOException, GeneralSecurityException {
        // Re-read before every write; a damaged or unreadable file is never overwritten implicitly.
        List<HistoryEntry> next = HistoryModel.record(load(), data, automatic, System.currentTimeMillis(), expires);
        write(next); return next;
    }

    public synchronized List<HistoryEntry> clear() throws IOException, GeneralSecurityException {
        List<HistoryEntry> next = new ArrayList<>();
        write(next, new Catalog()); return next;
    }
    public synchronized List<HistoryEntry> recordWithRetention(AccountData data, boolean automatic, RetentionPeriod period) throws IOException, GeneralSecurityException {
        return recordWithRetention(data, automatic, period, "");
    }

    public synchronized List<HistoryEntry> recordWithRetention(AccountData data, boolean automatic, RetentionPeriod period,
                                                                 String initialName) throws IOException, GeneralSecurityException {
        return saveConfirmed(data, automatic, period, initialName, null, null);
    }

    public synchronized List<HistoryEntry> saveConfirmed(AccountData data, boolean automatic, RetentionPeriod period,
            String initialName, Category group, HistoryEntry confirmed) throws IOException, GeneralSecurityException {
        List<HistoryEntry> current = load(); long now = System.currentTimeMillis();
        boolean duplicate = current.stream().anyMatch(e -> HistoryModel.matches(e, data));
        long expires = period == null || duplicate ? 0 : period.expiresAt(now);
        List<HistoryEntry> next = HistoryModel.confirmedRecord(current, data, automatic, now, expires, initialName, catalog, group, confirmed);
        write(next); return next;
    }

    public synchronized List<HistoryEntry> rename(String id, String name) throws IOException, GeneralSecurityException {
        List<HistoryEntry> next = HistoryModel.rename(load(), id, name);
        write(next); return next;
    }

    public synchronized List<HistoryEntry> replaceOtp(HistoryEntry expected, String text) throws IOException, GeneralSecurityException {
        List<HistoryEntry> next = HistoryModel.replaceOtp(load(), expected, text);
        write(next); return next;
    }

    public synchronized List<HistoryEntry> delete(String id) throws IOException, GeneralSecurityException {
        List<HistoryEntry> next = HistoryModel.delete(load(), id, System.currentTimeMillis()); write(next); return next;
    }
    public synchronized List<HistoryEntry> manage(String id, Long expires, Boolean pinned) throws IOException, GeneralSecurityException {
        List<HistoryEntry> next = HistoryModel.manage(load(), id, expires, pinned, System.currentTimeMillis()); write(next); return next;
    }
    record SubscriptionExpiry(List<HistoryEntry> entries, boolean saved) {}
    synchronized SubscriptionExpiry syncSubscriptionExpiry(HistoryEntry expected, long expires, BooleanSupplier active)
            throws IOException, GeneralSecurityException {
        List<HistoryEntry> current = load();
        List<HistoryEntry> next = HistoryModel.syncSubscriptionExpiry(current, expected, expires, System.currentTimeMillis());
        if (next == current || !active.getAsBoolean()) return new SubscriptionExpiry(current, true);
        try {
            write(next);
            return new SubscriptionExpiry(next, true);
        } catch (IOException | GeneralSecurityException | RuntimeException ignored) {
            // Keep the dashboard usable on write failure when the history can still be read.
            return new SubscriptionExpiry(load(), false);
        }
    }
    public synchronized List<HistoryEntry> importEntries(List<HistoryEntry> incoming) throws IOException, GeneralSecurityException {
        List<HistoryEntry> current = load();
        Catalog draft = catalog.copy();
        List<HistoryEntry> next = HistoryModel.importEntries(current, incoming, System.currentTimeMillis(), draft);
        // An old record may expire between load() and the import. A new record can take its place.
        if (!next.equals(current)) write(next, draft);
        return next;
    }
    synchronized List<HistoryEntry> createCategory(boolean group, String name) throws IOException, GeneralSecurityException {
        List<HistoryEntry> current = load();
        Catalog draft = catalog.copy();
        draft.create(group, name);
        write(current, draft);
        return current;
    }
    synchronized List<HistoryEntry> changeCategory(Category expected, String name, Set<String> confirmed)
            throws IOException, GeneralSecurityException {
        List<HistoryEntry> current = load();
        Catalog draft = catalog.copy();
        List<HistoryEntry> next = HistoryModel.changeCategory(current, expected, name, confirmed, draft, System.currentTimeMillis());
        write(next, draft);
        return next;
    }
    synchronized List<HistoryEntry> classify(HistoryEntry expected, Placement p, List<Category> additions)
            throws IOException, GeneralSecurityException {
        List<HistoryEntry> current = load();
        Catalog draft = catalog.copy();
        List<HistoryEntry> next = HistoryModel.classify(current, expected, p, additions, draft, System.currentTimeMillis());
        write(next, draft);
        return next;
    }
    private void write(List<HistoryEntry> entries) throws IOException, GeneralSecurityException {
        write(entries, catalog);
    }
    private void write(List<HistoryEntry> entries, Catalog updated) throws IOException, GeneralSecurityException {
        byte[] plain = HistoryCodec.encode(entries, updated), encrypted;
        try { encrypted = HistoryCipher.encrypt(plain, key(true)); }
        finally { Arrays.fill(plain, (byte) 0); }
        FileOutputStream stream = null;
        try {
            stream = file.startWrite();
            stream.write(encrypted);
            stream.getFD().sync();
            file.finishWrite(stream);
        } catch (IOException | RuntimeException e) {
            if (stream != null) file.failWrite(stream);
            throw e;
        }
        // Android's AtomicFile logs commit failures without returning them to the caller.
        // Verify the exact ciphertext before reporting a successful update to the UI.
        try (DataInputStream committed = new DataInputStream(file.openRead())) {
            byte[] buffer = new byte[4096];
            for (int offset = 0; offset < encrypted.length; offset += buffer.length) {
                int size = Math.min(buffer.length, encrypted.length - offset);
                committed.readFully(buffer, 0, size);
                for (int i = 0; i < size; i++) {
                    if (buffer[i] != encrypted[offset + i]) throw new IOException("历史写入未提交。");
                }
            }
            if (committed.read() != -1) throw new IOException("历史写入未提交。");
        }
        catalog = updated;
    }

    private SecretKey key(boolean create) throws GeneralSecurityException, IOException {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore"); keys.load(null);
        if (keys.containsAlias(alias)) return (SecretKey) keys.getKey(alias, null);
        if (!create) throw new KeyStoreException("历史记录密钥不可用，原文件已保留。");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }
}
