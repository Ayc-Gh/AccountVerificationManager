package cn.local.accountmanager.qr;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.*;
import android.widget.*;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import cn.local.accountmanager.AppPalette;
import cn.local.accountmanager.core.QrDecoder;
import cn.local.accountmanager.R;
import cn.local.accountmanager.PrivacyProtection;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Delegates capture/selection to system apps, then decodes on this device. */
public final class QrImportActivity extends Activity {
    public static final String MODE = "mode", PHOTO = "photo", UPLOAD = "upload", TEXT = "qr_text", ERROR = "qr_error";
    private static final int IMAGE_REQUEST = 201;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Uri photoUri, imageUri;
    private boolean launched;
    private TextView message;
    private ProgressBar progress;
    private AppPalette palette;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        PrivacyProtection.apply(this);
        palette = AppPalette.from(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true); scroll.setBackgroundColor(palette.background);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL); layout.setGravity(Gravity.CENTER_VERTICAL);
        int padding = AppPalette.dp(this, 24); layout.setPadding(padding, padding, padding, padding);
        scroll.addView(layout);

        LinearLayout card = new LinearLayout(this); card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(palette.shape(this, palette.surface, 18, true));
        int inset = AppPalette.dp(this, 16); card.setPadding(inset, inset, inset, inset);
        layout.addView(card, new LinearLayout.LayoutParams(-1, -2));
        TextView title = new TextView(this);
        title.setText(R.string.qr_import_title); title.setTextSize(20); title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(palette.ink); card.addView(title, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout status = new LinearLayout(this); status.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams statusLayout = new LinearLayout.LayoutParams(-1, -2);
        statusLayout.topMargin = AppPalette.dp(this, 10); card.addView(status, statusLayout);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        progress.setIndeterminateTintList(ColorStateList.valueOf(palette.accent));
        progress.setVisibility(View.GONE); progress.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams progressLayout = new LinearLayout.LayoutParams(AppPalette.dp(this, 24), AppPalette.dp(this, 24));
        progressLayout.setMarginEnd(AppPalette.dp(this, 10)); status.addView(progress, progressLayout);
        message = new TextView(this); message.setTextSize(15); message.setTextColor(palette.muted);
        message.setText(R.string.qr_import_opening); message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.addView(message, new LinearLayout.LayoutParams(0, -2, 1));

        Button cancel = new Button(this); cancel.setText(R.string.qr_import_cancel); cancel.setAllCaps(false);
        cancel.setMinHeight(AppPalette.dp(this, 48)); cancel.setTextColor(palette.ink);
        cancel.setBackgroundTintList(ColorStateList.valueOf(palette.subtle)); cancel.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams cancelLayout = new LinearLayout.LayoutParams(-1, -2);
        cancelLayout.topMargin = AppPalette.dp(this, 14); card.addView(cancel, cancelLayout);
        setContentView(scroll);
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            ViewCompat.setOnApplyWindowInsetsListener(scroll, (view, insets) -> {
                Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
            ViewCompat.requestApplyInsets(scroll);
        }
        if (state != null) {
            launched = state.getBoolean("launched");
            String photo = state.getString("photo_uri"), image = state.getString("image_uri");
            if (photo != null) photoUri = Uri.parse(photo);
            if (image != null) imageUri = Uri.parse(image);
        }
        if (imageUri != null) decode();
        else if (!launched) openImage();
    }

    private void openImage() {
        launched = true;
        try {
            Intent intent;
            if (PHOTO.equals(getIntent().getStringExtra(MODE))) {
                File directory = new File(getCacheDir(), "qr-photos");
                if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException();
                File[] stale = directory.listFiles();
                if (stale != null) for (File file : stale)
                    if (file.getName().startsWith("capture-") && file.lastModified() < System.currentTimeMillis() - 86400000L) file.delete();
                File photo = File.createTempFile("capture-", ".jpg", directory);
                photoUri = FileProvider.getUriForFile(this, getPackageName() + ".qr-photos", photo);
                intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, photoUri);
                intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                intent.setClipData(ClipData.newRawUri("二维码照片", photoUri));
                message.setText(R.string.qr_import_photo_hint);
            } else {
                intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
                message.setText(R.string.qr_import_upload_hint);
            }
            startActivityForResult(intent, IMAGE_REQUEST);
        } catch (ActivityNotFoundException e) { fail("未找到可用的相机或图片选择应用，请使用另一种导入方式。"); }
        catch (IOException | SecurityException e) { fail("无法打开图片，请重试。"); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != IMAGE_REQUEST) return;
        if (result != RESULT_OK) { finish(); return; }
        imageUri = PHOTO.equals(getIntent().getStringExtra(MODE)) ? photoUri : data == null ? null : data.getData();
        if (imageUri == null) { fail("未取得图片，请重新拍照或上传。"); return; }
        decode();
    }

    private void decode() {
        progress.setVisibility(View.VISIBLE);
        message.setText(R.string.qr_import_decoding);
        worker.execute(() -> {
            try {
                List<String> choices = QrImageReader.read(getContentResolver(), imageUri);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (choices.size() == 1) complete(choices.get(0));
                    else {
                        progress.setVisibility(View.GONE);
                        message.setText("请选择要导入的二维码。");
                        String[] labels = new String[choices.size()];
                        for (int i = 0; i < labels.length; i++) labels[i] = (i + 1) + ". " + QrDecoder.describe(choices.get(i));
                        AlertDialog picker = PrivacyProtection.show(new AlertDialog.Builder(this).setTitle("选择要识别的 2FA 二维码")
                                .setItems(labels, (dialog, which) -> complete(choices.get(which)))
                                .setNegativeButton("取消", (dialog, which) -> finish()).setOnCancelListener(dialog -> finish()));
                        picker.getListView().setDivider(new ColorDrawable(palette.line));
                        picker.getListView().setDividerHeight(AppPalette.dp(this, 1));
                        picker.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(palette.ink);
                    }
                });
            } catch (Exception e) {
                final String error = e instanceof IllegalArgumentException ? e.getMessage() : "无法读取图片，请选择清晰且有效的图片。";
                runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) fail(error); });
            }
        });
    }
    private void complete(String text) { setResult(RESULT_OK, new Intent().putExtra(TEXT, text)); finish(); }
    private void fail(String error) { setResult(RESULT_CANCELED, new Intent().putExtra(ERROR, error)); finish(); }
    @Override protected void onSaveInstanceState(Bundle out) {
        out.putBoolean("launched", launched);
        if (photoUri != null) out.putString("photo_uri", photoUri.toString());
        if (imageUri != null) out.putString("image_uri", imageUri.toString());
        super.onSaveInstanceState(out);
    }
    @Override protected void onDestroy() {
        worker.shutdownNow();
        if (isFinishing() && photoUri != null) {
            revokeUriPermission(photoUri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            try { getContentResolver().delete(photoUri, null, null); } catch (RuntimeException ignored) { }
        }
        super.onDestroy();
    }
}
