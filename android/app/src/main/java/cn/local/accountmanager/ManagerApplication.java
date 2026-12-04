package cn.local.accountmanager;

import android.app.Application;
import cn.local.accountmanager.storage.*;

public final class ManagerApplication extends Application {
    public HistoryRepository history;
    public AuthorizedSessionStore authorizations;
    @Override public void onCreate() {
        super.onCreate();
        history = new HistoryRepository(new EncryptedHistoryStore(this));
        authorizations = new AuthorizedSessionStore(this);
        history.listen(() -> {
            if (history.loaded() && !history.failed()) {
                authorizations.prune(() -> history.failed()?null:history.entries());
            }
        });
        history.load();
    }
}
