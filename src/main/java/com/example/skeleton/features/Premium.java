package com.example.skeleton.features;

import android.content.Context;
import android.content.SharedPreferences;

import com.example.skeleton.Feature;
import com.example.skeleton.Main;
import com.example.skeleton.Prefs;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_account;

import java.lang.reflect.Method;
import java.util.List;

/** Только интерфейс на этом устройстве: сервер премиум-функции не выдаёт. */
public final class Premium implements Feature {
    private static final String ON = "local_premium";

    @Override
    public void register() {
        Prefs.register(ON);
    }

    private static SharedPreferences store() {
        return ApplicationLoader.applicationContext
                .getSharedPreferences("herogramm_premium", Context.MODE_PRIVATE);
    }

    /** Ставит локальный премиум и выбранный статус на объект своего пользователя. */
    private static void apply(Object object) {
        if (!Prefs.get(ON) || !(object instanceof TLRPC.User)) return;
        TLRPC.User user = (TLRPC.User) object;
        if (!user.self) return;
        user.premium = true;
        long document = store().getLong("status_" + user.id, 0);
        if (document != 0) {
            TLRPC.TL_emojiStatus status = new TLRPC.TL_emojiStatus();
            status.document_id = document;
            user.emoji_status = status;
        }
    }

    @Override
    public void install(List<XC_MethodHook.Unhook> hooks) throws Exception {
        hooks.add(XposedBridge.hookMethod(UserConfig.class.getDeclaredMethod("isPremium"),
                new XC_MethodHook() {
                    @Override
                    public void afterHookedMethod(MethodHookParam param) {
                        if (Prefs.get(ON)) param.setResult(true);
                    }
                }));
        hooks.add(XposedBridge.hookMethod(UserConfig.class.getDeclaredMethod("getCurrentUser"),
                new XC_MethodHook() {
                    @Override
                    public void afterHookedMethod(MethodHookParam param) {
                        apply(param.getResult());
                    }
                }));
        hooks.addAll(XposedBridge.hookAllMethods(org.telegram.messenger.MessagesController.class,
                "putUser", new XC_MethodHook() {
                    @Override
                    public void beforeHookedMethod(MethodHookParam param) {
                        apply(param.args[0]);
                    }
                }));
        // Смену статуса запоминаем у себя: сервер без подписки её отклонит
        for (Method method : ConnectionsManager.class.getDeclaredMethods()) {
            if (!method.getName().equals("sendRequestInternal")) continue;
            method.setAccessible(true);
            hooks.add(XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                public void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!Prefs.get(ON) || !(param.args[0] instanceof TL_account.updateEmojiStatus)) return;
                        TLRPC.EmojiStatus status = ((TL_account.updateEmojiStatus) param.args[0]).emoji_status;
                        long self = UserConfig.getInstance(UserConfig.selectedAccount).getClientUserId();
                        long document = status instanceof TLRPC.TL_emojiStatus
                                ? ((TLRPC.TL_emojiStatus) status).document_id : 0;
                        store().edit().putLong("status_" + self, document).apply();
                        param.setResult(null);
                    } catch (Throwable t) {
                        Main.log("premium status", t);
                    }
                }
            }));
        }
    }

    @Override
    public void settings(Ui ui) {
        ui.header("Локальный премиум");
        ui.check("Включить (после перезапуска)", ON);
    }
}
