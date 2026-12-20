package jp.realryo1.hud;

import android.app.Application;
import android.util.Log;

import rikka.sui.Sui;

/**
 * 起動時に Sui を初期化する Application クラス。
 * Sui 非導入端末では通常の Shizuku がそのまま使われる。
 */
public final class HudApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        try {
            boolean isSui = Sui.init(getPackageName());
            Log.d("FrameHUD", "Sui.init=" + isSui);
        } catch (Throwable t) {
            Log.d("FrameHUD", "Sui.init skipped: " + t.getMessage());
        }
    }
}
