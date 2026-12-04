package cn.local.accountmanager.storage;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import cn.local.accountmanager.core.HistoryEntry;
import cn.local.accountmanager.core.LoginJson;
import cn.local.accountmanager.core.ManagedOpenAi;
import cn.local.accountmanager.core.OAuthLogin;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/** Per-record OAuth grants kept outside history, backups, and the Android saved-state bundle. */
public final class AuthorizedSessionStore {
    private static final int MAX_BYTES=1048576;
    private final File directory;
    private final String aliasPrefix;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();

    public AuthorizedSessionStore(Context context) {
        this(context,"openai-authorizations","account-manager-openai-v1-");
    }

    public AuthorizedSessionStore(Context context,String directoryName,String aliasPrefix) {
        directory=new File(context.getNoBackupFilesDir(),directoryName);
        this.aliasPrefix=aliasPrefix;
    }

    public void run(Runnable work) { worker.execute(work); }

    public synchronized OAuthLogin.Credential load(HistoryEntry entry) throws IOException,GeneralSecurityException {
        AtomicFile file=file(entry.id);
        byte[] ciphertext;
        try { ciphertext=read(file); }
        catch (FileNotFoundException e) {
            if (hasArtifacts(file)) throw e;
            return null;
        }
        byte[] payload=HistoryCipher.decrypt(ciphertext,key(entry.id,false));
        try {
            Map<String,Object> fields=LoginJson.map(LoginJson.decode(new String(payload,StandardCharsets.UTF_8)));
            if (!Long.valueOf(1L).equals(fields.get("version")) || !entry.id.equals(fields.get("record")))
                throw new IOException("保存的授权文件无效。");
            if (!binding(entry).equals(fields.get("binding"))) {
                remove(entry.id);
                return null;
            }
            return ManagedOpenAi.restoreProtectedFields(LoginJson.map(fields.get("grant")),entry.account);
        } finally { Arrays.fill(payload,(byte)0); }
    }

    public synchronized boolean save(HistoryEntry entry,OAuthLogin.Credential credential,BooleanSupplier valid)
            throws IOException,GeneralSecurityException {
        if (!valid.getAsBoolean()) return false;
        if (!credential.matchesIdentity(entry.account))
            throw new IOException("保存的授权与历史账号不一致。");
        AtomicFile file=file(entry.id);
        byte[] plain=LoginJson.encode(LoginJson.object("version",1,"record",entry.id,"binding",binding(entry),
                "grant",ManagedOpenAi.protectedStorageFields(credential))).getBytes(StandardCharsets.UTF_8);
        byte[] ciphertext;
        try {
            if (plain.length>MAX_BYTES-128) throw new IOException("授权数据过大。");
            ciphertext=HistoryCipher.encrypt(plain,key(entry.id,true));
        } finally { Arrays.fill(plain,(byte)0); }
        if (!valid.getAsBoolean()) return false;
        FileOutputStream output=file.startWrite();
        try {
            output.write(ciphertext);
            output.getFD().sync();
            if (!valid.getAsBoolean()) {
                file.failWrite(output);
                return false;
            }
            file.finishWrite(output);
        } catch (IOException | RuntimeException e) {
            file.failWrite(output);
            throw e;
        }
        if (!Arrays.equals(ciphertext,read(file))) throw new IOException("授权未写入。");
        return true;
    }

    public synchronized void remove(String recordId) throws GeneralSecurityException,IOException {
        AtomicFile stored=file(recordId);
        try {
            KeyStore keys=keyStore();
            keys.deleteEntry(aliasPrefix+recordId);
            if (keys.containsAlias(aliasPrefix+recordId)) throw new GeneralSecurityException("授权密钥未删除。");
        } finally { stored.delete(); }
        if (hasArtifacts(stored)) throw new IOException("授权文件未删除。");
    }

    public void prune(Supplier<List<HistoryEntry>> current) {
        run(()->{
            List<HistoryEntry> active=current.get();
            if (active==null) return;
            Map<String,HistoryEntry> byId=new HashMap<>();
            for (HistoryEntry entry:active) byId.put(entry.id,entry);
            synchronized (AuthorizedSessionStore.this) {
                File[] all=directory.listFiles();
                if (all==null) return;
                for (File path:all) {
                    String name=path.getName();
                    int suffix=name.indexOf(".bin");
                    if (suffix<0) continue;
                    String id=name.substring(0,suffix);
                    if (!isRecordId(id)) continue;
                    try {
                        HistoryEntry entry=byId.get(id);
                        if (entry==null) remove(id);
                        else load(entry);
                    } catch (Exception ignored) { /* Keep unrelated valid grants and never log credentials. */ }
                }
            }
        });
    }

    private AtomicFile file(String id) {
        if (!isRecordId(id)) throw new IllegalArgumentException("历史记录标识无效。");
        return new AtomicFile(new File(directory,id+".bin"));
    }

    private static boolean isRecordId(String id) {
        if (id==null) return false;
        try { return UUID.fromString(id).toString().equals(id); }
        catch (IllegalArgumentException e) { return false; }
    }

    private static boolean hasArtifacts(AtomicFile file) {
        File base=file.getBaseFile();
        return base.exists() || new File(base.getPath()+".bak").exists() || new File(base.getPath()+".new").exists();
    }

    private static byte[] read(AtomicFile file) throws IOException {
        try (InputStream input=file.openRead(); ByteArrayOutputStream bytes=new ByteArrayOutputStream()) {
            byte[] buffer=new byte[4096];
            int count;
            while ((count=input.read(buffer))!=-1) {
                if (count>MAX_BYTES-bytes.size()) throw new IOException("保存的授权文件过大。");
                bytes.write(buffer,0,count);
            }
            return bytes.toByteArray();
        }
    }

    private static String binding(HistoryEntry entry) throws GeneralSecurityException {
        byte[] text=entry.authorizationBinding().getBytes(StandardCharsets.UTF_8);
        try { return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(text)); }
        finally { Arrays.fill(text,(byte)0); }
    }

    private static KeyStore keyStore() throws GeneralSecurityException,IOException {
        KeyStore keys=KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        return keys;
    }

    private SecretKey key(String id,boolean create) throws GeneralSecurityException,IOException {
        String alias=aliasPrefix+id;
        KeyStore keys=keyStore();
        if (keys.containsAlias(alias)) return (SecretKey)keys.getKey(alias,null);
        if (!create) throw new GeneralSecurityException("保存的授权密钥不可用。");
        KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }
}
