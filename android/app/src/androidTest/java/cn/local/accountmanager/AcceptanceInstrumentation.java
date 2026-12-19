package cn.local.accountmanager;

import android.app.*;
import android.content.*;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.os.*;
import android.view.*;
import android.view.inspector.WindowInspector;
import android.view.autofill.AutofillId;
import android.view.autofill.AutofillManager;
import android.view.autofill.AutofillValue;
import android.service.autofill.Dataset;
import android.widget.*;
import android.util.AtomicFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.File;
import java.io.FileOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.security.KeyStore;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import android.net.Uri;
import android.provider.MediaStore;
import androidx.core.content.FileProvider;
import androidx.core.content.IntentCompat;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import cn.local.accountmanager.qr.QrImportActivity;
import cn.local.accountmanager.core.*;
import cn.local.accountmanager.storage.*;

/** Real-device acceptance checks. Runs only against the separate .qa package. */
public final class AcceptanceInstrumentation extends Instrumentation {
    private static final String SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
    private MainActivity activity;
    private HistoryRepository repository;
    private int passed;
    private boolean preview;
    private String exportRotation;
    private String loginRecovery;
    private boolean legacyAutofill;
    private boolean managedAuthorization;
    private boolean addAccount;
    private boolean loginMethods;
    private boolean loginClipboard, organization, organizationStorage;
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments); preview = arguments != null && "true".equals(arguments.getString("preview"));
        exportRotation = arguments == null ? null : arguments.getString("exportRotation");
        loginRecovery = arguments == null ? null : arguments.getString("loginRecovery");
        legacyAutofill = arguments != null && "true".equals(arguments.getString("legacyAutofill"));
        managedAuthorization = arguments != null && "true".equals(arguments.getString("managedAuthorization"));
        addAccount = arguments != null && "true".equals(arguments.getString("addAccount"));
        loginMethods = arguments != null && "true".equals(arguments.getString("loginMethods"));
        organizationStorage = arguments != null && "true".equals(arguments.getString("organizationStorage"));
        organization = arguments != null && "true".equals(arguments.getString("organization"));
        loginClipboard = arguments != null && "true".equals(arguments.getString("loginClipboard"));
        start();
    }
    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            check(getTargetContext().getPackageName().endsWith(".qa"), "isolated QA application");
            if (organizationStorage) {
                storageChecks();
                passed += new OrganizationStorageAcceptance().run(getTargetContext());
                result.putString("stream", "PASS: " + passed + " encrypted storage checks on API " + Build.VERSION.SDK_INT + ".\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            if (getTargetContext().getSystemService(android.app.KeyguardManager.class).isKeyguardLocked())
                throw new IllegalStateException("Unlock the connected phone before interactive QA checks.");
            if (exportRotation == null && loginRecovery == null && !legacyAutofill && !managedAuthorization && !addAccount
                    && !loginMethods && !loginClipboard && !organization) storageChecks();
            activity = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            main(() -> activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
            // startActivitySync guarantees creation, while Android grants clipboard reads only after window focus.
            waitForOnMain(() -> activity.hasWindowFocus());
            repository = ((ManagerApplication) activity.getApplication()).history;
            waitFor(repository::loaded);
            clearRepository();
            if (organization) {
                passed += new OrganizationAcceptance(this, activity, repository).run();
                clearRepository();
                result.putString("stream", "PASS: " + passed + " organization checks on API " + Build.VERSION.SDK_INT + ".\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            if(loginClipboard) {
                loginClipboardChecks();
                clearRepository();
                result.putString("stream","PASS: "+passed+" login credential clipboard checks.\n");
                finish(Activity.RESULT_OK,result);
                return;
            }
            if(loginMethods) {
                manualLoginMethodChecks();
                clearRepository();
                result.putString("stream","PASS: "+passed+" official web login checks.\n");
                finish(Activity.RESULT_OK,result);
                return;
            }
            if (addAccount) {
                addAccountChecks();
                result.putString("stream", "PASS: " + passed + " add account checks.\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            if (managedAuthorization) {
                localAuthorizationChecks();
                dashboardRefreshChecks();
                clearRepository();
                result.putString("stream", "PASS: " + passed + " managed authorization checks.\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            if (legacyAutofill) {
                legacyAutofillCopyCheck(savedLoginRecord());
                clearRepository();
                result.putString("stream", "PASS: " + passed + " legacy autofill checks on API " + Build.VERSION.SDK_INT + ".\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            if (loginRecovery != null) {
                loginRecoveryChecks(loginRecovery);
                clearRepository();
                result.putString("stream", "PASS: " + passed + " login recovery checks.\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            if (exportRotation != null) {
                rotatingDocumentChecks(exportRotation);
                clearRepository();
                result.putString("stream", "PASS: " + passed + " export rotation checks.\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            passed += new OrganizationAcceptance(this, activity, repository).run();
            clearRepository();
            uiChecks();
            pasteAndClearChecks();
            smartRecognitionChecks();
            qrImportChecks();
            historyNamingChecks();
            otpReplacementChecks();
            historyManagementChecks();
            transferFileChecks();
            manualLoginMethodChecks();
            loginChecks();
            localAuthorizationChecks();
            dashboardRefreshChecks();
            loginRecoveryChecks("both");
            rotatingDocumentChecks("both");
            addAccountChecks();
            loginClipboardChecks();
            clearRepository(); main(() -> { click(R.id.nav_parse); click(R.id.clear_input); });
            result.putString("stream", "PASS: " + passed + " on-device checks; Keystore, encrypted persistence, corruption recovery, UI parsing, copies, history, lifecycle.\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable e) {
            result.putString("stream", "FAIL after " + passed + " checks: " + e + "\n" + android.util.Log.getStackTraceString(e));
            finish(Activity.RESULT_CANCELED, result);
        }
    }
    private void saveCapacityFixture(EncryptedHistoryStore store, AccountData data, boolean automatic) throws Exception {
        HistoryEntry replace = HistoryModel.replacement(store.load(), data, System.currentTimeMillis());
        store.saveConfirmed(data, automatic, null, "", null, replace);
    }
    private void storageChecks() throws Exception {
        Context context = getTargetContext();
        EncryptedHistoryStore store = new EncryptedHistoryStore(context, "acceptance-history.bin", "acceptance-history-v1");
        try {
            store.clear();
            KeyStore legacyKeys = KeyStore.getInstance("AndroidKeyStore"); legacyKeys.load(null);
            byte[] legacyPlain = legacyHistory();
            Files.write(store.file().toPath(), HistoryCipher.encrypt(legacyPlain, (javax.crypto.SecretKey) legacyKeys.getKey("acceptance-history-v1", null)));
            List<HistoryEntry> oldHistory = store.load();
            check(oldHistory.size() == 1 && oldHistory.get(0).password.equals(" *Legacy|Password* ") && oldHistory.get(0).otp.equals(OtpParameters.DEFAULT), "old encrypted v1 history still decrypts");
            try (AccountData uri = SmartParser.parse("otpauth://totp/Example:alice@example.com?secret=" + SECRET + "&issuer=Example&algorithm=SHA256&digits=8&period=60", null)) { store.record(uri, true); }
            List<HistoryEntry> upgraded = new EncryptedHistoryStore(context, "acceptance-history.bin", "acceptance-history-v1").load();
            check(upgraded.size() == 2 && upgraded.get(0).otp.equals(new OtpParameters("SHA256", 8, 60)) && upgraded.get(1).password.equals(" *Legacy|Password* "), "v1 migration preserves old record and new URI parameters");
            store.clear();
            for (int i = 0; i < 12; i++) try (AccountData data = AccountParser.parse("test" + i + "@example.com----SyntheticPassword" + i + "----" + SECRET, null)) { saveCapacityFixture(store, data, true); }
            List<HistoryEntry> entries = store.load();
            check(entries.size() == 10 && entries.get(0).account.equals("test11@example.com") && entries.get(9).account.equals("test2@example.com"), "persist ten newest records");
            String raw = new String(Files.readAllBytes(store.file().toPath()), StandardCharsets.UTF_8);
            check(!raw.contains("test11@example.com") && !raw.contains("SyntheticPassword") && !raw.contains(SECRET), "credentials not plaintext on disk");
            entries = new EncryptedHistoryStore(context, "acceptance-history.bin", "acceptance-history-v1").load();
            check(entries.get(0).password.equals("SyntheticPassword11"), "new store instance decrypts with Android Keystore");
            KeyStore keys = KeyStore.getInstance("AndroidKeyStore"); keys.load(null);
            check(keys.getKey("acceptance-history-v1", null).getEncoded() == null, "encryption key is not exportable");
            String id = entries.get(9).id;
            try (AccountData data = AccountParser.parse("test2@example.com----SyntheticPassword2----" + SECRET, null)) { store.record(data, true); }
            check(store.load().size() == 10 && store.load().get(0).id.equals(id), "duplicate updates same entry and moves to top");
            try (AccountData data = AccountParser.parse("manual@example.com|***Keep|Symbols***|" + SECRET, "|")) { saveCapacityFixture(store, data, false); }
            HistoryEntry manual = store.load().get(0);
            try (AccountData opened = manual.open()) {
                check(!manual.automatic && manual.firstSeparator.equals("|") && opened.password.equals("***Keep|Symbols***"), "manual mode and exact password restored");
            }
            check(manual.currentCode(59).equals("287082") && manual.currentCode(60).equals("359152"), "history code recalculates across rollover");
            store.rename(manual.id, "手工记录");
            HistoryEntry named = new EncryptedHistoryStore(context, "acceptance-history.bin", "acceptance-history-v1").load().get(0);
            check(named.name.equals("手工记录") && named.password.equals(manual.password) && named.currentCode(59).equals("287082"), "record name persists through real Keystore storage");
            check(!new String(Files.readAllBytes(store.file().toPath()), StandardCharsets.UTF_8).contains("手工记录"), "custom record name is encrypted on disk");
            if (Build.VERSION.SDK_INT >= 30) {
                File base = store.file(), saved = new File(base.getPath() + ".fixture");
                File obstruction = new File(base, "occupied");
                Files.move(base.toPath(), saved.toPath());
                boolean rejected = false;
                try {
                    Files.createDirectory(base.toPath());
                    Files.write(obstruction.toPath(), new byte[]{1});
                    try { store.clear(); } catch (java.io.IOException expected) { rejected = true; }
                    check(rejected && obstruction.isFile(), "AtomicFile rename failure is reported instead of claiming a successful clear");
                } finally {
                    Files.deleteIfExists(obstruction.toPath());
                    Files.deleteIfExists(base.toPath());
                    Files.move(saved.toPath(), base.toPath());
                }
                check(store.load().get(0).id.equals(named.id), "last committed history remains readable after a failed write");
            }
            byte[] corrupt = {1, 2, 3, 4, 5}; Files.write(store.file().toPath(), corrupt);
            boolean readFailed = false, writeFailed = false;
            try { store.load(); } catch (Exception expected) { readFailed = true; }
            try (AccountData data = AccountParser.parse("cannot-save@example.com----Password----" + SECRET, null)) {
                try { store.record(data, true); } catch (Exception expected) { writeFailed = true; }
            }
            check(readFailed && writeFailed && Arrays.equals(corrupt, Files.readAllBytes(store.file().toPath())), "unreadable history remains untouched");
            store.clear(); check(store.load().isEmpty(), "explicit clear recovers corrupt file");
        } finally {
            new AtomicFile(store.file()).delete();
            KeyStore keys = KeyStore.getInstance("AndroidKeyStore"); keys.load(null); keys.deleteEntry("acceptance-history-v1");
        }
    }
    private byte[] legacyHistory() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(0x41564D48); out.writeInt(1); out.writeInt(1);
            for (String value : new String[]{"6ef4828d-6abf-4abe-809e-7ff9f7a1e28a", "legacy@example.com", " *Legacy|Password* ", SECRET, "|", "|"}) {
                byte[] b = value.getBytes(StandardCharsets.UTF_8); out.writeInt(b.length); out.write(b);
            }
            out.writeBoolean(false); out.writeLong(1234);
        }
        return bytes.toByteArray();
    }

    private void smartRecognitionChecks() throws Exception {
        main(() -> {
            click(R.id.nav_parse); click(R.id.auto_mode);
            text(R.id.input).setText("gezd gnbv gy3t qojq gezd gnbv gy3t qojq"); click(R.id.parse);
            check(!activity.findViewById(R.id.copy_account).isEnabled() && !activity.findViewById(R.id.copy_password).isEnabled(), "pure key has no fabricated account or password");
            check(text(R.id.status).getText().toString().contains("纯 2FA 密钥"), "smart recognition identifies pure Base32 key");
            click(R.id.copy_all); check(clipboard().contains("2FA密钥：" + SECRET) && !clipboard().contains("账号：") && !clipboard().contains("密码："), "pure key copy all contains only real fields");
            click(R.id.copy_code); checkCurrentCode(clipboard(), "pure key current OTP");
        });
        waitFor(() -> repository.entries().size() == 1);
        check(repository.entries().get(0).kind == AccountData.Kind.SECRET, "pure key persists with correct type");
        if (preview) { main(() -> scrollFor(R.id.input).scrollTo(0, 0)); capture("preview-secret.png"); }
        main(() -> {
            click(R.id.nav_history);
            activity.findViewById(R.id.history_list).findViewWithTag("history-copy-4:").performClick(); check(clipboard().equals(SECRET), "pure key history copies secret");
            activity.findViewById(R.id.history_list).findViewWithTag("entry:" + repository.entries().get(0).id).performClick();
            check(text(R.id.input).getText().toString().equals(SECRET) && activity.findViewById(R.id.copy_code).isEnabled(), "pure key history restores recognized result");
        });
        String uri = "otpauth://totp/Example:alice+test%40example.com?secret=" + SECRET + "&issuer=Example&algorithm=SHA256&digits=8&period=60";
        OtpParameters custom = new OtpParameters("SHA256", 8, 60);
        main(() -> {
            text(R.id.input).setText(uri); click(R.id.parse);
            check(text(R.id.account).getText().toString().equals("alice+test@example.com") && text(R.id.issuer).getText().toString().equals("Example"), "URI label issuer and plus address parsed");
            check(!activity.findViewById(R.id.copy_password).isEnabled(), "URI has no fabricated password");
            check(text(R.id.otp_parameters).getText().toString().equals(custom.description()), "URI custom algorithm digits and period displayed");
            click(R.id.copy_code); checkCode(clipboard(), custom, "URI SHA256 eight-digit current OTP");
            click(R.id.copy_uri);
            try (AccountData parsed = SmartParser.parse(clipboard(), null)) {
                check(parsed.otp.equals(custom) && parsed.account.equals("alice+test@example.com"), "copy URI preserves metadata and custom parameters");
            }
        });
        waitFor(() -> repository.entries().size() == 2);
        check(repository.entries().get(0).otp.equals(custom), "asynchronous history save preserves URI parameters");
        if (preview) {
            main(() -> scrollFor(R.id.input).scrollTo(0, 0)); capture("preview-uri.png");
            main(() -> { ScrollView scroll = scrollFor(R.id.secret); scroll.scrollTo(0, scroll.getChildAt(0).getHeight()); }); capture("preview-uri-details.png");
        }
        recreateActivity();
        main(() -> {
            check(text(R.id.otp_parameters).getText().toString().equals(custom.description()), "URI parameters survive activity recreation");
            click(R.id.copy_code); checkCode(clipboard(), custom, "URI code remains correct after recreation");
            text(R.id.input).setText("otpauth://hotp/Alice?secret=" + SECRET + "&counter=0"); click(R.id.parse);
            check(text(R.id.status).getText().toString().contains("HOTP") && !activity.findViewById(R.id.copy_code).isEnabled(), "unsupported HOTP fails clearly and invalidates old result");
            click(R.id.nav_history);
            HistoryEntry entry = repository.entries().get(0);
            activity.findViewById(R.id.history_list).findViewWithTag("history-copy-2:" + entry.account).performClick(); checkCode(clipboard(), custom, "URI history computes custom OTP");
            activity.findViewById(R.id.history_list).findViewWithTag("history-copy-3:" + entry.account).performClick();
            check(clipboard().contains("发行方：Example") && !clipboard().contains("密码：") && !clipboard().contains(SECRET), "URI history group omits absent password and secret");
            activity.findViewById(R.id.history_list).findViewWithTag("entry:" + entry.id).performClick();
            check(text(R.id.otp_parameters).getText().toString().equals(custom.description()), "URI history restore retains parameters");
            click(R.id.parse);
        });
        waitFor(() -> repository.entries().get(0).otp.equals(custom));
        check(repository.entries().size() == 2, "restored URI reparses without duplicate history");
        main(() -> { text(R.id.input).setText("otpauth://totp/?secret=" + SECRET); click(R.id.parse); });
        waitFor(() -> repository.entries().size() == 3);
        main(() -> {
            check(!activity.findViewById(R.id.copy_account).isEnabled() && !activity.findViewById(R.id.copy_password).isEnabled(), "unnamed URI still generates code without fake fields");
            click(R.id.copy_code); checkCurrentCode(clipboard(), "unnamed URI uses standard defaults");
            click(R.id.nav_history);
        });
        if (preview) capture("preview-smart-history.png");
    }

    private void recreateActivity() throws Exception {
        MainActivity old = activity;
        CountDownLatch latch = new CountDownLatch(1); MainActivity[] next = {null};
        Application application = (Application) getTargetContext().getApplicationContext();
        Application.ActivityLifecycleCallbacks callback = new Application.ActivityLifecycleCallbacks() {
            public void onActivityCreated(Activity a, Bundle b) {}
            public void onActivityStarted(Activity a) {}
            public void onActivityResumed(Activity a) { if (a instanceof MainActivity && a != old) { next[0] = (MainActivity) a; latch.countDown(); } }
            public void onActivityPaused(Activity a) {}
            public void onActivityStopped(Activity a) {}
            public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            public void onActivityDestroyed(Activity a) {}
        };
        main(() -> { application.registerActivityLifecycleCallbacks(callback); old.recreate(); });
        if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("URI activity recreation timed out");
        activity = next[0]; main(() -> application.unregisterActivityLifecycleCallbacks(callback));
        waitForOnMain(() -> {
            AlertDialog replacement = replacementDialog();
            AlertDialog addition=visibleAddAccountDialog();
            return activity.hasWindowFocus() || (replacement != null && replacement.getWindow().getDecorView().hasWindowFocus())
                    || (addition!=null&&addition.getWindow().getDecorView().hasWindowFocus());
        });
    }
    private void pasteAndClearChecks() throws Exception {
        main(() -> {
            click(R.id.auto_mode);
            activity.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("synthetic QA record", "demo@example.com------Demo%_Password*-----" + SECRET));
            click(R.id.paste);
            check(text(R.id.account).getText().toString().equals("demo@example.com"), "paste and parse button");
        });
        waitFor(() -> repository.entries().get(0).account.equals("demo@example.com"));
        check(repository.entries().size() == 2, "paste duplicate remains deduplicated");
        if (preview) {
            main(() -> scrollFor(R.id.input).scrollTo(0, 0));
            capture("preview-main.png");
            main(() -> {
                ScrollView scroll = scrollFor(R.id.secret);
                scroll.scrollTo(0, scroll.getChildAt(0).getHeight());
                check(scroll.getScrollY() > 0, "login details reachable by scrolling");
            });
            capture("preview-details.png");
            main(() -> click(R.id.nav_history));
            capture("preview-history.png");
        }
        main(() -> {
            click(R.id.nav_parse); click(R.id.clear_input);
            check(!activity.findViewById(R.id.copy_code).isEnabled() && repository.entries().size() == 2, "clear current preserves history");
            click(R.id.nav_history);
            HistoryEntry entry = repository.entries().get(0);
            activity.findViewById(R.id.history_list).findViewWithTag("entry:" + entry.id).performClick();
            click(R.id.nav_history); click(R.id.clear_history);
        });
        clickDialog("取消");
        check(repository.entries().size() == 2, "cancel clear history preserves records");
        main(() -> click(R.id.clear_history));
        clickDialog("清空历史");
        waitFor(() -> repository.entries().isEmpty());
        main(() -> {
            click(R.id.nav_parse);
            check(!activity.findViewById(R.id.copy_code).isEnabled(), "confirmed history clear invalidates restored credentials");
        });
        clearHistoryLifecycleChecks();
    }

    private void clearHistoryLifecycleChecks() throws Exception {
        java.lang.reflect.Field storeField = HistoryRepository.class.getDeclaredField("store");
        storeField.setAccessible(true);
        EncryptedHistoryStore store = (EncryptedHistoryStore) storeField.get(repository);
        String record = "clear-lifecycle@example.com----Synthetic----" + SECRET;
        openClearDialogForSavedRecord(record);

        MainActivity page = activity;
        Application app = page.getApplication();
        CountDownLatch stopped = new CountDownLatch(1), resumed = new CountDownLatch(1);
        Application.ActivityLifecycleCallbacks observer = new Application.ActivityLifecycleCallbacks() {
            public void onActivityCreated(Activity a, Bundle state) {}
            public void onActivityStarted(Activity a) {}
            public void onActivityResumed(Activity a) { if (a == page && stopped.getCount() == 0) resumed.countDown(); }
            public void onActivityPaused(Activity a) {}
            public void onActivityStopped(Activity a) { if (a == page) stopped.countDown(); }
            public void onActivitySaveInstanceState(Activity a, Bundle state) {}
            public void onActivityDestroyed(Activity a) {}
        };
        main(() -> app.registerActivityLifecycleCallbacks(observer));
        try {
            // clear() uses this monitor on the repository worker. Let Android actually stop the Activity before the write.
            synchronized (store) {
                clickDialog("清空历史");
                main(() -> check(page.moveTaskToBack(true), "confirmed clear moves the QA task to the background"));
                check(stopped.await(10, TimeUnit.SECONDS), "clear is still pending when the Activity stops listening");
            }
            waitFor(() -> repository.entries().isEmpty());
            main(() -> check("历史记录已清空".contentEquals(text(R.id.status).getText()) && resumed.getCount() == 1,
                    "the successful clear callback reached the stopped Activity"));
        } finally {
            try {
                if (stopped.getCount() == 0) {
                    ComponentName component = new ComponentName(page, MainActivity.class);
                    try (BufferedReader output = new BufferedReader(new InputStreamReader(new ParcelFileDescriptor.AutoCloseInputStream(
                            getUiAutomation().executeShellCommand("am start -n " + component.flattenToString())), StandardCharsets.UTF_8))) {
                        while (output.readLine() != null) { /* Wait for the launch command to finish. */ }
                    }
                    check(resumed.await(10, TimeUnit.SECONDS), "the original QA Activity resumes");
                }
            } finally { main(() -> app.unregisterActivityLifecycleCallbacks(observer)); }
        }
        main(() -> {
            click(R.id.nav_parse);
            check(text(R.id.input).length() == 0 && "等待解析".contentEquals(text(R.id.secret).getText()),
                    "returning to the cleared record shows no input or credentials");
            for (int id : new int[]{R.id.copy_account, R.id.copy_password, R.id.copy_secret, R.id.copy_code,
                    R.id.copy_issuer, R.id.copy_uri, R.id.copy_all, R.id.replace_otp})
                check(!page.findViewById(id).isEnabled(), "cleared record disables " + page.getResources().getResourceEntryName(id));
        });

        openClearDialogForSavedRecord(record);
        synchronized (store) {
            clickDialog("清空历史");
            recreateActivity();
        }
        waitFor(() -> repository.entries().isEmpty());
        main(() -> {
            click(R.id.nav_parse);
            check(text(R.id.input).length() == 0 && !activity.findViewById(R.id.copy_code).isEnabled(),
                    "a recreated Activity clears its restored selection when the pending clear completes");
        });

        openClearDialogForSavedRecord(record);
        String draft = "unfinished local draft";
        synchronized (store) {
            clickDialog("清空历史");
            main(() -> { click(R.id.nav_parse); text(R.id.input).setText(draft); });
            recreateActivity();
        }
        waitFor(() -> repository.entries().isEmpty());
        main(() -> check(draft.contentEquals(text(R.id.input).getText()) && !activity.findViewById(R.id.copy_code).isEnabled(),
                "a manual draft entered before clear finishes survives Activity recreation"));

        List<HistoryEntry> pinned = new ArrayList<>();
        for (int i = 0; i < HistoryModel.LIMIT; i++) {
            try (AccountData data = SmartParser.parse("pin" + i + "@example.com----Synthetic----" + SECRET, null)) {
                pinned.add(HistoryEntry.fromData(UUID.randomUUID().toString(), data, true, System.currentTimeMillis()).withManagement(0, true));
            }
        }
        main(() -> repository.importEntries(pinned, null));
        waitFor(() -> repository.entries().size() == pinned.size());
        main(() -> {
            text(R.id.input).setText(record); click(R.id.parse);
            check(text(R.id.status).getText().toString().contains("均已置顶"), "valid parse remains unsaved when history is full of pins");
            click(R.id.nav_history); click(R.id.clear_history);
        });
        clickDialog("清空历史");
        waitFor(() -> repository.entries().isEmpty());
        main(() -> {
            click(R.id.nav_parse);
            check(record.contentEquals(text(R.id.input).getText()) && SECRET.contentEquals(text(R.id.secret).getText())
                            && activity.findViewById(R.id.copy_code).isEnabled() && !activity.findViewById(R.id.replace_otp).isEnabled(),
                    "clearing other records preserves the unsaved result and its copy action");
            click(R.id.clear_input);
        });
    }

    private void openClearDialogForSavedRecord(String record) throws Exception {
        main(() -> { text(R.id.input).setText(record); click(R.id.parse); });
        waitFor(() -> repository.entries().size() == 1);
        main(() -> {
            check(activity.findViewById(R.id.replace_otp).isEnabled(), "current result is bound to its saved record before clear");
            click(R.id.nav_history); click(R.id.clear_history);
        });
    }
    private ScrollView scrollFor(int id) {
        ViewParent parent = activity.findViewById(id).getParent();
        while (!(parent instanceof ScrollView)) parent = parent.getParent();
        return (ScrollView) parent;
    }
    private void clickDialog(String label) throws Exception {
        waitForIdleSync();
        UiAutomation automation = getUiAutomation();
        final android.view.accessibility.AccessibilityNodeInfo[] button = {null};
        waitFor(() -> {
            android.view.accessibility.AccessibilityNodeInfo root = automation.getRootInActiveWindow();
            if (root == null) return false;
            for (android.view.accessibility.AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(label)) {
                if (label.equals(String.valueOf(node.getText())) && node.isEnabled() && node.isClickable()) { button[0] = node; return true; }
            }
            return false;
        });
        if (!button[0].performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) throw new AssertionError("dialog click failed: " + label);
        waitForIdleSync();
    }
    private void capture(String name) throws Exception {
        waitForIdleSync();
        boolean[] protectedWindow = {false};
        main(() -> protectedWindow[0] = (activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0);
        if (protectedWindow[0]) {
            Bundle message = new Bundle(); message.putString("stream", "Preview skipped: secure window protection remains enabled.\n");
            sendStatus(0, message); return;
        }
        CountDownLatch settled = new CountDownLatch(1);
        main(() -> activity.getWindow().getDecorView().postOnAnimation(() -> activity.getWindow().getDecorView().postOnAnimation(settled::countDown)));
        if (!settled.await(5, TimeUnit.SECONDS)) throw new AssertionError("window did not submit frames");
        // Copy only our application's Window; never capture a different app after instrumentation exits.
        Bitmap[] bitmap = {null}; int[] status = {-1}; CountDownLatch captured = new CountDownLatch(1);
        main(() -> {
            View decor = activity.getWindow().getDecorView();
            bitmap[0] = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
            PixelCopy.request(activity.getWindow(), bitmap[0], value -> { status[0] = value; captured.countDown(); }, new Handler(Looper.getMainLooper()));
        });
        if (!captured.await(5, TimeUnit.SECONDS) || status[0] != PixelCopy.SUCCESS) throw new AssertionError("window capture failed: " + status[0]);
        File directory = new File(getTargetContext().getExternalFilesDir(null), "screenshots");
        if (!directory.exists() && !directory.mkdirs()) throw new AssertionError("cannot create screenshot directory");
        try (FileOutputStream out = new FileOutputStream(new File(directory, name))) { bitmap[0].compress(Bitmap.CompressFormat.PNG, 100, out); }
        finally { bitmap[0].recycle(); }
    }

    private void uiChecks() throws Exception {
        main(() -> { text(R.id.input).setText("demo@example.com------Demo%_Password*-----" + SECRET); click(R.id.parse); });
        waitFor(() -> repository.entries().size() == 1);
        main(() -> {
            check(text(R.id.account).getText().toString().equals("demo@example.com"), "UI account result");
            check(text(R.id.password).getText().toString().equals("Demo%_Password*"), "UI preserves trailing password symbol");
            check(text(R.id.password).getTransformationMethod() != null, "password concealed by default");
            click(R.id.show_password); check(text(R.id.password).getTransformationMethod() == null, "show password toggle");
            click(R.id.copy_account); check(clipboard().equals("demo@example.com"), "copy account");
            click(R.id.copy_password); check(clipboard().equals("Demo%_Password*"), "copy exact password");
            click(R.id.copy_secret); check(clipboard().equals(SECRET), "copy secret");
            click(R.id.copy_code); checkCurrentCode(clipboard(), "copy current six-digit code");
            PersistableBundle extras = activity.getSystemService(ClipboardManager.class).getPrimaryClipDescription().getExtras();
            check(extras != null && extras.getBoolean("android.content.extra.IS_SENSITIVE"), "sensitive clipboard preview protection enabled");
            click(R.id.copy_all); check(clipboard().contains("2FA密钥：" + SECRET) && clipboard().contains("密码：Demo%_Password*"), "copy all includes secret and exact password");
            text(R.id.input).append("x");
            check(!activity.findViewById(R.id.copy_code).isEnabled() && text(R.id.code).getText().toString().equals("--- ---"), "editing invalidates old results");
            click(R.id.parse); check(text(R.id.status).getText().toString().contains("密钥"), "invalid input reports error");
        });
        check(repository.entries().size() == 1, "invalid input not stored");
        main(() -> {
            click(R.id.manual_mode); text(R.id.manual_separator).setText("|");
            text(R.id.input).setText("manual@example.com|***Keep|Symbols***|" + SECRET); click(R.id.parse);
        });
        waitFor(() -> repository.entries().size() == 2);
        main(() -> {
            text(R.id.manual_separator).setText("::"); check(!activity.findViewById(R.id.copy_all).isEnabled(), "changing manual delimiter invalidates results");
            click(R.id.nav_history);
            View group = activity.findViewById(R.id.history_list).findViewWithTag("history-copy-3:manual@example.com"); group.performClick();
            check(clipboard().startsWith("账号：manual@example.com\n密码：***Keep|Symbols***\n验证码：") && !clipboard().contains(SECRET), "history group contains three fields without secret");
            View otp = activity.findViewById(R.id.history_list).findViewWithTag("history-copy-2:manual@example.com"); otp.performClick(); checkCurrentCode(clipboard(), "history quick-copy current OTP");
            HistoryEntry entry = repository.entries().get(0);
            View row = activity.findViewById(R.id.history_list).findViewWithTag("entry:" + entry.id); row.performClick();
            check(text(R.id.password).getText().toString().equals("***Keep|Symbols***") && text(R.id.manual_separator).getText().toString().equals("|"), "history click restores exact fields and manual mode");
            click(R.id.auto_mode); check(!activity.findViewById(R.id.copy_code).isEnabled(), "mode switch invalidates result");
            click(R.id.nav_history);
            activity.findViewById(R.id.history_list).findViewWithTag("entry:" + entry.id).performClick();
        });
        // Real Activity recreation retains only an in-memory session; no credentials in a Bundle.
        MainActivity old = activity;
        CountDownLatch recreated = new CountDownLatch(1);
        final MainActivity[] resumed = {null};
        Application application = (Application) getTargetContext().getApplicationContext();
        Application.ActivityLifecycleCallbacks callback = new Application.ActivityLifecycleCallbacks() {
            public void onActivityCreated(Activity a, Bundle b) {}
            public void onActivityStarted(Activity a) {}
            public void onActivityResumed(Activity a) {
                if (a instanceof MainActivity && a != old) { resumed[0] = (MainActivity) a; recreated.countDown(); }
            }
            public void onActivityPaused(Activity a) {}
            public void onActivityStopped(Activity a) {}
            public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            public void onActivityDestroyed(Activity a) {}
        };
        main(() -> { application.registerActivityLifecycleCallbacks(callback); old.recreate(); });
        if (!recreated.await(10, TimeUnit.SECONDS)) throw new AssertionError("activity did not recreate");
        activity = resumed[0];
        main(() -> {
            application.unregisterActivityLifecycleCallbacks(callback);
            check(text(R.id.password).getText().toString().equals("***Keep|Symbols***") && text(R.id.password).getTransformationMethod() != null, "in-memory result survives recreation with password concealed");
        });
        check(repository.entries().size() == 2, "history survives activity recreation");
        main(() -> { click(R.id.nav_history); HistoryEntry entry = repository.entries().get(0); activity.findViewById(R.id.history_list).findViewWithTag("entry:" + entry.id).performClick(); });
    }
    private File qrFixture(String content) throws Exception {
        File directory = new File(getTargetContext().getCacheDir(), "qr-photos"); directory.mkdirs();
        File file = File.createTempFile("upload-fixture-", ".png", directory);
        BitMatrix matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 600, 600);
        int[] pixels = new int[600 * 600];
        for (int y = 0; y < 600; y++) for (int x = 0; x < 600; x++) pixels[y * 600 + x] = matrix.get(x, y) ? 0xff000000 : 0xffffffff;
        Bitmap bitmap = Bitmap.createBitmap(pixels, 600, 600, Bitmap.Config.ARGB_8888);
        try (FileOutputStream out = new FileOutputStream(file)) { bitmap.compress(Bitmap.CompressFormat.PNG, 100, out); }
        finally { bitmap.recycle(); }
        return file;
    }
    private void qrImportChecks() throws Exception {
        clearRepository();
        AtomicInteger qrWindows = new AtomicInteger(), unprotectedWindows = new AtomicInteger();
        Application application = (Application) getTargetContext().getApplicationContext();
        Application.ActivityLifecycleCallbacks privacyObserver = new Application.ActivityLifecycleCallbacks() {
            private void inspect(Activity a) {
                if (a instanceof QrImportActivity) {
                    qrWindows.incrementAndGet();
                    if ((a.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) == 0) unprotectedWindows.incrementAndGet();
                }
            }
            public void onActivityCreated(Activity a, Bundle b) {}
            public void onActivityPostCreated(Activity a, Bundle b) { inspect(a); }
            public void onActivityStarted(Activity a) { if (Build.VERSION.SDK_INT < 29) inspect(a); }
            public void onActivityResumed(Activity a) {}
            public void onActivityPaused(Activity a) {}
            public void onActivityStopped(Activity a) {}
            public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            public void onActivityDestroyed(Activity a) {}
        };
        main(() -> application.registerActivityLifecycleCallbacks(privacyObserver));
        main(() -> {
            click(R.id.nav_parse);
            check(activity.findViewById(R.id.qr_photo).isEnabled() && activity.findViewById(R.id.qr_upload).isEnabled(), "both QR import actions available");
            check((activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0, "main window blocks screenshots and recordings");
            check(BuildConfig.VERSION_NAME.equals("1.11.0-qa") && BuildConfig.VERSION_CODE == 11100, "Android synchronized version 1.11.0");
        });
        String uploadText = "otpauth://totp/Upload:uploaded%40example.com?secret=" + SECRET + "&issuer=Upload&algorithm=SHA256&digits=8&period=60";
        File upload = qrFixture(uploadText);
        AtomicBoolean uploadCalled = new AtomicBoolean();
        ActivityMonitor uploadMonitor = new ActivityMonitor() {
            @Override public ActivityResult onStartActivity(Intent intent) {
                if (!Intent.ACTION_OPEN_DOCUMENT.equals(intent.getAction())) return null;
                uploadCalled.set(true);
                Uri uri = FileProvider.getUriForFile(getTargetContext(), getTargetContext().getPackageName() + ".qr-photos", upload);
                return new ActivityResult(Activity.RESULT_OK, new Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
            }
        };
        addMonitor(uploadMonitor);
        try {
            main(() -> { click(R.id.manual_mode); click(R.id.qr_upload); });
            waitFor(() -> uploadCalled.get() && text(R.id.account).getText().toString().equals("uploaded@example.com"));
            waitFor(() -> repository.entries().size() == 1);
            waitForOnMain(() -> activity.hasWindowFocus());
            main(() -> {
                check(uploadCalled.get(), "upload uses system image picker result");
                check(text(R.id.otp_parameters).getText().toString().contains("SHA256") && text(R.id.code).getText().toString().replace(" ", "").length() == 8, "uploaded QR keeps custom OTP settings");
                click(R.id.copy_code); checkCode(clipboard(), new OtpParameters("SHA256", 8, 60), "uploaded QR current OTP");
            });
            check(repository.entries().get(0).account.equals("uploaded@example.com"), "uploaded QR saved to encrypted history");
            main(() -> check((activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0, "QR import keeps main-window capture protection"));
        } finally { removeMonitor(uploadMonitor); upload.delete(); }

        File camera = qrFixture("otpauth://totp/Camera:photo%40example.com?secret=" + SECRET + "&issuer=Camera");
        AtomicBoolean cameraCalled = new AtomicBoolean(); AtomicReference<Throwable> cameraFailure = new AtomicReference<>();
        AtomicReference<Uri> outputUri = new AtomicReference<>();
        ActivityMonitor cameraMonitor = new ActivityMonitor() {
            @Override public ActivityResult onStartActivity(Intent intent) {
                if (!MediaStore.ACTION_IMAGE_CAPTURE.equals(intent.getAction())) return null;
                try {
                    Uri output = IntentCompat.getParcelableExtra(intent, MediaStore.EXTRA_OUTPUT, Uri.class); outputUri.set(output);
                    if (output == null || !"content".equals(output.getScheme()) || (intent.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0)
                        throw new AssertionError("camera output URI grant missing");
                    try (java.io.InputStream in = Files.newInputStream(camera.toPath()); java.io.OutputStream out = getTargetContext().getContentResolver().openOutputStream(output)) {
                        byte[] buffer = new byte[8192]; int count; while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                    }
                    cameraCalled.set(true); return new ActivityResult(Activity.RESULT_OK, null);
                } catch (Throwable error) { cameraFailure.set(error); return new ActivityResult(Activity.RESULT_CANCELED, null); }
            }
        };
        addMonitor(cameraMonitor);
        try {
            main(() -> click(R.id.qr_photo));
            waitFor(() -> cameraFailure.get() != null || (cameraCalled.get() && text(R.id.account).getText().toString().equals("photo@example.com")));
            if (cameraFailure.get() != null) throw new AssertionError(cameraFailure.get());
            waitFor(() -> repository.entries().size() == 2);
            waitForOnMain(() -> activity.hasWindowFocus());
            check(cameraCalled.get() && outputUri.get() != null, "photo capture reads full-resolution output URI");
            main(() -> { click(R.id.copy_code); checkCurrentCode(clipboard(), "photo QR current OTP"); });
            check(repository.entries().get(0).account.equals("photo@example.com"), "photo QR saved to encrypted history");
        } finally { removeMonitor(cameraMonitor); camera.delete(); }

        ActivityMonitor cancelled = new ActivityMonitor() {
            @Override public ActivityResult onStartActivity(Intent intent) {
                return Intent.ACTION_OPEN_DOCUMENT.equals(intent.getAction()) || MediaStore.ACTION_IMAGE_CAPTURE.equals(intent.getAction()) ?
                        new ActivityResult(Activity.RESULT_CANCELED, null) : null;
            }
        };
        addMonitor(cancelled);
        try {
            main(() -> click(R.id.qr_upload)); waitForIdleSync();
            main(() -> check(text(R.id.account).getText().toString().equals("photo@example.com") && activity.findViewById(R.id.copy_code).isEnabled(), "cancelled upload preserves current result"));
            main(() -> click(R.id.qr_photo)); waitForIdleSync();
            main(() -> check(text(R.id.account).getText().toString().equals("photo@example.com") && activity.findViewById(R.id.copy_code).isEnabled(), "cancelled photo preserves current result"));
        } finally { removeMonitor(cancelled); }

        File invalid = qrFixture("https://example.com/not-an-authenticator");
        ActivityMonitor invalidMonitor = new ActivityMonitor() {
            @Override public ActivityResult onStartActivity(Intent intent) {
                if (!Intent.ACTION_OPEN_DOCUMENT.equals(intent.getAction())) return null;
                return new ActivityResult(Activity.RESULT_OK, new Intent().setData(FileProvider.getUriForFile(getTargetContext(), getTargetContext().getPackageName() + ".qr-photos", invalid)));
            }
        };
        addMonitor(invalidMonitor);
        try {
            main(() -> click(R.id.qr_upload));
            waitFor(() -> text(R.id.status).getText().toString().contains("二维码内容不是支持"));
            main(() -> check(!activity.findViewById(R.id.copy_code).isEnabled(), "non-2FA QR clears stale copy actions"));
            check(repository.entries().size() == 2, "failed QR import does not alter history");
        } finally { removeMonitor(invalidMonitor); invalid.delete(); }
        main(() -> {
            application.unregisterActivityLifecycleCallbacks(privacyObserver);
            check(qrWindows.get() >= (Build.VERSION.SDK_INT >= 29 ? 5 : 2) && unprotectedWindows.get() == 0, "all observed photo and upload windows use capture protection");
            AlertDialog dialog = PrivacyProtection.show(new AlertDialog.Builder(activity).setTitle("保护检查").setMessage("Synthetic test content"));
            try { check((dialog.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0, "dialog windows also block capture"); }
            finally { dialog.dismiss(); }
        });
    }
    private AlertDialog namingDialog() {
        try {
            java.lang.reflect.Field field = MainActivity.class.getDeclaredField("namingDialog"); field.setAccessible(true);
            return (AlertDialog) field.get(activity);
        } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }
    private HistoryEntry namedEntry(String id) {
        for (HistoryEntry entry : repository.entries()) if (entry.id.equals(id)) return entry;
        throw new AssertionError("QA history entry missing");
    }
    private boolean hasText(View view, String value) {
        if (view instanceof TextView text && value.contentEquals(text.getText())) return true;
        if (view instanceof android.view.ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) if (hasText(group.getChildAt(i), value)) return true;
        return false;
    }
    private void historyNamingChecks() throws Exception {
        HistoryEntry original = repository.entries().get(1); String id = original.id;
        String firstId = repository.entries().get(0).id;
        main(() -> {
            click(R.id.nav_history);
            View rename = activity.findViewById(R.id.history_list).findViewWithTag("history-name:" + id);
            check(rename != null && rename.performClick(), "history record has naming action");
            AlertDialog dialog = namingDialog();
            check(dialog != null && (dialog.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0, "name editor preserves capture protection");
            ((EditText) dialog.findViewById(R.id.history_name_input)).setText("  工作邮箱  ");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        waitFor(() -> namedEntry(id).name.equals("工作邮箱"));
        main(() -> {
            check(hasText(activity.findViewById(R.id.history_list), "工作邮箱"), "history list shows custom name");
            check(hasText(activity.findViewById(R.id.history_list), original.defaultDisplayName()), "named record still shows original identity");
            check(repository.entries().get(0).id.equals(firstId) && namedEntry(id).recognizedAt == original.recognizedAt, "naming preserves ordering and recognized time");
        });
        HistoryEntry reopened = new EncryptedHistoryStore(getTargetContext()).load().get(1);
        check(reopened.name.equals("工作邮箱") && reopened.originalText().equals(original.originalText()), "reopened history retains name and exact OTP parameters");
        main(() -> {
            activity.findViewById(R.id.history_list).findViewWithTag("entry:" + id).performClick();
            check(text(R.id.account).getText().toString().equals(original.account), "named history restores account rather than label");
            click(R.id.parse);
        });
        waitFor(() -> repository.entries().get(0).id.equals(id));
        check(namedEntry(id).name.equals("工作邮箱") && repository.entries().size() == 2, "re-recognition retains custom name without duplicate");
        main(() -> {
            click(R.id.nav_history);
            activity.findViewById(R.id.history_list).findViewWithTag("history-name:" + id).performClick();
            ((EditText)namingDialog().findViewById(R.id.history_name_input)).setText("");
            namingDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        waitFor(() -> namedEntry(id).name.isEmpty());
        check(namedEntry(id).displayName().equals(namedEntry(id).defaultDisplayName()), "empty name restores automatic history title");
        main(() -> {
            activity.findViewById(R.id.history_list).findViewWithTag("history-name:" + id).performClick();
            ((EditText)namingDialog().findViewById(R.id.history_name_input)).setText("不保存的名称");
            namingDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            check(namedEntry(id).name.isEmpty(), "cancelled name editor does not save draft");
        });
    }
    private AlertDialog replacementDialog() {
        try {
            java.lang.reflect.Field field = MainActivity.class.getDeclaredField("replacementEditor");
            field.setAccessible(true);
            OtpReplacementEditor editor = (OtpReplacementEditor) field.get(activity);
            return editor == null ? null : editor.dialog;
        }
        catch (Exception error) { throw new AssertionError(error); }
    }
    private void otpReplacementChecks() throws Exception {
        clearRepository(); final String nextSecret = "JBSWY3DPEHPK3PXP";
        final String uri = "otpauth://totp/New:ignored@example.com?secret=" + nextSecret + "&issuer=New&algorithm=SHA256&digits=8&period=60";
        main(() -> { click(R.id.nav_parse); click(R.id.manual_mode); ((EditText)activity.findViewById(R.id.manual_separator)).setText("|");
            ((EditText)activity.findViewById(R.id.input)).setText("keep@example.com| *Pass|word* |" + SECRET); click(R.id.parse); });
        waitFor(() -> repository.entries().size() == 1);
        HistoryEntry original = repository.entries().get(0); CountDownLatch named = new CountDownLatch(1);
        main(() -> repository.rename(original.id, "工作邮箱", ok -> named.countDown()));
        if (!named.await(10, TimeUnit.SECONDS)) throw new AssertionError("QA rename timeout");
        main(() -> {
            check(activity.findViewById(R.id.replace_otp).isEnabled(), "replacement action available for saved record"); click(R.id.replace_otp);
            AlertDialog dialog = replacementDialog();
            check((dialog.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0, "replacement dialog preserves capture protection");
            check(!dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled(), "empty replacement cannot save");
            check(hasText(dialog.getWindow().getDecorView(), "纯密钥沿用当前参数；URI 采用新参数。"),
                    "empty replacement explains the distinction between a bare secret and a URI");
        });
        waitForOnMain(() -> replacementDialog().getWindow().getDecorView().hasWindowFocus());
        main(() -> {
            AlertDialog dialog = replacementDialog();
            dialog.findViewById(R.id.replace_otp_old_copy).performClick(); checkCurrentCode(clipboard(), "replacement copies current old OTP");
            check(activity.getSystemService(ClipboardManager.class).getPrimaryClipDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"), "replacement copied OTP is marked sensitive");
            ((EditText)dialog.findViewById(R.id.replace_otp_input)).setText("invalid-key");
            check(!dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled(), "invalid replacement disables saving");
            activity.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("synthetic replacement", nextSecret));
            dialog.findViewById(R.id.replace_otp_paste).performClick();
            check(((EditText)dialog.findViewById(R.id.replace_otp_input)).getText().toString().equals(nextSecret) && dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled(), "paste new key previews replacement");
            // Select a period that puts the actual device clock at RFC 4226 counter 1.
            // Its SHA1 test key yields 287082 (six digits) and 94287082 (eight).
            long now = Totp.now();
            long period = now - now / 4;
            String vector = "otpauth://totp/QA?secret=" + SECRET + "&algorithm=SHA1&period=" + period;
            EditText draft = dialog.findViewById(R.id.replace_otp_input);
            TextView previewCode = dialog.findViewById(R.id.replace_otp_code);
            draft.setText(vector + "&digits=6");
            check("287 082".contentEquals(previewCode.getText()), "six-digit replacement preview displays the exact two groups");
            draft.setText(vector + "&digits=8");
            check("9428 7082".contentEquals(previewCode.getText()), "eight-digit replacement preview displays the exact two groups");
            ((EditText)dialog.findViewById(R.id.replace_otp_input)).setText(uri);
            check(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled() && ((TextView)dialog.findViewById(R.id.replace_otp_code)).getText().toString().replace(" ", "").length() == 8, "replacement previews eight digit new OTP");
            dialog.findViewById(R.id.replace_otp_copy).performClick();
            byte[] key = Base32.decode(nextSecret); String copied = clipboard();
            check(copied.equals(Totp.generate(key, Totp.now(), new OtpParameters("SHA256",8,60))) || copied.equals(Totp.generate(key, Totp.now()-1, new OtpParameters("SHA256",8,60))), "new OTP copy uses replacement key and parameters"); Arrays.fill(key,(byte)0);
            check(repository.entries().get(0).secret.equals(SECRET), "preview does not persist replacement");
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            check(repository.entries().get(0).secret.equals(SECRET), "cancel replacement preserves old record"); click(R.id.replace_otp);
        });
        File image = qrFixture(uri); AtomicBoolean uploaded = new AtomicBoolean();
        ActivityMonitor monitor = new ActivityMonitor() {
            @Override public ActivityResult onStartActivity(Intent intent) {
                if (!Intent.ACTION_OPEN_DOCUMENT.equals(intent.getAction())) return null; uploaded.set(true);
                Uri file = FileProvider.getUriForFile(getTargetContext(), getTargetContext().getPackageName()+".qr-photos", image);
                return new ActivityResult(Activity.RESULT_OK, new Intent().setData(file).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
            }
        }; addMonitor(monitor);
        try {
            main(() -> replacementDialog().findViewById(R.id.replace_otp_upload).performClick());
            waitFor(() -> uploaded.get() && ((EditText)replacementDialog().findViewById(R.id.replace_otp_input)).getText().toString().equals(uri));
            main(() -> check(uploaded.get() && replacementDialog().getButton(AlertDialog.BUTTON_POSITIVE).isEnabled(), "replacement QR upload returns into draft without changing account"));
            main(() -> {
                try {
                    Object retained = activity.onRetainNonConfigurationInstance(); java.lang.reflect.Field field = retained.getClass().getDeclaredField("replacement"); field.setAccessible(true);
                    check(field.get(retained) != null, "replacement draft available for configuration retention");
                } catch (Exception error) { throw new AssertionError(error); }
            });
            recreateActivity();
            main(() -> {
                activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                check(((EditText)replacementDialog().findViewById(R.id.replace_otp_input)).getText().toString().equals(uri), "replacement draft survives activity recreation in memory");
                replacementDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            });
            waitFor(() -> repository.entries().get(0).secret.equals(nextSecret));
            main(() -> {
                HistoryEntry changed = repository.entries().get(0);
                check(changed.id.equals(original.id) && changed.account.equals(original.account) && changed.password.equals(original.password) && changed.name.equals("工作邮箱"), "replacement preserves record identity credentials and custom name");
                check(changed.recognizedAt == original.recognizedAt && repository.entries().size() == 1, "replacement preserves timestamp position and count");
                check(text(R.id.account).getText().toString().equals("keep@example.com") && text(R.id.password).getText().toString().equals(" *Pass|word* ") && text(R.id.otp_parameters).getText().toString().contains("SHA256"), "saved replacement refreshes current credentials and parameters");
                click(R.id.parse);
            });
            waitForOnMain(() -> repository.entries().size() == 1 && !repository.failed()
                    && activity.findViewById(R.id.replace_otp).isEnabled());
            HistoryEntry disk = new EncryptedHistoryStore(getTargetContext()).load().get(0);
            check(disk.secret.equals(nextSecret) && disk.otp.digits == 8 && disk.name.equals("工作邮箱"), "replacement survives encrypted reload and re-recognition");
        } finally { removeMonitor(monitor); image.delete(); }
        AtomicBoolean photoCalled = new AtomicBoolean();
        ActivityMonitor photo = new ActivityMonitor() { @Override public ActivityResult onStartActivity(Intent intent) {
            if (!MediaStore.ACTION_IMAGE_CAPTURE.equals(intent.getAction())) return null; photoCalled.set(true); return new ActivityResult(Activity.RESULT_CANCELED, null);
        }}; addMonitor(photo);
        try {
            AtomicReference<AlertDialog> cameraOwner = new AtomicReference<>();
            main(() -> {
                click(R.id.replace_otp);
                cameraOwner.set(replacementDialog());
            });
            AlertDialog owner = cameraOwner.get();
            BooleanSupplier dialogFocused = () -> owner.isShowing() && owner.getWindow().getDecorView().hasWindowFocus();
            waitForOnMain(dialogFocused);
            main(() -> owner.findViewById(R.id.replace_otp_photo).performClick());
            waitFor(photoCalled::get);
            waitForOnMain(dialogFocused);
            main(() -> {
                check(replacementDialog() == owner && owner.isShowing() && repository.entries().get(0).secret.equals(nextSecret),
                        "cancelled replacement camera retains dialog and saved record");
                replacementDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            });
        } finally { removeMonitor(photo); }
    }

    private void waitForOnMain(BooleanSupplier condition) throws Exception {
        AtomicBoolean ready = new AtomicBoolean();
        waitFor(() -> {
            runOnMainSync(() -> ready.set(condition.getAsBoolean()));
            return ready.get();
        });
    }

    private void historyManagementChecks() throws Exception {
        clearRepository();
        main(() -> { click(R.id.nav_parse); click(R.id.auto_mode); text(R.id.input).setText("pinned@example.com----Demo----" + SECRET); click(R.id.parse); });
        waitFor(() -> repository.entries().size() == 1);
        String pinnedId = repository.entries().get(0).id;
        CountDownLatch pin = new CountDownLatch(1); main(() -> repository.manage(pinnedId, null, true, ok -> pin.countDown()));
        check(pin.await(10, TimeUnit.SECONDS) && repository.find(pinnedId).pinned, "pin persists through serial encrypted storage");
        AtomicReference<RetentionPeriod> expiry = new AtomicReference<>();
        for (int selection = 0; selection < 5; selection++) {
            final int selectedUnit = selection;
            main(() -> {
                AlertDialog dialog = ExpirationEditor.show(activity, null, 0, false, expiry::set);
                CheckBox enabled = dialog.getWindow().getDecorView().findViewWithTag("expiry-enabled");
                if (selectedUnit == 0) {
                    check((dialog.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0, "expiry dialog is protected");
                    check(!enabled.isChecked(), "expiry defaults to permanent");
                }
                enabled.setChecked(true);
                EditText amount = dialog.getWindow().getDecorView().findViewWithTag("expiry-amount");
                Spinner unit = dialog.getWindow().getDecorView().findViewWithTag("expiry-unit");
                if (selectedUnit == 0) {
                    for (String invalid : new String[]{"", "0", "-1", "1.5", "1000000", "abc"}) {
                        amount.setText(invalid); dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                        check(dialog.isShowing() && expiry.get() == null, "invalid duration cannot close editor: " + invalid);
                    }
                    amount.setText("999999"); unit.setSelection(4); dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                    check(dialog.isShowing() && expiry.get() == null, "excessive duration is rejected in editor");
                }
                amount.setText("2"); unit.setSelection(selectedUnit); dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                check(!dialog.isShowing() && expiry.get().amount == 2 && expiry.get().unit == selectedUnit, "duration UI accepts unit " + selectedUnit);
            });
        }
        AtomicReference<AlertDialog> pickerOwner = new AtomicReference<>();
        main(() -> {
            AlertDialog dialog = ExpirationEditor.show(activity, RetentionPeriod.parse("3", 1), 0, false, value -> { throw new AssertionError("cancel must not save"); }); pickerOwner.set(dialog);
            Spinner unit = dialog.getWindow().getDecorView().findViewWithTag("expiry-unit"); unit.performClick();
        });
        clickDialog("月");
        main(() -> {
            Spinner unit = pickerOwner.get().getWindow().getDecorView().findViewWithTag("expiry-unit");
            check(unit.getSelectedItemPosition() == 4, "protected unit picker changes adjacent selection");
            pickerOwner.get().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        });
        AtomicBoolean permanent = new AtomicBoolean();
        main(() -> {
            AlertDialog dialog = ExpirationEditor.show(activity, null, System.currentTimeMillis() + 86400000, true, value -> permanent.set(value == null));
            CheckBox enabled = dialog.getWindow().getDecorView().findViewWithTag("expiry-enabled"); enabled.setChecked(false);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); check(permanent.get(), "history expiry can be removed to keep permanently");
        });
        main(() -> {
            TextView expiryButton = activity.getWindow().getDecorView().findViewWithTag("new-expiration");
            check("保存期限：永久（仅首次保存）".contentEquals(expiryButton.getText()), "parse page displays the exact permanent retention label");
            expiryButton.performClick();
        });
        clickDialog("设置保存期限");
        clickDialog("保存");
        main(() -> {
            TextView expiryButton = activity.getWindow().getDecorView().findViewWithTag("new-expiration");
            check("保存期限：1天（仅首次保存）".contentEquals(expiryButton.getText()), "saving a one-day duration updates the parse page's label");
        });
        recreateActivity();
        java.lang.reflect.Field workerField = HistoryRepository.class.getDeclaredField("worker");
        workerField.setAccessible(true);
        ExecutorService worker = (ExecutorService) workerField.get(repository);
        CountDownLatch allowSave = new CountDownLatch(1);
        worker.execute(() -> {
            try { allowSave.await(15, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        try {
            main(() -> {
                text(R.id.input).setText("second@example.com----Demo----" + SECRET); click(R.id.parse);
            });
            recreateActivity();
            main(() -> check(activity.findViewById(R.id.copy_code).isEnabled() && !activity.findViewById(R.id.replace_otp).isEnabled(),
                    "recreated page retains parsed result while history save is pending"));
        } finally { allowSave.countDown(); }
        waitFor(() -> repository.entries().size() == 2);
        waitForOnMain(() -> activity.findViewById(R.id.replace_otp).isEnabled());
        HistoryEntry second = repository.entries().stream().filter(e -> e.account.equals("second@example.com")).findFirst().get();
        main(() -> {
            check(repository.entries().get(0).id.equals(pinnedId) && text(R.id.account).getText().toString().equals("second@example.com"), "save after recreation selects actual record with pinned first entry");
            check(second.expiresAt == second.recognizedAt + TimeUnit.DAYS.toMillis(1), "duration survives rotation and begins at first save time");
            TextView expiryButton = activity.getWindow().getDecorView().findViewWithTag("new-expiration");
            check("保存期限：永久（仅首次保存）".contentEquals(expiryButton.getText()), "first successful save resets the retention label to permanent");
            check(activity.getWindow().getDecorView().findViewWithTag("history-manage:" + second.id) != null, "history has per-record management entry");
        });
        AtomicReference<List<HistoryEntry>> selection = new AtomicReference<>(); AtomicReference<String> password = new AtomicReference<>();
        main(() -> {
            AlertDialog dialog = TransferDialogs.select(activity, "测试多选", repository.entries(), selection::set);
            check((dialog.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0, "multi-selection dialog is protected");
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick(); dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            check(selection.get().size() == 2, "multi-selection exports both selected entries");
            AlertDialog secretDialog = TransferDialogs.password(activity, true, password::set);
            check((secretDialog.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0, "file password dialog is protected");
            EditText first = secretDialog.getWindow().getDecorView().findViewWithTag("文件密码"), confirm = secretDialog.getWindow().getDecorView().findViewWithTag("再次输入文件密码");
            first.setText("测试密码 🔑 123"); confirm.setText("different"); secretDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            check(secretDialog.isShowing() && password.get() == null, "mismatched file passwords cannot export");
            confirm.setText("测试密码 🔑 123"); secretDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            check(password.get().equals("测试密码 🔑 123") && first.length() == 0 && confirm.length() == 0, "file password accepted and cleared from editor");
        });
        byte[] encrypted = HistoryTransfer.encrypt(selection.get(), password.get());
        List<HistoryEntry> decoded = HistoryTransfer.decrypt(encrypted, password.get());
        check(decoded.size() == 2 && decoded.get(0).pinned && decoded.get(1).expiresAt == second.expiresAt, "device encryption roundtrip preserves selection and settings");
        boolean rejected = false; try { HistoryTransfer.decrypt(encrypted, "wrong"); } catch (Exception expected) { rejected = true; }
        check(rejected, "wrong import password is rejected on device");
        CountDownLatch deadline = new CountDownLatch(1); main(() -> repository.manage(second.id, System.currentTimeMillis() + 2500, null, ok -> deadline.countDown()));
        check(deadline.await(10, TimeUnit.SECONDS), "short expiry scheduled");
        main(() -> click(R.id.replace_otp));
        waitFor(() -> repository.find(second.id) == null);
        waitFor(() -> !activity.findViewById(R.id.copy_code).isEnabled() && text(R.id.input).length() == 0);
        main(() -> check(!activity.findViewById(R.id.copy_code).isEnabled() && text(R.id.input).length() == 0, "expiry clears current credentials and copy actions"));
        check(new EncryptedHistoryStore(getTargetContext()).load().size() == 1, "expired deletion persists on disk");
        clearRepository(); CountDownLatch imported = new CountDownLatch(1); main(() -> repository.importEntries(decoded, ok -> imported.countDown()));
        check(imported.await(10, TimeUnit.SECONDS) && repository.entries().size() == 2, "multiple decrypted entries import into encrypted local storage");
        CountDownLatch removed = new CountDownLatch(1); String id = repository.entries().get(0).id; main(() -> repository.delete(id, ok -> removed.countDown()));
        check(removed.await(10, TimeUnit.SECONDS) && repository.entries().size() == 1, "single delete keeps other history entries");
    }

    private void addAccountChecks() throws Exception {
        clearRepository();
        final String account="manual-account@example.com";
        final String password="  Pa|ss---word \t!?  ";
        main(()->{
            click(R.id.nav_history);
            check("账号管理".contentEquals(text(R.id.nav_history).getText()),"account manager is reachable from its renamed navigation tab");
            click(R.id.add_account);
        });
        main(()->{
            AlertDialog dialog=addAccountDialog();
            View form=dialog.getWindow().getDecorView();
            EditText accountField=form.findViewById(R.id.add_account_account), passwordField=form.findViewById(R.id.add_account_password);
            check((dialog.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0
                    && !accountField.isSaveEnabled() && !passwordField.isSaveEnabled()
                    && passwordField.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod
                    && hasText(form,activity.getString(R.string.account_external_verification)),
                    "add account is capture-protected, masks the password and explains external verification");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            check(dialog.isShowing()&&form.findViewById(R.id.add_account_feedback).getVisibility()==View.VISIBLE,
                    "blank credentials leave the editor open and write no record");
            accountField.setText(" "+account+" ");
            passwordField.setText(password);
            form.findViewById(R.id.add_account_retention).performClick();
        });
        clickDialog("设置保存期限");
        clickDialog("保存");
        recreateActivity();
        main(()->{
            AlertDialog dialog=addAccountDialog();
            View form=dialog.getWindow().getDecorView();
            check((" "+account+" ").contentEquals(((EditText)form.findViewById(R.id.add_account_account)).getText())
                    && password.contentEquals(((EditText)form.findViewById(R.id.add_account_password)).getText())
                    && "保存期限：1天（仅首次保存）".contentEquals(((TextView)form.findViewById(R.id.add_account_retention)).getText()),
                    "add account preserves the exact in-memory draft and retention through recreation");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        waitFor(()->repository.entries().size()==1);
        waitForOnMain(()->activity.hasWindowFocus());
        HistoryEntry entry=repository.entries().get(0);
        check(entry.kind==AccountData.Kind.ACCOUNT_ONLY && !entry.hasOtp() && entry.account.equals(account)&&entry.password.equals(password)
                && entry.secret.isEmpty()&&entry.expiresAt==entry.recognizedAt+TimeUnit.DAYS.toMillis(1),
                "manual account is encrypted with exact password, retention and no OTP");
        HistoryEntry loaded=new EncryptedHistoryStore(getTargetContext()).load().get(0);
        check(loaded.id.equals(entry.id)&&loaded.password.equals(password)&&!loaded.hasOtp(),"account-only credentials survive encrypted store reload");
        main(()->{
            View row=activity.findViewById(R.id.history_list).findViewWithTag("entry:"+entry.id);
            check(row.findViewWithTag("history-copy-2:"+account)==null&&row.findViewWithTag("history-copy-4:"+account)==null,
                    "account-only card omits verification code and seed actions");
            row.findViewWithTag("history-copy-0:"+account).performClick();
            check(clipboard().equals(account),"manual account copies its account");
            row.findViewWithTag("history-copy-1:"+account).performClick();
            check(clipboard().equals(password),"manual account copies its exact password");
            row.findViewWithTag("history-copy-3:"+account).performClick();
            String group=clipboard();
            check(group.equals("账号："+account+"\n密码："+password),"manual account copies only its actual account and password");
            row.performClick();
        });
        main(()->{
            check(account.contentEquals(text(R.id.account).getText())&&password.contentEquals(text(R.id.password).getText())
                    && text(R.id.status).getText().toString().contains("邮箱、短信或外部验证器")
                    && !activity.findViewById(R.id.copy_code).isShown() && !activity.findViewById(R.id.copy_code).isEnabled()
                    && !activity.findViewById(R.id.replace_otp).isEnabled() && !activity.findViewById(R.id.copy_secret).isShown(),
                    "manual account opens with copyable credentials and no local OTP UI");
            click(R.id.nav_history);
        });
        ActivityMonitor loginRoute=addMonitor(LoginActivity.class.getName(),null,false);
        LoginActivity login=null;
        try {
            main(()->activity.findViewById(R.id.history_list).findViewWithTag("history-manage:"+entry.id).performClick());
            clickDialog("账号信息与登录");
            login=(LoginActivity)waitForMonitorWithTimeout(loginRoute,10000);
            check(login!=null&&entry.id.equals(login.getIntent().getStringExtra("record_id"))
                    && login.getIntent().getBooleanExtra(LoginActivity.SHOW_ACCOUNT_INFO,false),
                    "manual account opens the normal authorized login route without a 2FA seed");
        } finally {
            removeMonitor(loginRoute);
            if(login!=null) { LoginActivity page=login;main(page::finish);waitFor(page::isDestroyed); }
        }
        waitForOnMain(()->activity.hasWindowFocus());
        main(()->{
            click(R.id.add_account);
            AlertDialog cancelled=addAccountDialog();
            ((EditText)cancelled.getWindow().getDecorView().findViewById(R.id.add_account_account)).setText("cancelled@example.com");
            ((EditText)cancelled.getWindow().getDecorView().findViewById(R.id.add_account_password)).setText("cancelled-fixture");
            cancelled.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        });
        check(repository.entries().size()==1,"cancelling add account keeps the existing record only");
        CountDownLatch expiring=new CountDownLatch(1);
        main(()->repository.manage(entry.id,System.currentTimeMillis()+1500,null,ok->expiring.countDown()));
        check(expiring.await(5,TimeUnit.SECONDS),"manual account expiry can be updated through the same repository");
        waitFor(()->repository.find(entry.id)==null);
        waitForOnMain(()->activity.findViewById(R.id.history_list).findViewWithTag("entry:"+entry.id)==null
                && !activity.findViewById(R.id.copy_password).isEnabled());
        check(new EncryptedHistoryStore(getTargetContext()).load().isEmpty(),"manual account expiry removes the account and its saved copy actions");
        main(()->{
            click(R.id.add_account);
            AlertDialog editor=addAccountDialog();
            ((EditText)editor.getWindow().getDecorView().findViewById(R.id.add_account_account)).setText("google-only@example.com");
            editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        waitFor(()->repository.entries().size()==1);
        waitForOnMain(()->activity.hasWindowFocus());
        HistoryEntry loginOnly=repository.entries().get(0);
        main(()->{
            View row=activity.findViewById(R.id.history_list).findViewWithTag("entry:"+loginOnly.id);
            check(loginOnly.account.equals("google-only@example.com")&&loginOnly.password.isEmpty()
                    && row.findViewWithTag("history-copy-1:"+loginOnly.account)==null,
                    "add account accepts an email alone and omits the empty password copy action");
            row.findViewWithTag("history-copy-3:"+loginOnly.account).performClick();
            check(clipboard().equals("账号："+loginOnly.account),"account-only group copy contains only the saved identity");
        });
        clearRepository();
    }

    private AlertDialog addAccountDialog() {
        AlertDialog active=visibleAddAccountDialog();
        if(active==null) throw new AssertionError("add account dialog should be active");
        return active;
    }

    private AlertDialog visibleAddAccountDialog() {
        try {
            var field=MainActivity.class.getDeclaredField("accountEditor");
            field.setAccessible(true);
            AddAccountEditor editor=(AddAccountEditor)field.get(activity);
            if(editor!=null&&editor.dialog.isShowing()) return editor.dialog;
        } catch(ReflectiveOperationException error) { throw new AssertionError(error); }
        return null;
    }
    private void passwordNodes(android.view.accessibility.AccessibilityNodeInfo root, List<android.view.accessibility.AccessibilityNodeInfo> result) {
        if (root == null) return;
        if ("android.widget.EditText".contentEquals(root.getClassName()) && root.isEnabled()) result.add(root);
        for (int i = 0; i < root.getChildCount(); i++) passwordNodes(root.getChild(i), result);
    }
    private void enterFilePassword(int count) throws Exception {
        List<android.view.accessibility.AccessibilityNodeInfo> fields = new ArrayList<>();
        waitFor(() -> { fields.clear(); passwordNodes(getUiAutomation().getRootInActiveWindow(), fields); return fields.size() == count; });
        for (android.view.accessibility.AccessibilityNodeInfo node : fields) {
            Bundle args = new Bundle(); args.putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Synthetic-file-password-123");
            if (!node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)) throw new AssertionError("cannot enter synthetic file password");
        }
    }
    private void submitFilePassword(boolean exporting) throws Exception {
        if (Build.VERSION.SDK_INT < 29) {
            enterFilePassword(exporting ? 2 : 1);
            clickDialog("继续");
            return;
        }
        String title = exporting ? "设置导出文件密码" : "输入导入文件密码";
        AtomicReference<View> owner = new AtomicReference<>();
        waitForOnMain(() -> {
            for (View window : WindowInspector.getGlobalWindowViews()) {
                if (window.hasWindowFocus() && hasText(window, title) && window.findViewWithTag("文件密码") != null) {
                    owner.set(window);
                    return true;
                }
            }
            return false;
        });
        main(() -> {
            View window = owner.get();
            ((EditText) window.findViewWithTag("文件密码")).setText("Synthetic-file-password-123");
            if (exporting) ((EditText) window.findViewWithTag("再次输入文件密码")).setText("Synthetic-file-password-123");
            if (!window.findViewById(android.R.id.button1).performClick()) throw new AssertionError("cannot submit the focused file-password dialog");
        });
        waitForOnMain(() -> !owner.get().isAttachedToWindow());
    }
    private void transferFileChecks() throws Exception {
        main(() -> { click(R.id.nav_parse); click(R.id.auto_mode); text(R.id.input).setText("file@example.com----Demo----" + SECRET); click(R.id.parse); });
        waitFor(() -> repository.entries().size() == 2);
        File directory = new File(getTargetContext().getCacheDir(), "qr-photos"); directory.mkdirs();
        File file = new File(directory, "synthetic-history.avmx"); if (file.exists()) file.delete();
        AtomicBoolean exported = new AtomicBoolean(), imported = new AtomicBoolean();
        ActivityMonitor monitor = new ActivityMonitor() { @Override public ActivityResult onStartActivity(Intent intent) {
            if (!Intent.ACTION_CREATE_DOCUMENT.equals(intent.getAction()) && !Intent.ACTION_OPEN_DOCUMENT.equals(intent.getAction())) return null;
            if (Intent.ACTION_CREATE_DOCUMENT.equals(intent.getAction())) exported.set(true); else imported.set(true);
            Uri uri = FileProvider.getUriForFile(getTargetContext(), getTargetContext().getPackageName() + ".qr-photos", file);
            return new ActivityResult(Activity.RESULT_OK, new Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
        }}; addMonitor(monitor);
        try {
            main(() -> { click(R.id.nav_history); activity.getWindow().getDecorView().findViewWithTag("history-export").performClick(); });
            clickDialog("全选当前结果"); clickDialog("继续"); submitFilePassword(true);
            waitFor(() -> exported.get() && file.length() > 88 && text(R.id.status).getText().toString().contains("已导出"));
            check(HistoryTransfer.decrypt(Files.readAllBytes(file.toPath()), "Synthetic-file-password-123").size() == 2, "actual create-document route writes selected encrypted file");
            clearRepository();
            main(() -> activity.getWindow().getDecorView().findViewWithTag("history-import").performClick());
            submitFilePassword(false);
            try { clickDialog("全选 / 取消"); }
            catch (AssertionError failure) {
                AtomicReference<String> state = new AtomicReference<>();
                main(() -> state.set(text(R.id.status).getText().toString()));
                throw new AssertionError("Encrypted import did not show record selection. Status: " + state.get(), failure);
            }
            clickDialog("继续");
            waitFor(() -> imported.get() && repository.entries().size() == 2);
            check(repository.entries().stream().anyMatch(e -> e.account.equals("file@example.com")), "actual open-document route decrypts and imports selected records");
            check(new EncryptedHistoryStore(getTargetContext()).load().size() == 2, "file import survives encrypted storage reload");
            byte[] exportedBytes = Files.readAllBytes(file.toPath());
            Uri uri = FileProvider.getUriForFile(getTargetContext(), getTargetContext().getPackageName() + ".qr-photos", file);
            main(() -> activity.onActivityResult(205, Activity.RESULT_OK, new Intent().setData(uri)));
            waitForOnMain(() -> text(R.id.status).getText().toString().contains("导出已中断"));
            check(Arrays.equals(exportedBytes, Files.readAllBytes(file.toPath())), "picker result without a retained encrypted backup reports interruption and leaves the document unchanged");
        } finally { removeMonitor(monitor); file.delete(); }
    }
    @SuppressWarnings("unchecked") private <T> T loginField(LoginActivity login,String name) {
        try { java.lang.reflect.Field field=LoginActivity.class.getDeclaredField(name);field.setAccessible(true);return (T)field.get(login); } catch (Exception e) { throw new AssertionError(e); }
    }
    private void awaitExportButtons(LoginActivity page, String scenario) throws Exception {
        AtomicBoolean enabled = new AtomicBoolean();
        try {
            waitFor(() -> {
                runOnMainSync(() -> enabled.set(this.<Button>loginField(page, "cpa").isEnabled() && this.<Button>loginField(page, "sub").isEnabled()));
                return enabled.get();
            });
        } catch (AssertionError e) { throw new AssertionError("Both export buttons did not become available: " + scenario, e); }
    }
    private void selectExportDocument(LoginActivity page, boolean sub, File destination) {
        ActivityResult result;
        if (destination == null) result = new ActivityResult(Activity.RESULT_CANCELED, null);
        else {
            Uri uri = FileProvider.getUriForFile(getTargetContext(), getTargetContext().getPackageName() + ".qr-photos", destination);
            result = new ActivityResult(Activity.RESULT_OK, new Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
        }
        AtomicBoolean requested = new AtomicBoolean();
        ActivityMonitor picker = new ActivityMonitor() {
            @Override public ActivityResult onStartActivity(Intent intent) {
                if (!Intent.ACTION_CREATE_DOCUMENT.equals(intent.getAction())) return null;
                requested.set(true);
                return result;
            }
        };
        addMonitor(picker);
        try { main(() -> this.<Button>loginField(page, sub ? "sub" : "cpa").performClick()); }
        finally { removeMonitor(picker); }
        if (!requested.get()) throw new AssertionError("Clicking the export button did not open the system document picker.");
    }
    private LoginActivity rotateLogin(LoginActivity previous) {
        boolean toLandscape = previous.getResources().getConfiguration().orientation != Configuration.ORIENTATION_LANDSCAPE;
        int requested = toLandscape ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        int expected = toLandscape ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
        ActivityMonitor next = addMonitor(LoginActivity.class.getName(), null, false);
        try {
            main(() -> previous.setRequestedOrientation(requested));
            LoginActivity rotated = (LoginActivity) waitForMonitorWithTimeout(next, 10000);
            check(rotated != null && rotated != previous && previous.isDestroyed() && rotated.getResources().getConfiguration().orientation == expected,
                    "login Activity replaced in the requested screen orientation");
            return rotated;
        } finally { removeMonitor(next); }
    }
    private void checkRotatedFile(File document, boolean sub, String step) throws Exception {
        Map<String,Object> json = LoginJson.map(LoginJson.decode(readUtf8(document)));
        Map<String,Object> credentials = json;
        if (sub) {
            List<?> accounts = (List<?>) json.get("accounts");
            check("sub2api-data".equals(json.get("type")) && accounts.size() == 1, step + " contains one sub2api account");
            Map<String,Object> account = LoginJson.map(accounts.get(0));
            check("openai".equals(account.get("platform")) && "oauth".equals(account.get("type")), step + " identifies OpenAI OAuth");
            credentials = LoginJson.map(account.get("credentials"));
        } else {
            check("codex".equals(json.get("type")), step + " contains the selected CPA format");
        }
        String expiry=LoginJson.string(credentials,sub?"expires_at":"expired");
        check(!expiry.isEmpty()&&java.time.Instant.parse(expiry).isAfter(java.time.Instant.now()),step+" preserves the UTC token expiry");
        check("rotation-account".equals(credentials.get(sub?"chatgpt_account_id":"account_id")),step+" preserves the selected workspace ID");
        check("alice@example.com".equals(credentials.get("email"))&&"rotation-access".equals(credentials.get("access_token"))
                &&"rotation-refresh".equals(credentials.get("refresh_token"))&&!LoginJson.string(credentials,"id_token").isEmpty(),
                step+" preserves the synthetic session identity and tokens");
    }
    private void checkExportNotice(LoginActivity rotated, boolean sub, String step) throws Exception {
        String expected = (sub ? "sub2api" : "CPA") + " 文件已生成，可继续生成另一种格式。";
        AtomicBoolean visible = new AtomicBoolean();
        try {
            waitFor(() -> {
                runOnMainSync(() -> visible.set(expected.contentEquals(this.<TextView>loginField(rotated, "status").getText())));
                return visible.get();
            });
        } catch (AssertionError e) { throw new AssertionError(step + " did not display its completion message on the rotated page", e); }
        check(visible.get(), step + " shows the completed format on the rotated page");
    }
    private void rotatingDocumentChecks(String order) throws Exception {
        if (!Arrays.asList("cpa-first", "sub2api-first", "both").contains(order)) throw new IllegalArgumentException("Unknown exportRotation");
        HistoryEntry entry = savedLoginRecord();
        LoginActivity current = (LoginActivity) startActivitySync(new Intent(getTargetContext(), LoginActivity.class).putExtra("record_id", entry.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        LoginFlow flow = new LoginFlow(repository, entry, OAuthLogin.Provider.OPENAI, false);
        String tokens=openAiTokens(entry.account,"rotation-account","rotation-access","rotation-refresh");
        flow.credential = flow.login.parseTokens(tokens, System.currentTimeMillis());
        showLoginFlow(current, flow);
        File directory = new File(getTargetContext().getCacheDir(), "qr-photos");
        Files.createDirectories(directory.toPath());
        try {
            for (boolean firstSub : new boolean[]{false, true}) {
                String scenario = firstSub ? "sub2api-first" : "cpa-first";
                if (!"both".equals(order) && !scenario.equals(order)) continue;
                File first = File.createTempFile("rotation-first-", ".json", directory);
                File second = File.createTempFile("rotation-second-", ".json", directory);
                File unwritable = Files.createTempDirectory(directory.toPath(), "rotation-directory-").toFile();
                try (BlockedExportDocument blocked = new BlockedExportDocument(directory)) {
                    awaitExportButtons(current, "before " + scenario);
                    selectExportDocument(current, firstSub, blocked.pipe);
                    blocked.awaitWriter();
                    current = rotateLogin(current);
                    final LoginActivity rotated = current;
                    main(() -> check(!this.<Button>loginField(rotated, "cpa").isEnabled() && !this.<Button>loginField(rotated, "sub").isEnabled(),
                            scenario + " keeps exports disabled while the selected document is still being written"));
                    blocked.captureTo(first);
                    checkRotatedFile(first, firstSub, scenario + " first document written across rotation");
                    awaitExportButtons(current, scenario + " after the first complete JSON");
                    checkExportNotice(rotated, firstSub, scenario + " first export");
                    selectExportDocument(current, !firstSub, null);
                    awaitExportButtons(current, scenario + " after cancelling the document picker");
                    selectExportDocument(current, !firstSub, unwritable);
                    awaitExportButtons(current, scenario + " after an unwritable document");
                    main(() -> check(this.<TextView>loginField(rotated, "status").getText().toString().contains("写入失败"),
                            scenario + " displays a recoverable document write error"));
                    selectExportDocument(current, !firstSub, second);
                    awaitExportButtons(current, scenario + " after the second document");
                    checkRotatedFile(second, !firstSub, scenario + " second document written from the rotated page");
                    checkExportNotice(rotated, !firstSub, scenario + " second export");
                } finally {
                    Files.deleteIfExists(first.toPath());
                    Files.deleteIfExists(second.toPath());
                    Files.deleteIfExists(unwritable.toPath());
                }
            }
        } finally {
            main(current::finish);
            flow.close();
        }
    }
    private void showLoginFlow(LoginActivity page, LoginFlow flow) {
        main(() -> {
            try {
                java.lang.reflect.Field field = LoginActivity.class.getDeclaredField("flow");
                field.setAccessible(true);
                field.set(page, flow);
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            LoginFlow.active = flow;
            flow.listener = page;
            page.updated();
        });
    }
    private void checkEndedLogin(LoginActivity page, LoginFlow flow, String message, String scenario) throws Exception {
        waitFor(() -> {
            AtomicBoolean detached = new AtomicBoolean();
            runOnMainSync(() -> detached.set(loginField(page, "flow") == null));
            return detached.get();
        });
        main(() -> {
            check(message.contentEquals(this.<TextView>loginField(page, "status").getText()), scenario + " displays its specific message");
            check(LoginFlow.active == null && flow.credential == null && flow.current() == null, scenario + " clears the login session");
            check(!this.<Button>loginField(page, "cpa").isEnabled() && !this.<Button>loginField(page, "sub").isEnabled(),
                    scenario + " disables both exports");
            check(this.<Button>loginField(page, "start").isEnabled() && this.<Spinner>loginField(page, "mode").isEnabled()
                    && !this.<Button>loginField(page, "finish").isEnabled(), scenario + " returns to the login choices");
        });
    }
    private static String sendLoopbackError(OAuthLogin login, String state, String error) throws Exception {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", login.port()), 3000);
            socket.setSoTimeout(3000);
            String target = URI.create(login.redirect()).getRawPath() + "?error=" + error + "&state=" + state + "&error_description=qa-private-detail";
            socket.getOutputStream().write(("GET " + target + " HTTP/1.1\r\nHost: localhost:" + login.port() + "\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            BufferedReader response = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String status = response.readLine();
            while (response.readLine() != null) { /* Drain the local response before closing the socket. */ }
            return status;
        }
    }
    private LoginActivity loginErrorChecks(LoginActivity initialPage) throws Exception {
        ActivityMonitor browser = new ActivityMonitor() {
            @Override public ActivityResult onStartActivity(Intent intent) {
                return Intent.ACTION_VIEW.equals(intent.getAction()) ? new ActivityResult(Activity.RESULT_CANCELED, null) : null;
            }
        };
        addMonitor(browser);
        LoginActivity currentPage = initialPage;
        try {
            for (String error:List.of("access_denied","server_error")) {
                boolean denied=error.equals("access_denied");
                final LoginActivity page = currentPage;
                main(() -> {
                    this.<Spinner>loginField(page, "mode").setSelection(1);
                    this.<Button>loginField(page, "start").performClick();
                });
                LoginFlow flow = LoginFlow.active;
                check(flow!=null&&flow.login.provider==OAuthLogin.Provider.OPENAI,"official web login starts the real loopback session for "+error);
                try {
                    main(() -> check("请在官方网页完成登录与授权。".contentEquals(this.<TextView>loginField(page, "status").getText()),
                            "new login presents its own authorization instructions for "+error));
                    if(denied) {
                        TextView status = loginField(page, "status");
                        main(() -> status.setText("等待定时刷新（测试）"));
                        waitFor(() -> {
                            AtomicBoolean refreshed = new AtomicBoolean();
                            runOnMainSync(() -> refreshed.set(flow.notice.contentEquals(status.getText())));
                            return refreshed.get();
                        });
                    }
                    check("HTTP/1.1 400 Bad Request".equals(sendLoopbackError(flow.login, "wrong-state", "access_denied")),
                            "foreign state is rejected by the loopback server for "+error);
                    check(LoginFlow.active==flow&&flow.current()!=null,"foreign denial leaves the current login active for "+error);
                    String message = denied ? "本次授权已被拒绝，请重新登录。" : "官方网页未授予授权，请重新登录。";
                    check("HTTP/1.1 200 OK".equals(sendLoopbackError(flow.login, flow.login.state, error)),
                            "current official error is accepted by the loopback server for "+error);
                    checkEndedLogin(page, flow, message, error);
                    CountDownLatch refreshed = new CountDownLatch(1);
                    main(() -> this.<TextView>loginField(page, "status").postDelayed(refreshed::countDown, 1200));
                    if (!refreshed.await(10, TimeUnit.SECONDS)) throw new AssertionError("login refresh did not run");
                    main(() -> check(message.contentEquals(this.<TextView>loginField(page, "status").getText()),
                            "timer refresh preserves the terminal message " + error));
                    if (denied) {
                        ActivityMonitor recreated = addMonitor(LoginActivity.class.getName(), null, false);
                        try {
                            main(page::recreate);
                            currentPage = (LoginActivity) waitForMonitorWithTimeout(recreated, 10000);
                            check(currentPage != null && currentPage != page && page.isDestroyed(), "Android recreated the denied login page");
                        } finally { removeMonitor(recreated); }
                        checkEndedLogin(currentPage, flow, message, "recreated denial");
                    }
                } finally { flow.close(); }
            }
            return currentPage;
        } finally { removeMonitor(browser); }
    }
    private HistoryEntry savedLoginRecord() throws Exception {
        clearRepository();CountDownLatch saved=new CountDownLatch(1);
        main(()->{try(AccountData d=AccountParser.parse("alice@example.com----SyntheticPassword----"+SECRET,null)){repository.record(d,true,ok->saved.countDown());}});
        check(saved.await(10,TimeUnit.SECONDS),"login test record saved in isolated QA storage");
        return repository.entries().get(0);
    }
    private void loginRecoveryChecks(String scenario) throws Exception {
        HistoryEntry entry = savedLoginRecord();
        switch (scenario) {
            case "cold" -> coldLoginChecks(entry);
            case "notice" -> lostDocumentNoticeChecks(entry);
            case "both" -> { coldLoginChecks(entry); lostDocumentNoticeChecks(entry); }
            default -> throw new IllegalArgumentException("Unknown loginRecovery scenario");
        }
    }
    private LoginActivity openLogin(HistoryEntry entry) {
        return openLogin(entry,false);
    }
    private LoginActivity openLogin(HistoryEntry entry,boolean accountInformation) {
        return (LoginActivity) startActivitySync(new Intent(getTargetContext(), LoginActivity.class)
                .putExtra("record_id",entry.id).putExtra(LoginActivity.SHOW_ACCOUNT_INFO,accountInformation)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private HistoryEntry savedLoginClipboardRecord(String email,String password,OtpParameters otp) throws Exception {
        CountDownLatch done=new CountDownLatch(1);
        AtomicBoolean saved=new AtomicBoolean();
        main(()->{
            try(AccountData data=new AccountData(email,password,SECRET,"----","----",AccountData.Kind.RECORD,"",otp)) {
                repository.record(data,true,success->{saved.set(success);done.countDown();});
            }
        });
        if(!done.await(10,TimeUnit.SECONDS)||!saved.get()) throw new AssertionError("could not save synthetic login clipboard record");
        return repository.entries().stream().filter(entry->entry.account.equals(email)&&entry.password.equals(password))
                .findFirst().orElseThrow();
    }

    private void loginClipboardChecks() throws Exception {
        clearRepository();
        String email="same-login-copy@example.com";
        String password="  Synthetic|% exact 密码  ";
        OtpParameters otp=new OtpParameters("SHA256",8,60);
        HistoryEntry selected=savedLoginClipboardRecord(email,password,otp);
        HistoryEntry other=savedLoginClipboardRecord(email,"Different fixture password",OtpParameters.DEFAULT);
        check(!other.id.equals(selected.id)&&repository.entries().get(0).id.equals(other.id),
                "login clipboard fixture uses the selected history ID even with a newer identical email");
        LoginActivity prelogin=openLogin(selected);
        try {
            waitForOnMain(()->prelogin.hasWindowFocus()&&prelogin.findViewById(R.id.login_copy_otp).isEnabled());
            main(()->{
                View root=prelogin.getWindow().getDecorView();
                check(LoginFlow.active==null&&hasText(root,email)&&!containsText(root,password)&&!containsText(root,SECRET),
                        "prelogin shows the selected stored identity and keeps password and OTP key hidden");
                prelogin.findViewById(R.id.login_copy_account).performClick();
                check(email.equals(clipboard(prelogin)),"prelogin copies the bound record account");
                prelogin.findViewById(R.id.login_copy_password).performClick();
                check(password.equals(clipboard(prelogin)),"prelogin copies the exact password of the bound history ID");
                ClipData copied=prelogin.getSystemService(ClipboardManager.class).getPrimaryClip();
                check(copied!=null&&copied.getDescription().getExtras()!=null
                        && copied.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"),
                        "login copies mark Android clipboard items as sensitive");
                prelogin.findViewById(R.id.login_copy_otp).performClick();
                checkCode(clipboard(prelogin),otp,"prelogin copies the current eight-digit OTP from the selected history row");
            });
        } finally {
            main(prelogin::finish);
            waitFor(prelogin::isDestroyed);
        }

        LoginActivity accountInfo=openLogin(selected,true);
        LoginFlow authorized=new LoginFlow(repository,selected,OAuthLogin.Provider.OPENAI,false);
        authorized.credential=authorized.login.parseTokens(openAiTokens(email,"workspace-copy","fixture-access","fixture-refresh"),
                System.currentTimeMillis());
        authorized.dashboard=dashboardFixture();
        authorized.notice="Synthetic signed-in status";
        showLoginFlow(accountInfo,authorized);
        try {
            waitForOnMain(()->accountInfo.hasWindowFocus()&&hasText(accountInfo.getWindow().getDecorView(),"Business Premium"));
            main(()->{
                check(accountInfo.findViewById(R.id.login_copy_account).isEnabled()
                        && accountInfo.findViewById(R.id.login_copy_password).isEnabled()
                        && accountInfo.findViewById(R.id.login_copy_otp).isEnabled(),"signed-in workspace dashboard has the same local copy actions");
                accountInfo.findViewById(R.id.login_copy_password).performClick();
                check(password.equals(clipboard(accountInfo))
                        && authorized.notice.contentEquals(this.<TextView>loginField(accountInfo,"status").getText()),
                        "copying from account info preserves the current authorization status");
            });
            java.lang.reflect.Field failure=HistoryRepository.class.getDeclaredField("failed");
            failure.setAccessible(true);
            main(()->{
                try {
                    boolean previouslyFailed=failure.getBoolean(repository);
                    PrivacyProtection.copySensitive(accountInfo,"synthetic unchanged clipboard");
                    failure.setBoolean(repository,true);
                    try {
                        accountInfo.findViewById(R.id.login_copy_account).performClick();
                        check("synthetic unchanged clipboard".equals(clipboard(accountInfo))
                                && !accountInfo.findViewById(R.id.login_copy_account).isEnabled(),
                                "an unhealthy repository immediately blocks stale local credential copies");
                    } finally {
                        failure.setBoolean(repository,previouslyFailed);
                        accountInfo.updated();
                    }
                } catch(IllegalAccessException e) { throw new AssertionError(e); }
            });
            CountDownLatch expiration=new CountDownLatch(1);
            main(()->repository.manage(selected.id,System.currentTimeMillis()+1500,null,success->expiration.countDown()));
            if(!expiration.await(5,TimeUnit.SECONDS)) throw new AssertionError("synthetic login clipboard record could not be expired");
            waitForOnMain(()->!accountInfo.findViewById(R.id.login_copy_otp).isEnabled()
                    && accountInfo.getString(R.string.login_local_record_unavailable).contentEquals(
                    ((TextView)accountInfo.findViewById(R.id.login_local_account)).getText()));
            main(()->check(!accountInfo.findViewById(R.id.login_copy_account).isEnabled()
                    && !accountInfo.findViewById(R.id.login_copy_password).isEnabled()
                    && repository.find(other.id)!=null,"expired selected ID disables all copies without falling back to a matching email"));
        } finally {
            main(accountInfo::finish);
            waitFor(accountInfo::isDestroyed);
            authorized.close();
        }

        HistoryEntry bare=passwordlessLoginFixture("login-copy-no-password@example.com");
        LoginActivity missing=openLogin(bare,true);
        try {
            waitForOnMain(()->missing.hasWindowFocus()&&missing.findViewById(R.id.login_copy_account).isEnabled());
            main(()->{
                missing.findViewById(R.id.login_copy_account).performClick();
                check(bare.account.equals(clipboard(missing))&&!missing.findViewById(R.id.login_copy_password).isEnabled()
                        && !missing.findViewById(R.id.login_copy_otp).isEnabled(),"a stored account without password or OTP can only copy its account");
                missing.findViewById(R.id.login_copy_password).performClick();
                missing.findViewById(R.id.login_copy_otp).performClick();
                check(bare.account.equals(clipboard(missing)),"unavailable local fields do not overwrite the clipboard");
            });
            CountDownLatch deletion=new CountDownLatch(1);
            main(()->repository.delete(bare.id,success->deletion.countDown()));
            if(!deletion.await(5,TimeUnit.SECONDS)) throw new AssertionError("could not delete synthetic login clipboard record");
            waitForOnMain(()->!missing.findViewById(R.id.login_copy_account).isEnabled());
            main(()->check(!hasText(missing.getWindow().getDecorView(),bare.account),"deleted account is removed from the local copy card"));
        } finally {
            main(missing::finish);
            waitFor(missing::isDestroyed);
        }
    }

    private void legacyAutofillCopyCheck(HistoryEntry entry) throws Exception {
        if (Build.VERSION.SDK_INT >= LoginAutofillService.MIN_AUTOFILL_API) throw new AssertionError("legacyAutofill requires an Android API 26–30 device");
        LoginActivity login = openLogin(entry);
        try {
            main(() -> {
                Spinner mode = loginField(login, "mode");
                check(mode.getSelectedItemPosition()==1, "older Android defaults to manual browser login");
                mode.setSelection(0);
                Button start = loginField(login, "start");
                check(start.isEnabled()&&login.getString(R.string.login_mode_autofill).equals(mode.getSelectedItem()),
                        "legacy Android can select automatic login for a valid history record");
                start.performClick();
                TextView status = loginField(login, "status");
                check(login.getString(R.string.login_one_time_autofill_unavailable).contentEquals(status.getText()),
                        "legacy automatic login displays the one-time autofill fallback");
                check(LoginFlow.active == null && mode.isEnabled() && !this.<Button>loginField(login, "finish").isEnabled(),
                        "legacy fallback leaves manual mode available without starting authorization");
            });
        } finally { main(login::finish); waitFor(login::isDestroyed); }
    }
    private void loginAutofillChecks() {
        Map<String,String> emailCode=new HashMap<>();
        emailCode.put("type","password");
        emailCode.put("autocomplete","section-login one-time-code");
        check(LoginAutofillService.role(emailCode,"",false).isEmpty(),"masked email code never receives Android account password");
        check(LoginAutofillService.role(emailCode,"",true).equals("otp"),"masked authenticator field receives an OTP");
        check(LoginAutofillService.role(Collections.singletonMap("type","password"),"",false).equals("password"),
                "current password field remains eligible for Android autofill");
        check(LoginAutofillService.role(Collections.singletonMap("type","password"),"section-login one-time-code",false).isEmpty(),
                "Chromium autocomplete hints protect masked email codes without an autocomplete attribute");
        check(LoginAutofillService.role(Collections.singletonMap("type","password"),"new-password",false).isEmpty(),
                "Chromium new password hints prevent filling account passwords into registration fields");
        check(LoginAutofillService.isAuthenticatorPrompt("Email\nCode from your authenticator app")
                        && !LoginAutofillService.isAuthenticatorPrompt("Authenticator app\nEnter the code from your email"),
                "Chromium field labels distinguish authenticator codes from email challenges");
        if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.S){
            Context context=getTargetContext();
            AutofillId field=new EditText(context).getAutofillId();
            ArrayList<AutofillId> ids=new ArrayList<>(List.of(field));
            PendingIntent first=LoginAutofillService.authentication(context,"synthetic-state",ids,new ArrayList<>(List.of("otp")));
            PendingIntent second=LoginAutofillService.authentication(context,"synthetic-state",ids,new ArrayList<>(List.of("password")));
            try{
                check(!first.equals(second),"two suggestions in one login use independent pending intents");
                check(!first.isImmutable(),"Android can add its assist structure at authentication");
                RemoteViews presentation=new RemoteViews(context.getPackageName(),android.R.layout.simple_list_item_1);
                Dataset dataset=new Dataset.Builder(presentation).setValue(field,AutofillValue.forText("123456")).build();
                Intent result=LoginFillActivity.oneTimeResult(dataset);
                check(result.getBooleanExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT_EPHEMERAL_DATASET,false),
                        "authenticated dataset asks Android to discard its values after filling");
            }finally{first.cancel();second.cancel();}
        }
    }
    private void loginCallbackRequestChecks() throws Exception {
        String request="GET /auth/callback?code=synthetic&state=fixture HTTP/1.1\r\nHost: localhost:1455\r\n";
        check("http://localhost:1455/auth/callback?code=synthetic&state=fixture".equals(LoginFlow.callbackAddress(
                new java.io.ByteArrayInputStream((request+"\r\n").getBytes(StandardCharsets.US_ASCII)),1455)),
                "loopback listener reconstructs the complete callback");
        check(LoginFlow.callbackAddress(new java.io.ByteArrayInputStream(request.getBytes(StandardCharsets.US_ASCII)),1455)==null,
                "loopback listener ignores an incomplete HTTP request");
    }
    private void coldLoginChecks(HistoryEntry entry) throws Exception {
        ManagerApplication app = (ManagerApplication) activity.getApplication();
        EncryptedHistoryStore store = new EncryptedHistoryStore(getTargetContext());
        HistoryRepository cold = new HistoryRepository(store);
        ActivityMonitor browser = new ActivityMonitor() {
            @Override public ActivityResult onStartActivity(Intent intent) {
                return Intent.ACTION_VIEW.equals(intent.getAction()) ? new ActivityResult(Activity.RESULT_CANCELED, null) : null;
            }
        };
        addMonitor(browser);
        LoginActivity page = null;
        try {
            main(() -> app.history = cold);
            synchronized (store) {
                cold.load(); // The first real disk read cannot return until the cold UI has been checked.
                page = openLogin(entry);
                LoginActivity pending = page;
                main(() -> {
                    Button start = loginField(pending, "start");
                    check(!cold.loaded() && !start.isEnabled(), "cold login waits for the initial encrypted history read");
                    start.performClick();
                    check(LoginFlow.active == null && !this.<TextView>loginField(pending, "status").getText().toString().contains("未到期历史记录"),
                            "an early restart does not misreport an unloaded record as invalid");
                });
            }
            LoginActivity ready = page;
            waitFor(() -> {
                AtomicBoolean enabled = new AtomicBoolean();
                runOnMainSync(() -> enabled.set(cold.loaded() && this.<Button>loginField(ready, "start").isEnabled()));
                return enabled.get();
            });
            main(() -> {
                this.<Spinner>loginField(ready, "mode").setSelection(1);
                this.<Button>loginField(ready, "start").performClick();
                check(LoginFlow.active != null && LoginFlow.active.current() != null && entry.id.equals(LoginFlow.active.recordId),
                        "loaded history re-enables a fresh login with the original record");
            });
        } finally {
            removeMonitor(browser);
            main(() -> app.history = repository);
            if (page != null) { main(page::finish); waitFor(page::isDestroyed); }
        }
    }
    private void lostDocumentNoticeChecks(HistoryEntry entry) throws Exception {
        LoginActivity page = openLogin(entry);
        String notice = "登录结果已失效，未写入文件。";
        try {
            LoginActivity restored = page;
            main(() -> {
                check(LoginFlow.active == null, "restored login starts without the old export credentials");
                int staleRequest = new LoginFlow.ExportRequest(false).code;
                restored.onActivityResult(staleRequest, Activity.RESULT_OK, new Intent().setData(Uri.parse("content://qa.invalid/document")));
                check(notice.contentEquals(this.<TextView>loginField(restored, "status").getText()), "a returned document with no live session displays its outcome");
            });
            page = rotateLogin(restored);
            LoginActivity rotated = page;
            main(() -> {
                check(notice.contentEquals(this.<TextView>loginField(rotated, "status").getText()), "lost document outcome survives subsequent screen rotation");
                check(LoginFlow.active == null && !this.<Button>loginField(rotated, "cpa").isEnabled() && !this.<Button>loginField(rotated, "sub").isEnabled(),
                        "rotation of a lost document outcome does not restore credentials or export buttons");
            });
        } finally { main(page::finish); waitFor(page::isDestroyed); }
    }
    private void manualLoginMethodChecks() throws Exception {
        HistoryEntry password=savedLoginRecord();
        HistoryEntry email=passwordlessLoginFixture("signin-fixture@example.com");
        HistoryEntry phone=passwordlessLoginFixture("+12025550113");
        checkOfficialLoginRoute(password,true);
        checkOfficialLoginRoute(email,false);
        checkOfficialLoginRoute(phone,false);
    }

    private HistoryEntry passwordlessLoginFixture(String account) throws Exception {
        AtomicReference<String> id=new AtomicReference<>();
        CountDownLatch done=new CountDownLatch(1);
        main(()->repository.recordAccountOnly(account,"","",null,saved->{id.set(saved);done.countDown();}));
        if(!done.await(10,TimeUnit.SECONDS)||id.get()==null) throw new AssertionError("passwordless login fixture was not saved");
        HistoryEntry entry=repository.find(id.get());
        if(entry==null) throw new AssertionError("passwordless login fixture could not be loaded");
        return entry;
    }

    private void checkOfficialLoginRoute(HistoryEntry entry,boolean rotate)
            throws Exception {
        LoginActivity current=openLogin(entry);
        AtomicReference<Intent> destination=new AtomicReference<>();
        ActivityMonitor browser=new ActivityMonitor() {
            @Override public ActivityResult onStartActivity(Intent intent) {
                if(!Intent.ACTION_VIEW.equals(intent.getAction())) return null;
                destination.set(intent);
                return new ActivityResult(Activity.RESULT_CANCELED,null);
            }
        };
        addMonitor(browser);
        try {
            LoginActivity page=current;
            waitForOnMain(()->page.hasWindowFocus() && this.<Button>loginField(page,"start").isEnabled());
            boolean phone=!OAuthLogin.normalizePhone(entry.account).isEmpty();
            boolean legacy=Build.VERSION.SDK_INT<LoginAutofillService.MIN_AUTOFILL_API;
            boolean webDefault=phone||entry.password.isEmpty()||legacy;
            main(()->{
                Spinner choices=loginField(page,"mode");
                check(choices.getCount()==2
                        && page.getString(R.string.login_mode_autofill).equals(choices.getItemAtPosition(0))
                        && page.getString(R.string.login_mode_manual).equals(choices.getItemAtPosition(1)),
                        "ChatGPT exposes only automatic fill and official web");
                check(choices.getSelectedItemPosition()==(webDefault?OAuthLogin.Method.MANUAL:OAuthLogin.Method.AUTOFILL).ordinal(),
                        "login defaults to official web when the record or Android version cannot use automatic fill");
            });
            if(webDefault) {
                int restriction=legacy?R.string.login_one_time_autofill_unavailable
                        :phone?R.string.login_phone_choose_manual:R.string.login_passwordless_choose_manual;
                main(()->{
                    this.<Spinner>loginField(page,"mode").setSelection(OAuthLogin.Method.AUTOFILL.ordinal());
                    this.<Button>loginField(page,"start").performClick();
                    check(page.getString(restriction).contentEquals(this.<TextView>loginField(page,"status").getText())
                            && destination.get()==null && LoginFlow.active==null,
                            "an unsupported automatic fill choice directs the user to the official web route");
                });
            }
            main(()->this.<Spinner>loginField(page,"mode").setSelection(OAuthLogin.Method.MANUAL.ordinal()));
            String webHelp=page.getString(R.string.login_help_web_openai);
            waitForOnMain(()->this.<TextView>loginField(page,"loginModeHelp").getText().toString().contains(webHelp));
            if(phone) main(()->check(this.<TextView>loginField(page,"loginModeHelp").getText().toString().contains(
                    page.getString(R.string.login_help_web_phone_record)),"phone record explains matching authorized phone or using linked email"));
            main(()->this.<Button>loginField(page,"start").performClick());
            waitFor(()->destination.get()!=null);
            Intent intent=destination.get();
            Uri uri=intent.getData();
            LoginFlow launched=LoginFlow.active;
            check(launched!=null&&entry.id.equals(launched.recordId)&&launched.login.method==OAuthLogin.Method.MANUAL&&!launched.autofill
                    && uri!=null&&"https".equals(uri.getScheme())&&"auth.openai.com".equals(uri.getHost())
                    && "/oauth/authorize".equals(uri.getPath())&&uri.getQueryParameter("login_hint")==null
                    && uri.getQueryParameter("redirect_uri").equals(launched.login.redirect())
                    && uri.getQueryParameter("code_challenge")!=null && uri.getQueryParameter("state")!=null
                    && intent.getPackage()==null && intent.hasCategory(Intent.CATEGORY_BROWSABLE),
                    "ChatGPT official web starts OpenAI authorization with PKCE and ordinary browser handling without automatic fill");
            if(rotate) {
                current=rotateLogin(page);
                LoginActivity rotated=current;
                main(()->check(LoginFlow.active==launched&&!launched.autofill
                        && this.<Spinner>loginField(rotated,"mode").getSelectedItemPosition()==OAuthLogin.Method.MANUAL.ordinal(),
                        "rotating the login screen retains the selected official method and the same active attempt"));
            }
        } finally {
            removeMonitor(browser);
            LoginActivity page=current;
            main(page::finish);
            waitFor(page::isDestroyed);
            waitFor(()->LoginFlow.active==null);
        }
    }

    private void loginChecks() throws Exception {
        HistoryEntry entry=savedLoginRecord();
        if (Build.VERSION.SDK_INT < LoginAutofillService.MIN_AUTOFILL_API) legacyAutofillCopyCheck(entry);
        loginCallbackRequestChecks();
        ActivityMonitor accountPage=addMonitor(LoginActivity.class.getName(),null,false);
        LoginActivity login;
        try {
            main(()->{
                click(R.id.nav_history);
                activity.findViewById(R.id.history_list).findViewWithTag("history-manage:"+entry.id).performClick();
            });
            clickDialog("账号信息与登录");
            login=(LoginActivity)waitForMonitorWithTimeout(accountPage,10000);
            check(login!=null && login.getIntent().getBooleanExtra(LoginActivity.SHOW_ACCOUNT_INFO,false)
                    && entry.id.equals(login.getIntent().getStringExtra("record_id")),"history account-information entry opens the selected record");
        } finally { removeMonitor(accountPage); }
        main(()->{
            loginAutofillChecks();
            login.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            check((login.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0,"login page remains capture protected");
            check(this.<Spinner>loginField(login,"mode").getCount()==2,"ChatGPT login exposes both app login modes");
            check(!this.<Button>loginField(login,"cpa").isEnabled()&&!this.<Button>loginField(login,"sub").isEnabled(),"Android prevents export before authorization");
            check(!this.<EditText>loginField(login,"callback").isSaveEnabled(),"OAuth callback never saved in Activity state");
            this.<Spinner>loginField(login,"mode").setSelection(OAuthLogin.Method.MANUAL.ordinal());
        });
        String syntheticTokens=openAiTokens(entry.account,"acct-demo","synthetic-access","synthetic-refresh");
        LoginFlow authorized=new LoginFlow(repository,entry,OAuthLogin.Provider.OPENAI,false);
        authorized.credential=authorized.login.parseTokens(syntheticTokens,System.currentTimeMillis());
        authorized.dashboard=dashboardFixture();
        showLoginFlow(login,authorized);
        dashboardUiChecks(login,authorized);
        File exportFolder=new File(getTargetContext().getCacheDir(),"qr-photos");
        Files.createDirectories(exportFolder.toPath());
        for(boolean sub2api:new boolean[]{false,true}) {
            File exported=File.createTempFile("synthetic-login-",".json",exportFolder);
            ActivityMonitor monitor=new ActivityMonitor() {
                @Override public ActivityResult onStartActivity(Intent intent) {
                    if(!Intent.ACTION_CREATE_DOCUMENT.equals(intent.getAction())) return null;
                    Uri uri=FileProvider.getUriForFile(getTargetContext(),getTargetContext().getPackageName()+".qr-photos",exported);
                    return new ActivityResult(Activity.RESULT_OK,new Intent().setData(uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
                }
            };
            addMonitor(monitor);
            try {
                main(()->this.<Button>loginField(login,sub2api?"sub":"cpa").performClick());
                waitFor(()->exported.length()>50);
                Map<String,Object> actual=LoginJson.map(LoginJson.decode(readUtf8(exported)));
                String format=sub2api?"sub2api-data":"codex";
                check(format.equals(LoginJson.string(actual,"type")),"actual document route writes ChatGPT "+format+" JSON");
                awaitExportButtons(login,"after ChatGPT "+format+" export");
            } finally {
                removeMonitor(monitor);
                Files.deleteIfExists(exported.toPath());
            }
        }
        check("codex".equals(LoginJson.string(LoginJson.map(LoginJson.decode(authorized.credential.export(false))),"type")),"device CPA export shape");
        check("sub2api-data".equals(LoginJson.string(LoginJson.map(LoginJson.decode(authorized.credential.export(true))),"type")),"device sub2api export shape");
        check(authorized.current()!=null,"active login is bound to current history");
        authorized.close();
        check(LoginFlow.active==null&&authorized.credential==null&&authorized.current()==null&&authorized.dashboard==null,
                "closing login clears credentials, account snapshot and staged autofill");
        check(!LoginAutofillService.trusted(getTargetContext(),getTargetContext().getPackageName()),"autofill rejects unsigned lookalike app identity");
        LoginActivity resumed = loginErrorChecks(login);
        String invalid = "历史记录失效或登录超时，请重新开始。";
        LoginFlow expired = new LoginFlow(repository, entry, OAuthLogin.Provider.OPENAI, false);
        showLoginFlow(resumed, expired);
        main(() -> {
            this.<EditText>loginField(resumed, "callback").setText(expired.login.redirect() + "?error=access_denied&state=wrong-state");
            this.<Button>loginField(resumed, "finish").performClick();
        });
        main(() -> check(LoginFlow.active == expired && "回调不属于本次登录，请重新授权。".contentEquals(this.<TextView>loginField(resumed, "status").getText()),
                "a pasted foreign denial displays a recoverable validation error"));
        expired.credential = expired.login.parseTokens(syntheticTokens, System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1) - 1);
        checkEndedLogin(resumed, expired, invalid, "expired tokens");
        LoginFlow flow = new LoginFlow(repository, entry, OAuthLogin.Provider.OPENAI, true);
        flow.credential = flow.login.parseTokens(syntheticTokens, System.currentTimeMillis());
        showLoginFlow(resumed, flow);
        main(() -> check(this.<Button>loginField(resumed, "cpa").isEnabled() && this.<Button>loginField(resumed, "sub").isEnabled(),
                "both exports are available before deleting the authorized record"));
        CountDownLatch deleted=new CountDownLatch(1);main(()->repository.delete(entry.id,ok->deleted.countDown()));check(deleted.await(10,TimeUnit.SECONDS)&&flow.current()==null,"deleted record invalidates staged login");
        checkEndedLogin(resumed, flow, invalid, "deleted record");
        main(resumed::finish);
        waitFor(resumed::isDestroyed);
    }
    private AccountDashboard.Snapshot dashboardFixture() {
        return dashboardFixture(25.0,75.0);
    }

    private void localAuthorizationChecks() throws Exception {
        HistoryEntry entry=savedLoginRecord();
        Context context=getTargetContext();
        String directory="acceptance-authorizations", alias="acceptance-grant-v1-";
        AuthorizedSessionStore store=new AuthorizedSessionStore(context,directory,alias);
        OAuthLogin.Credential personal=managedFixture(entry,"account-personal","plus","offline-access-one");
        OAuthLogin.Credential premium=managedFixture(entry,"account-premium","business_premium","offline-access-two");
        Map<String,Object> olderSavedGrant=ManagedOpenAi.protectedStorageFields(premium);
        olderSavedGrant.put("id",personal.idToken);
        OAuthLogin.Credential saved=ManagedOpenAi.restoreProtectedFields(olderSavedGrant,entry.account);
        AccountDashboard.Workspace current=new AccountDashboard.Workspace(premium.accountId,"Premium fixture","workspace",
                "business_premium",false,true,"member","premium");
        AccountDashboard.Workspace ownerWorkspace=new AccountDashboard.Workspace(premium.accountId,"Premium fixture","workspace",
                "business_premium",false,true,"owner","premium");
        AccountDashboard.Billing billing=new AccountDashboard.Billing(true,true,false,"month","EGP",
                null,null,null,null,"");
        AtomicBoolean rejectNextRead=new AtomicBoolean();
        CountDownLatch refreshArrived=new CountDownLatch(1), allowRefresh=new CountDownLatch(1), refreshReturning=new CountDownLatch(1);
        AtomicInteger dashboardReads=new AtomicInteger();
        AtomicReference<AccountDashboard.Workspace> liveWorkspace=new AtomicReference<>(current);
        AtomicInteger invoicesRead=new AtomicInteger();
        List<Integer> requestedOffsets=Collections.synchronizedList(new ArrayList<>());
        LoginFlow.ManagedGateway gateway=new LoginFlow.ManagedGateway() {
            @Override public AccountDashboard.Snapshot read(OAuthLogin.Credential grant,AccountDashboard.Request request) {
                if(!grant.accountId.equals(current.id())) throw new AssertionError("dashboard grant is scoped to wrong workspace");
                dashboardReads.incrementAndGet();
                long now=System.currentTimeMillis();
                boolean rejected=rejectNextRead.getAndSet(false);
                return new AccountDashboard.Snapshot(current.plan(),false,null,null,null,null,null,0L,0L,
                        List.of(),true,now,rejected?AccountDashboard.ReadState.REAUTHENTICATE:AccountDashboard.ReadState.READY,
                        liveWorkspace.get(),billing,null);
            }

            @Override public OAuthLogin.Credential refresh(OAuthLogin.Credential grant,AccountDashboard.Request request) {
                refreshArrived.countDown();
                try {
                    if(!allowRefresh.await(15,TimeUnit.SECONDS)) throw new AssertionError("test refresh not released");
                } catch (InterruptedException e) { throw new AssertionError(e); }
                refreshReturning.countDown();
                return managedFixture(entry,premium.accountId,premium.plan,"offline-rotation-after-logout");
            }

            @Override public AccountDashboard.MembersPage members(OAuthLogin.Credential grant,AccountDashboard.Request request,int offset) {
                if(!grant.accountId.equals(current.id())) throw new AssertionError("member grant is scoped to wrong workspace");
                requestedOffsets.add(offset);
                return new AccountDashboard.MembersPage(AccountDashboard.DetailState.READY,List.of(new AccountDashboard.Member(
                        "member-fixture",offset==0?"First member fixture":"Second page fixture","","member","premium",null,null,offset==0)),
                        26L,offset,25);
            }

            @Override public AccountDashboard.InvoicesPage invoices(OAuthLogin.Credential grant,AccountDashboard.Request request,
                                                                    AccountDashboard.Workspace workspace) {
                if(!grant.accountId.equals(current.id())||!workspace.id().equals(current.id())||!"owner".equals(workspace.role()))
                    throw new AssertionError("invoice call requires current owner");
                int read=invoicesRead.incrementAndGet();
                return new AccountDashboard.InvoicesPage(AccountDashboard.DetailState.READY,List.of(
                        new AccountDashboard.Invoice("paid","EGP",read==1?"100.25":"112.50",true,System.currentTimeMillis())));
            }
        };
        store.remove(entry.id);
        LoginActivity account=null;
        LoginFlow flow=null;
        try {
            check(store.save(entry,saved,()->true),"OpenAI grant saved using Android Keystore");
            File encrypted=new File(context.getNoBackupFilesDir(),directory+"/"+entry.id+".bin");
            String ciphertext=readUtf8(encrypted);
            KeyStore keys=KeyStore.getInstance("AndroidKeyStore");keys.load(null);
            check(!ciphertext.contains(saved.refresh)&&!ciphertext.contains(saved.access)&&!ciphertext.contains(entry.account)
                    && keys.getKey(alias+entry.id,null).getEncoded()==null,"local grant ciphertext and non-exportable key");
            OAuthLogin.Credential reopened=new AuthorizedSessionStore(context,directory,alias).load(entry.withName("Renamed fixture"));
            check(reopened!=null&&reopened.access.equals(saved.access)&&reopened.refresh.equals(saved.refresh)
                    && reopened.accountId.equals(premium.accountId)&&!reopened.canExportAt(System.currentTimeMillis()),
                    "new store restores the authorized workspace without replacing it with the older identity-token workspace");
            flow=new LoginFlow(repository,entry,OAuthLogin.Provider.OPENAI,false,store,gateway);
            LoginFlow approved=flow;
            main(()->approved.restore(reopened));
            waitFor(()->approved.dashboard!=null);
            LoginFlow.active=approved;
            account=(LoginActivity)startActivitySync(new Intent(context,LoginActivity.class).putExtra("record_id",entry.id)
                    .putExtra(LoginActivity.SHOW_ACCOUNT_INFO,true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            LoginActivity page=account;
            waitForOnMain(()->page.hasWindowFocus() && hasText(page.getWindow().getDecorView(),"当前工作空间：Premium fixture"));
            AccountDashboard.Snapshot offered=approved.dashboard;
            main(()->{approved.dashboard=null;page.updated();});
            waitForOnMain(()->hasText(page.getWindow().getDecorView(),"工作空间状态：暂未取得"));
            main(()->{
                View screen=page.getWindow().getDecorView();
                check(hasText(screen,"工作空间 ID："+premium.accountId),"verified current ID is visible when optional workspace data is unavailable");
                screen.findViewWithTag("account-workspace-copy-id").performClick();
                ClipData copied=page.getSystemService(ClipboardManager.class).getPrimaryClip();
                check(copied!=null&&premium.accountId.contentEquals(copied.getItemAt(0).getText())
                        && copied.getDescription().getExtras()!=null
                        && copied.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"),
                        "the current workspace ID is copied with sensitive clipboard protection");
                approved.dashboard=offered;page.updated();
            });
            waitForOnMain(()->hasText(page.getWindow().getDecorView(),"工作空间状态：当前登录可访问"));
            main(()->{
                View screen=page.getWindow().getDecorView();
                TextView membership=screen.findViewWithTag("account-workspace-membership");
                check(hasText(screen,"Business Premium")&&hasText(screen,"当前工作空间：Premium fixture")
                        && hasText(screen,"工作空间 ID："+premium.accountId)&&membership.getText().toString().contains("当前席位：Premium")
                        && screen.findViewWithTag("account-workspace-switch")==null
                        && !hasText(screen,"切换工作空间"),"reopened account view shows only the saved workspace, its plan and its seat");
                check(requestedOffsets.isEmpty()&&invoicesRead.get()==0,"dashboard refresh does not fetch roster pages or invoices");
                screen.findViewWithTag("account-workspace-members").performClick();
            });
            AlertDialog members=expectWorkspaceDialog(page,"工作空间成员与席位","工作空间角色：成员","当前席位：Premium","第 1 页 · 1 位成员 · 共 26 位");
            main(()->members.getWindow().getDecorView().findViewWithTag("workspace-members-next").performClick());
            expectWorkspaceDialog(page,"工作空间成员与席位","第 2 页 · 1 位成员 · 共 26 位",
                    "Second page fixture\n角色：成员 · 席位：Premium");
            int readsBeforeMembersRefresh=dashboardReads.get();
            main(()->members.getWindow().getDecorView().findViewWithTag("workspace-details-refresh").performClick());
            waitForOnMain(()->requestedOffsets.size()==3 && containsText(members.getWindow().getDecorView(),"第 2 页 · 1 位成员 · 共 26 位"));
            check(dashboardReads.get()==readsBeforeMembersRefresh+1 && requestedOffsets.equals(List.of(0,25,25)),
                    "member dialog refresh reloads account information and only the visible member page");
            main(()->members.getWindow().getDecorView().findViewWithTag("workspace-members-prev").performClick());
            expectWorkspaceDialog(page,"工作空间成员与席位","第 1 页 · 1 位成员 · 共 26 位");
            check(requestedOffsets.equals(List.of(0,25,25,0)),"member paging only reads the explicitly requested offset");
            closeWorkspaceDialog(page,members);

            main(()->page.getWindow().getDecorView().findViewWithTag("account-workspace-billing").performClick());
            AlertDialog memberBilling=expectWorkspaceDialog(page,"当前授权账单","结算币种：EGP","账单周期：每月",
                    "只有当前工作空间的所有者可以读取近期发票。");
            check(invoicesRead.get()==0,"non-owner keeps in-app billing summary without an invoice request");
            closeWorkspaceDialog(page,memberBilling);

            main(()->{
                approved.dashboard=new AccountDashboard.Snapshot(current.plan(),false,null,null,null,null,null,0L,0L,
                        List.of(),true,System.currentTimeMillis(),AccountDashboard.ReadState.READY,ownerWorkspace,billing,null);
                page.getWindow().getDecorView().findViewWithTag("account-workspace-billing").performClick();
            });
            AlertDialog ownerBilling=expectWorkspaceDialog(page,"当前授权账单","结算币种：EGP");
            waitForOnMain(()->containsText(ownerBilling.getWindow().getDecorView(),"实付金额：EGP 100.25"));
            check(invoicesRead.get()==1,"current owner sees recent invoices in the app");
            int readsBeforeBillingRefresh=dashboardReads.get();
            liveWorkspace.set(ownerWorkspace);
            main(()->ownerBilling.getWindow().getDecorView().findViewWithTag("workspace-details-refresh").performClick());
            waitForOnMain(()->containsText(ownerBilling.getWindow().getDecorView(),"实付金额：EGP 112.50"));
            check(dashboardReads.get()==readsBeforeBillingRefresh+1 && invoicesRead.get()==2,
                    "billing dialog refresh rereads account information and displays freshly returned invoices for the owner");
            liveWorkspace.set(current);
            main(()->ownerBilling.getWindow().getDecorView().findViewWithTag("workspace-details-refresh").performClick());
            waitForOnMain(()->containsText(ownerBilling.getWindow().getDecorView(),"只有当前工作空间的所有者可以读取近期发票。")
                    && !containsText(ownerBilling.getWindow().getDecorView(),"实付金额：EGP 112.50"));
            check(dashboardReads.get()==readsBeforeBillingRefresh+2 && invoicesRead.get()==2,
                    "billing refresh rereads the owner's role and hides old invoices without a new invoice request after losing access");
            closeWorkspaceDialog(page,ownerBilling);
            rejectNextRead.set(true);
            main(approved::refreshDashboard);
            check(refreshArrived.await(8,TimeUnit.SECONDS),"a rejected dashboard access refreshes the stored grant");
            main(()->page.getWindow().getDecorView().findViewWithTag("login-logout").performClick());
            clickDialog("退出登录");
            waitForOnMain(()->approved.closed && approved.credential==null
                    && page.getWindow().getDecorView().findViewWithTag("login-logout").getVisibility()==View.GONE);
            allowRefresh.countDown();
            check(refreshReturning.await(5,TimeUnit.SECONDS)
                    && !store.save(entry,saved,()->approved.current()!=null)
                    && new AuthorizedSessionStore(context,directory,alias).load(entry)==null,
                    "logout deletes the persisted grant and prevents a pending refresh from restoring it");
            keys.load(null);
            check(!keys.containsAlias(alias+entry.id),"logout removes the authorization Keystore key");
        } finally {
            allowRefresh.countDown();
            if(flow!=null) flow.close();
            if(account!=null) { LoginActivity page=account;main(page::finish);waitFor(page::isDestroyed); }
            store.remove(entry.id);
        }
    }

    private void dashboardRefreshChecks() throws Exception {
        HistoryEntry selected=savedLoginRecord();
        long now=System.currentTimeMillis();
        long localExpiry=now+TimeUnit.DAYS.toMillis(10);
        long otherExpiry=now+TimeUnit.DAYS.toMillis(2);
        long planExpiry=now+TimeUnit.DAYS.toMillis(20);
        long earlierPlanExpiry=now+TimeUnit.DAYS.toMillis(15);
        CountDownLatch prepared=new CountDownLatch(3);
        main(()->{
            repository.rename(selected.id,"Selected refresh fixture",ok->prepared.countDown());
            repository.manage(selected.id,localExpiry,true,ok->prepared.countDown());
            try(AccountData other=AccountData.accountOnly("other@example.com","OtherSyntheticPassword")) {
                repository.record(other,false,otherExpiry,ok->prepared.countDown());
            }
        });
        check(prepared.await(10,TimeUnit.SECONDS) && repository.entries().size()==2,"isolated dashboard refresh records saved");
        HistoryEntry sibling=repository.entries().stream().filter(entry->!entry.id.equals(selected.id)).findFirst().orElseThrow();
        OAuthLogin.Credential grant=managedFixture(selected,"workspace-retention-fixture","business_premium","offline-dashboard-refresh");
        AccountDashboard.Snapshot initial=dashboardRefreshFixture(grant,now,null,"business_premium","Initial workspace","EGP",48,72,1);
        AtomicReference<AccountDashboard.Snapshot> live=new AtomicReference<>(initial);
        AtomicInteger reads=new AtomicInteger();
        Context context=getTargetContext();
        AuthorizedSessionStore store=new AuthorizedSessionStore(context,"acceptance-refresh-authorization","acceptance-refresh-grant-");
        LoginFlow.ManagedGateway gateway=new LoginFlow.ManagedGateway() {
            @Override public AccountDashboard.Snapshot read(OAuthLogin.Credential credential,AccountDashboard.Request request) {
                if(credential!=grant) throw new AssertionError("dashboard refresh used another grant");
                reads.incrementAndGet();
                return live.get();
            }
        };
        try(LoginFlow flow=new LoginFlow(repository,selected,OAuthLogin.Provider.OPENAI,false,store,gateway)) {
            LoginActivity page=(LoginActivity)startActivitySync(new Intent(context,LoginActivity.class).putExtra("record_id",selected.id)
                    .putExtra(LoginActivity.SHOW_ACCOUNT_INFO,true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            try {
                flow.credential=grant;
                flow.dashboard=initial;
                showLoginFlow(page,flow);
                waitForOnMain(()->page.hasWindowFocus() && page.getWindow().getDecorView().findViewWithTag("account-reset").isEnabled());
                long entitlementExpiry=initial.workspaceEntitlementExpiresAt();
                check(entitlementExpiry>now && initial.billing().renewsAt()>now,"expiry fixture distinguishes entitlement and renewal from plan expiry");

                AccountDashboard.Snapshot updated=dashboardRefreshFixture(grant,now,planExpiry,"business","Updated workspace","USD",62,19,0);
                refreshAccountAndAwait(page,flow,live,updated);
                waitFor(()->repository.find(selected.id).expiresAt==planExpiry);
                main(()->{
                    View screen=page.getWindow().getDecorView();
                    TextView five=screen.findViewWithTag("account-five-hour");
                    TextView week=screen.findViewWithTag("account-seven-day");
                    TextView cards=screen.findViewWithTag("account-credits");
                    check(hasText(screen,"Business") && hasText(screen,"当前工作空间：Updated workspace")
                            && containsText(screen,"到期后不自动续订") && containsText(screen,"工作空间角色：所有者")
                            && containsText(screen,"当前席位：Premium") && containsText(screen,"Codex 点数：54.5")
                            && containsText(screen,"已达到 Codex 用量限制"),"account refresh updates plan, workspace, seat, billing and Codex details");
                    check(five.getText().toString().contains("62") && week.getText().toString().contains("19")
                            && cards.getText().toString().contains("0 张")
                            && !screen.findViewWithTag("account-reset").isEnabled() && !flow.resetUnresolved(),
                            "the independent refresh action updates both quota windows and disables the empty reset inventory");
                });
                EncryptedHistoryStore disk=new EncryptedHistoryStore(context);
                HistoryEntry persisted=disk.load().stream().filter(entry->entry.id.equals(selected.id)).findFirst().orElseThrow();
                check(persisted.expiresAt==planExpiry && persisted.recognizedAt==selected.recognizedAt && persisted.pinned
                        && persisted.name.equals("Selected refresh fixture") && persisted.originalText().equals(selected.originalText())
                        && repository.find(sibling.id).expiresAt==otherExpiry,
                        "the verified plan expiry persists only for the chosen record and preserves its other metadata");

                refreshAccountAndAwait(page,flow,live,dashboardRefreshFixture(grant,now,earlierPlanExpiry,"business","Earlier expiry","USD",62,19,0));
                waitFor(()->repository.find(selected.id).expiresAt==earlierPlanExpiry);
                refreshAccountAndAwait(page,flow,live,initial);
                refreshAccountAndAwait(page,flow,live,dashboardRefreshFixture(grant,now,now-1,"business","Past expiry","USD",62,19,0));
                check(repository.find(selected.id).expiresAt==earlierPlanExpiry && repository.find(sibling.id).expiresAt==otherExpiry
                        && reads.get()==4,"the latest valid date can shorten retention, and absent or past plan dates leave it intact");

                File pendingWrite=Files.createDirectory(new File(disk.file().getPath()+".new").toPath()).toFile();
                File blocker=new File(pendingWrite,"retention-write-blocker");
                try {
                    // An existing nonempty directory cannot be deleted or opened as AtomicFile's next version.
                    Files.createFile(blocker.toPath());
                    refreshAccountAndAwait(page,flow,live,dashboardRefreshFixture(grant,now,planExpiry,"business",
                            "Updated after write failure","USD",62,19,0));
                    main(()->{
                        View screen=page.getWindow().getDecorView();
                        check(!repository.failed() && repository.find(selected.id).expiresAt==earlierPlanExpiry
                                && hasText(screen,"当前工作空间：Updated after write failure")
                                && containsText(screen,"本机保留时间保存失败") && screen.findViewById(R.id.login_copy_account).isEnabled(),
                                "retention write failure preserves readable history, sign-in and refreshed account details");
                    });
                } finally {
                    Files.deleteIfExists(blocker.toPath());
                    Files.delete(pendingWrite.toPath());
                }
            } finally {
                main(page::finish);
                waitFor(page::isDestroyed);
            }
        }
    }

    private void refreshAccountAndAwait(LoginActivity page,LoginFlow flow,AtomicReference<AccountDashboard.Snapshot> live,
                                        AccountDashboard.Snapshot snapshot) throws Exception {
        live.set(snapshot);
        main(()->{
            Button refresh=page.getWindow().getDecorView().findViewWithTag("account-refresh");
            if(!refresh.isEnabled() || !"刷新全部信息".contentEquals(refresh.getText()) || !refresh.performClick())
                throw new AssertionError("the full account refresh action could not be clicked");
        });
        waitForOnMain(()->flow.dashboard==snapshot && !flow.dashboardBusy()
                && page.getWindow().getDecorView().findViewWithTag("account-refresh").isEnabled());
    }

    private AccountDashboard.Snapshot dashboardRefreshFixture(OAuthLogin.Credential grant,long now,Long expiry,String plan,
                                                                String name,String currency,double five,double week,long cards) {
        AccountDashboard.Workspace workspace=new AccountDashboard.Workspace(grant.accountId,name,"workspace",plan,false,true,"owner","premium");
        AccountDashboard.Billing billing=new AccountDashboard.Billing(true,"EGP".equals(currency),false,"month",currency,now+TimeUnit.DAYS.toMillis(30),
                null,null,null,"");
        AccountDashboard.UsageMetadata usage=new AccountDashboard.UsageMetadata(new AccountDashboard.CodexCredits(true,false,"54.5"),
                null,"rate_limit_reached",List.of(),false,true,false);
        return new AccountDashboard.Snapshot(plan,false,now-TimeUnit.DAYS.toMillis(1),expiry,
                now+TimeUnit.DAYS.toMillis(4),new AccountDashboard.Window(five,now+TimeUnit.HOURS.toMillis(1)),
                new AccountDashboard.Window(week,now+TimeUnit.DAYS.toMillis(1)),cards,cards,List.of(),
                true,now,AccountDashboard.ReadState.READY,workspace,billing,usage);
    }

    private AlertDialog expectWorkspaceDialog(LoginActivity page,String title,String... expected) throws Exception {
        AtomicReference<AlertDialog> found=new AtomicReference<>();
        waitForOnMain(()->{
            AlertDialog dialog=loginField(page,"workspaceDetails");
            if(dialog==null||!dialog.isShowing()) return false;
            View window=dialog.getWindow().getDecorView();
            if(!window.hasWindowFocus()||!hasText(window,title)) return false;
            for(String line:expected) if(!containsText(window,line)) return false;
            found.set(dialog);
            return true;
        });
        main(()->check((found.get().getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0,
                "current workspace details remain in a capture-protected app dialog"));
        return found.get();
    }

    private boolean containsText(View view,String text) {
        if(view instanceof TextView line && line.getText().toString().contains(text)) return true;
        if(view instanceof ViewGroup group) {
            for(int index=0;index<group.getChildCount();index++)
                if(containsText(group.getChildAt(index),text)) return true;
        }
        return false;
    }

    private void closeWorkspaceDialog(LoginActivity page,AlertDialog dialog) throws Exception {
        main(()->dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick());
        waitForOnMain(()->!dialog.isShowing()&&page.hasWindowFocus());
    }

    private OAuthLogin.Credential managedFixture(HistoryEntry entry,String account,String plan,String accessMarker) {
        long now=System.currentTimeMillis();
        Map<String,Object> identity=LoginJson.object("chatgpt_account_id",account,"chatgpt_user_id","fixture-user","chatgpt_plan_type",plan);
        String id=fixtureJwt(LoginJson.object("email",entry.account,"exp",now/1000+3600,"https://api.openai.com/auth",identity));
        String access=fixtureJwt(LoginJson.object("email",entry.account,"exp",now/1000+3600,"https://api.openai.com/auth",identity,"jti",accessMarker));
        return new OAuthLogin(OAuthLogin.Provider.OPENAI,entry.account).parseTokens(LoginJson.encode(LoginJson.object(
                "access_token",access,"refresh_token","offline-synthetic-refresh","id_token",id,"expires_in",3600)),now);
    }

    private String fixtureJwt(Map<String,Object> claims) {
        return "header."+Base64.getUrlEncoder().withoutPadding().encodeToString(LoginJson.encode(claims).getBytes(StandardCharsets.UTF_8))+".synthetic";
    }

    private String openAiTokens(String email,String workspace,String access,String refresh) {
        String id=fixtureJwt(LoginJson.object("email",email,"https://api.openai.com/auth",
                LoginJson.object("chatgpt_account_id",workspace,"chatgpt_user_id",workspace+"-user","chatgpt_plan_type","plus")));
        return LoginJson.encode(LoginJson.object("access_token",access,"refresh_token",refresh,"id_token",id,"expires_in",3600));
    }

    private AccountDashboard.Snapshot dashboardFixture(double fiveHours,double sevenDays) {
        long now=System.currentTimeMillis();
        return new AccountDashboard.Snapshot("business_premium",false,now-TimeUnit.DAYS.toMillis(6),now+TimeUnit.DAYS.toMillis(30),
                now+TimeUnit.DAYS.toMillis(11),
                new AccountDashboard.Window(fiveHours,now+TimeUnit.HOURS.toMillis(3)),
                new AccountDashboard.Window(sevenDays,now+TimeUnit.DAYS.toMillis(2)),
                1L,null,Collections.emptyList(),true,now,AccountDashboard.ReadState.READY);
    }

    private void dashboardUiChecks(LoginActivity page, LoginFlow flow) throws Exception {
        AccountDashboard.Snapshot snapshot=flow.dashboard;
        main(()->{
            View screen=page.getWindow().getDecorView();
            TextView plan=screen.findViewWithTag("account-plan"), expiry=screen.findViewWithTag("account-expiry");
            TextView workspaceStart=screen.findViewWithTag("account-workspace-subscription-start");
            TextView workspaceExpiry=screen.findViewWithTag("account-workspace-entitlement-expiry");
            TextView fiveHours=screen.findViewWithTag("account-five-hour"), week=screen.findViewWithTag("account-seven-day");
            TextView credits=screen.findViewWithTag("account-credits");
            DashboardUsageBar fiveBar=screen.findViewWithTag("account-five-hour-bar"), weekBar=screen.findViewWithTag("account-seven-day-bar");
            Button reset=screen.findViewWithTag("account-reset");
            check(plan.getText().toString().contains("Business Premium") && expiry.getText().toString().contains("套餐到期日期")
                    && !expiry.getText().toString().contains("暂未取得"),"account page renders the service plan and subscription expiry");
            java.text.DateFormat dates=java.text.DateFormat.getDateTimeInstance();
            check(workspaceStart.getText().toString().equals(page.getString(R.string.login_dashboard_workspace_subscription_start,
                        dates.format(new Date(snapshot.subscriptionStartsAt()))))
                    && workspaceExpiry.getText().toString().equals(page.getString(R.string.login_dashboard_workspace_entitlement_expiry,
                        dates.format(new Date(snapshot.workspaceEntitlementExpiresAt()))))
                    && expiry.getText().toString().equals(page.getString(R.string.login_dashboard_expiry,
                        dates.format(new Date(snapshot.subscriptionExpiresAt())))),
                    "workspace subscription start, plan expiry and workspace entitlement expiry show distinct dates");
            check(fiveHours.getText().toString().contains("25") && week.getText().toString().contains("75")
                    && fiveHours.getText().toString().contains("重置") && week.getText().toString().contains("重置"),"account page renders both exact quota windows and countdowns");
            AppPalette colors=AppPalette.from(page);
            check(fiveBar.band()==DashboardUsageBar.Band.MEDIUM && fiveBar.fraction()==.25
                    && weekBar.band()==DashboardUsageBar.Band.HIGH && weekBar.fraction()==.75
                    && fiveHours.getCurrentTextColor()==colors.yellowText && week.getCurrentTextColor()==colors.greenText,
                    "round usage tracks use the real remaining fraction and semantic bands");
            check(plan.getBackground() instanceof android.graphics.drawable.GradientDrawable badge
                    && badge.getColor().getDefaultColor()==colors.premium.fill(),
                    "Business Premium displays a tier-colored background");
            fiveBar.setRemaining(50.0);
            check(fiveBar.band()==DashboardUsageBar.Band.HIGH,"exactly 50 percent selects green");
            fiveBar.setRemaining(49.99);
            check(fiveBar.band()==DashboardUsageBar.Band.MEDIUM,"just below 50 percent selects yellow");
            fiveBar.setRemaining(24.99);
            check(fiveBar.band()==DashboardUsageBar.Band.LOW,"just below 25 percent selects red");
            fiveBar.setRemaining(0.0);
            check(fiveBar.band()==DashboardUsageBar.Band.LOW && fiveBar.labelColor()==colors.redText
                    && fiveBar.fraction()==0,"zero is a real red-band quota with an empty track");
            fiveBar.setRemaining(null);
            check(fiveBar.band()==DashboardUsageBar.Band.UNKNOWN && fiveBar.labelColor()==colors.muted
                    && fiveBar.fraction()==0 && fiveBar.getImportantForAccessibility()==View.IMPORTANT_FOR_ACCESSIBILITY_NO,
                    "missing quota stays neutral with an empty decorative track");
            fiveBar.setRemaining(25.0);
            check(credits.getText().toString().contains("1 张") && reset.isEnabled(),"known available credit exposes an enabled user action");
            reset.performClick();
            check(!flow.dashboardBusy() && flow.dashboard==snapshot,"opening reset confirmation does not start a request");
        });
        if (Build.VERSION.SDK_INT>=29) {
            waitForOnMain(()->WindowInspector.getGlobalWindowViews().stream().anyMatch(window->hasText(window,"确认使用")));
            main(()->{
                View dialog=WindowInspector.getGlobalWindowViews().stream().filter(window->hasText(window,"确认使用"))
                        .findFirst().orElseThrow();
                check(dialog.getLayoutParams() instanceof WindowManager.LayoutParams params
                        && (params.flags&WindowManager.LayoutParams.FLAG_SECURE)!=0,"reset confirmation window remains capture protected");
                View cancel=dialog.findViewById(android.R.id.button2);
                if (cancel==null || !cancel.performClick()) throw new AssertionError("could not cancel the reset confirmation");
            });
            waitForOnMain(()->WindowInspector.getGlobalWindowViews().stream().noneMatch(window->hasText(window,"确认使用")));
        } else sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        main(()->check(!flow.dashboardBusy() && flow.dashboard==snapshot,"cancelling the confirmation does not consume a credit"));

        main(()->page.getWindow().getDecorView().findViewWithTag("account-workspace-billing").performClick());
        AlertDialog billing=expectWorkspaceDialog(page,"当前授权账单","工作空间 ID："+flow.credential.accountId,
                "当前授权暂未返回更多账单信息。");
        closeWorkspaceDialog(page,billing);

        java.text.NumberFormat numbers=java.text.NumberFormat.getNumberInstance(page.getResources().getConfiguration().getLocales().get(0));
        numbers.setMaximumFractionDigits(2);
        checkQuotaLabels(page,flow,49.99,24.99,numbers.format(49.99)+"%",numbers.format(24.99)+"%",
                "two-decimal labels stay on the correct side of both color boundaries");
        checkQuotaLabels(page,flow,49.999,24.999,"<"+numbers.format(50)+"%","<"+numbers.format(25)+"%",
                "rounding across an impending threshold uses a less-than label");
        checkQuotaLabels(page,flow,.001,0,"<"+numbers.format(.01)+"%",numbers.format(0)+"%",
                "a tiny positive percent stays distinct from exact zero");

        main(()->{
            flow.dashboard=new AccountDashboard.Snapshot(snapshot.plan(),snapshot.planFromAuthorization(),null,snapshot.subscriptionExpiresAt(),null,
                    snapshot.fiveHours(),snapshot.sevenDays(),0L,0L,Collections.emptyList(),true,snapshot.readAt(),snapshot.readState());
            page.updated();
        });
        waitForOnMain(()->!page.getWindow().getDecorView().findViewWithTag("account-reset").isEnabled());
        main(()->{
            TextView credits=page.getWindow().getDecorView().findViewWithTag("account-credits");
            check(credits.getText().toString().contains("0 张"),"zero credits are displayed and disable the reset button");
            TextView workspaceStart=page.getWindow().getDecorView().findViewWithTag("account-workspace-subscription-start");
            TextView workspaceExpiry=page.getWindow().getDecorView().findViewWithTag("account-workspace-entitlement-expiry");
            check("工作空间订阅开始日期：暂未取得".contentEquals(workspaceStart.getText())
                    && "工作空间权益到期日期：暂未取得".contentEquals(workspaceExpiry.getText()),
                    "missing workspace dates stay unknown on a Business plan");
        });
    }

    private void checkQuotaLabels(LoginActivity page,LoginFlow flow,double five,double seven,
                                  String expectedFive,String expectedSeven,String label) throws Exception {
        main(()->{flow.dashboard=dashboardFixture(five,seven);page.updated();});
        waitForOnMain(()->{
            View screen=page.getWindow().getDecorView();
            TextView fiveLabel=screen.findViewWithTag("account-five-hour"), sevenLabel=screen.findViewWithTag("account-seven-day");
            return fiveLabel.getText().toString().startsWith("剩余 "+expectedFive)
                    && sevenLabel.getText().toString().startsWith("剩余 "+expectedSeven);
        });
        check(true,label);
    }
    private void clearRepository() throws Exception {
        CountDownLatch latch = new CountDownLatch(1); boolean[] ok = {false};
        main(() -> repository.clear(success -> { ok[0] = success; latch.countDown(); }));
        if (!latch.await(10, TimeUnit.SECONDS) || !ok[0]) throw new AssertionError("cannot clear QA repository");
    }
    private TextView text(int id) { return activity.findViewById(id); }
    private static String readUtf8(File file) throws java.io.IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
    private void click(int id) { if (!activity.findViewById(id).performClick()) throw new AssertionError("click failed " + id); }
    private String clipboard() {
        return clipboard(activity);
    }
    private String clipboard(Activity owner) {
        ClipData clip = owner.getSystemService(ClipboardManager.class).getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0 || clip.getItemAt(0).getText() == null) {
            throw new AssertionError("Clipboard has no text; app window focused=" + owner.hasWindowFocus());
        }
        return clip.getItemAt(0).getText().toString();
    }
    private void checkCurrentCode(String value, String label) {
        checkCode(value, OtpParameters.DEFAULT, label);
    }
    private void checkCode(String value, OtpParameters parameters, String label) {
        long now = Totp.now(); byte[] key = Base32.decode(SECRET);
        check(value.matches("[0-9]{" + parameters.digits + "}") && (value.equals(Totp.generate(key, now, parameters)) || value.equals(Totp.generate(key, now - 1, parameters))), label);
        Arrays.fill(key, (byte) 0);
    }
    private void check(boolean value, String label) {
        if (!value) throw new AssertionError(label); passed++;
        Bundle status = new Bundle(); status.putString("stream", "PASS " + label + "\n"); sendStatus(0, status);
    }
    private void main(Runnable action) {
        final Throwable[] failure = new Throwable[1];
        runOnMainSync(() -> {
            try {
                if (activity != null && !activity.isDestroyed()) activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                action.run();
            } catch (Throwable error) { failure[0] = error; }
        });
        waitForIdleSync();
        if (failure[0] != null) throw new AssertionError("QA main-thread check failed", failure[0]);
    }
    private void waitFor(BooleanSupplier condition) throws Exception {
        long until = SystemClock.elapsedRealtime() + (Build.FINGERPRINT.contains("generic") ? 60000 : 10000);
        while (!condition.getAsBoolean()) {
            if (SystemClock.elapsedRealtime() > until) throw new AssertionError("timed out waiting for state");
            SystemClock.sleep(40);
        }
    }
}
