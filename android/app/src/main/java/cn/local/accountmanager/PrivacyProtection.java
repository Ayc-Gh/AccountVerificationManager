package cn.local.accountmanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.os.PersistableBundle;
import android.view.WindowManager;

/** Apply the same capture policy to every window that can display credentials. */
public final class PrivacyProtection {
    private PrivacyProtection() {}

    public static void apply(Activity activity) {
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(false);
    }

    public static AlertDialog show(AlertDialog.Builder builder) {
        AlertDialog dialog = builder.create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        return dialog;
    }

    public static void copySensitive(Context context,String value) {
        ClipData clip=ClipData.newPlainText(context.getString(R.string.app_name),value);
        PersistableBundle attributes=new PersistableBundle();
        attributes.putBoolean("android.content.extra.IS_SENSITIVE",true);
        clip.getDescription().setExtras(attributes);
        context.getSystemService(ClipboardManager.class).setPrimaryClip(clip);
    }
}
