package cn.local.accountmanager.storage;

import android.os.Handler;
import android.os.Looper;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import cn.local.accountmanager.core.*;

/** One serial worker for the app; no disk or Keystore operations on the UI thread. */
public final class HistoryRepository {
    public interface Callback { void complete(boolean success); }
    public interface Listener { void changed(); }
    private final EncryptedHistoryStore store;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Listener> listeners = new HashSet<>();
    private volatile List<HistoryEntry> entries = Collections.emptyList();
    private volatile boolean failed, loaded;
    private volatile Catalog catalog = new Catalog();
    public Catalog catalog() { return catalog.copy(); }

    public HistoryRepository(EncryptedHistoryStore store) { this.store = store; }
    public List<HistoryEntry> entries() { return Collections.unmodifiableList(HistoryModel.active(entries, System.currentTimeMillis())); }
    public HistoryEntry find(String id) { for (HistoryEntry e : entries()) if (e.id.equals(id)) return e; return null; }
    private final Runnable expiryTask = this::load;
    private void scheduleExpiry() {
        main.removeCallbacks(expiryTask); long now = System.currentTimeMillis(), delay = Long.MAX_VALUE;
        for (HistoryEntry e : entries) if (e.expiresAt > 0) delay = Math.min(delay, Math.max(1, e.expiresAt - now));
        if (delay != Long.MAX_VALUE) main.postDelayed(expiryTask, failed ? 60000 : Math.min(delay, 60000));
    }
    public boolean failed() { return failed; }
    public boolean loaded() { return loaded; }
    public void listen(Listener listener) { listeners.add(listener); }
    public void unlisten(Listener listener) { listeners.remove(listener); }
    public void load() { execute(store::load, null); }
    public void clear(Callback callback) { execute(store::clear, callback); }
    public void rename(String id, String name, Callback callback) { execute(() -> store.rename(id, name), callback); }
    public void replaceOtp(HistoryEntry expected, String text, Callback callback) { execute(() -> store.replaceOtp(expected, text), callback); }
    public void importEntries(List<HistoryEntry> incoming, Callback callback) { List<HistoryEntry> snapshot = new ArrayList<>(incoming); execute(() -> store.importEntries(snapshot), callback); }
    public void createCategory(boolean group, String name, Callback callback) {
        execute(() -> store.createCategory(group, name), callback);
    }
    public void changeCategory(Category expected, String name, Set<String> confirmed, Callback callback) {
        Set<String> ids = confirmed == null ? null : new HashSet<>(confirmed);
        execute(() -> store.changeCategory(expected, name, ids), callback);
    }
    public void classify(HistoryEntry expected, Placement p, List<Category> additions, Callback callback) {
        List<Category> items = new ArrayList<>(additions);
        execute(() -> store.classify(expected, p, items), callback);
    }
    public void verifyExport(List<HistoryEntry> chosen, AccountFilter filter, Consumer<List<HistoryEntry>> callback) {
        List<HistoryEntry> selected = new ArrayList<>(chosen);
        AccountFilter scope = filter.copy();
        executeResult(store::load, current -> {
            List<HistoryEntry> verified = null;
            if (current != null) {
                try { verified = HistoryModel.verifyExport(current, selected, scope, System.currentTimeMillis()); }
                catch (IllegalArgumentException ignored) { /* Force re-selection, never silently reduce the selection. */ }
            }
            callback.accept(verified);
        });
    }
    public void delete(String id, Callback callback) { execute(() -> store.delete(id), callback); }
    public void manage(String id, Long expires, Boolean pinned, Callback callback) { execute(() -> store.manage(id, expires, pinned), callback); }
    public void syncSubscriptionExpiry(HistoryEntry expected, long expires, BooleanSupplier active, Callback callback) {
        worker.execute(() -> {
            try {
                EncryptedHistoryStore.SubscriptionExpiry result = store.syncSubscriptionExpiry(expected, expires, active);
                publishResult(result.entries(), ignored -> callback.complete(result.saved()));
            } catch (Exception ignored) {
                publishResult(null, result -> callback.complete(false));
            }
        });
    }
    public void record(AccountData data, boolean automatic, Callback callback) { record(data, automatic, 0, callback); }
    public void record(AccountData data, boolean automatic, long expires, Callback callback) {
        // Snapshot fields, not the current result's closeable key, before enqueueing work.
        HistoryEntry snapshot = HistoryEntry.fromData("", data, automatic, 0);
        execute(() -> { try (AccountData copy = snapshot.open()) { return store.record(copy, automatic, expires); } }, callback);
    }
    public void recordWithRetention(AccountData data, boolean automatic, RetentionPeriod period, Consumer<String> callback) {
        recordWithRetention(data, automatic, period, "", callback);
    }
    public void recordAccountOnly(String account, String password, String name, RetentionPeriod period,
                                  Consumer<String> callback) {
        try (AccountData data = AccountData.accountOnly(account, password)) {
            recordWithRetention(data, false, period, HistoryEntry.normalizeName(name), callback);
        }
    }
    private void recordWithRetention(AccountData data, boolean automatic, RetentionPeriod period, String initialName,
                                     Consumer<String> callback) {
        saveConfirmed(data, automatic, period, initialName, null, null, callback);
    }
    public void saveConfirmed(AccountData data, boolean automatic, RetentionPeriod period, String initialName,
                              Category group, HistoryEntry confirmed, Consumer<String> callback) {
        HistoryEntry snapshot = HistoryEntry.fromData("", data, automatic, 0);
        executeResult(() -> {
            try (AccountData copy = snapshot.open()) {
                return store.saveConfirmed(copy, snapshot.automatic, period, initialName, group, confirmed);
            }
        }, result -> {
            String id = null;
            if (result != null) try (AccountData copy = snapshot.open()) {
                for (HistoryEntry entry : result) if (HistoryModel.matches(entry, copy)) { id = entry.id; break; }
            }
            callback.accept(id);
        });
    }
    private interface Operation { List<HistoryEntry> run() throws Exception; }
    private void execute(Operation operation, Callback callback) {
        executeResult(operation, callback == null ? null : result -> callback.complete(result != null));
    }
    private void executeResult(Operation operation, Consumer<List<HistoryEntry>> callback) {
        worker.execute(() -> {
            List<HistoryEntry> next = null;
            try { next = operation.run(); }
            catch (IllegalArgumentException conflict) {
                // A stale draft or a capacity conflict is not a damaged file.
                try { next = store.load(); } catch (Exception ignored) { /* Keep last good snapshot. */ }
                publishResult(next, callback == null ? null : ignored -> callback.accept(null));
                return;
            }
            catch (Exception ignored) { /* Credentials and exception details are never logged. */ }
            publishResult(next, callback);
        });
    }
    private void publishResult(List<HistoryEntry> next, Consumer<List<HistoryEntry>> callback) {
        List<HistoryEntry> result = next == null ? null : Collections.unmodifiableList(next);
        Catalog snapshot = result == null ? null : store.catalog();
        main.post(() -> {
            loaded = true; failed = result == null;
            if (result != null) { entries = result; catalog = snapshot; }
            scheduleExpiry();
            for (Listener listener : new ArrayList<>(listeners)) listener.changed();
            if (callback != null) callback.accept(result);
        });
    }
}
