package com.example.skeleton;

import android.view.View;
import android.widget.Toast;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.MessageSendPreview;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Пункты в меню, которое открывается зажатием кнопки отправки вложения. */
final class SendMenu {
    enum Action { RENAME, STRIP, STRIP_RENAME, AS_IS }

    private static final class Sender {
        View button;
        View.OnClickListener listener;
    }

    private static final Map<Object, Sender> SENDERS = new WeakHashMap<>();
    private static Action pending;
    private static long expires;
    private static boolean clicking;
    private static boolean taken;

    private SendMenu() {
    }

    /** Выбранное действие для хуков отправки. Одноразовое. */
    static synchronized Action take() {
        if (pending == null || System.currentTimeMillis() > expires) return null;
        Action action = pending;
        taken = true;
        if (!clicking) pending = null;
        return action;
    }

    static void install(List<XC_MethodHook.Unhook> hooks) {
        Set<XC_MethodHook.Unhook> button = XposedBridge.hookAllMethods(
                MessageSendPreview.class, "setSendButton", new XC_MethodHook() {
                    @Override
                    public void afterHookedMethod(MethodHookParam param) {
                        for (Object arg : param.args) {
                            // Только вложения: у меню обычного сообщения слушатель другой
                            if (arg instanceof View.OnClickListener && param.getResult() instanceof View
                                    && arg.getClass().getName().contains("ChatAttachAlert")) {
                                Sender sender = new Sender();
                                sender.button = (View) param.getResult();
                                sender.listener = (View.OnClickListener) arg;
                                SENDERS.put(param.thisObject, sender);
                            }
                        }
                    }
                });
        Set<XC_MethodHook.Unhook> options = XposedBridge.hookAllMethods(
                MessageSendPreview.class, "setItemOptions", new XC_MethodHook() {
                    @Override
                    public void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Sender sender = SENDERS.get(param.thisObject);
                            if (sender != null) addItems((ItemOptions) param.args[0], sender);
                        } catch (Throwable t) {
                            Main.log("send menu", t);
                        }
                    }
                });
        hooks.addAll(button);
        hooks.addAll(options);
        if (button.isEmpty() || options.isEmpty()) {
            throw new IllegalStateException("меню отправки не найдено");
        }
    }

    private static void addItems(ItemOptions options, Sender sender) {
        if (Prefs.get(Prefs.STRIP)) {
            options.add(R.drawable.msg_delete, "Без метаданных", () -> choose(Action.STRIP, sender));
        }
        if (Prefs.get(Prefs.RENAME)) {
            options.add(R.drawable.msg_edit, "Переименовать", () -> choose(Action.RENAME, sender));
        }
        if (Prefs.get(Prefs.STRIP) && Prefs.get(Prefs.RENAME)) {
            options.add(R.drawable.msg_edit, "Очистить и переименовать",
                    () -> choose(Action.STRIP_RENAME, sender));
        }
        if (Prefs.get(Prefs.STRIP_ALWAYS)) {
            options.add(R.drawable.msg_sendfile, "Без изменений", () -> choose(Action.AS_IS, sender));
        }
    }

    /** Запоминает действие и нажимает обычную кнопку отправки. */
    private static void choose(Action action, Sender sender) {
        synchronized (SendMenu.class) {
            pending = action;
            expires = System.currentTimeMillis() + 60_000;
            clicking = true;
            taken = false;
        }
        try {
            sender.listener.onClick(sender.button);
        } finally {
            synchronized (SendMenu.class) {
                clicking = false;
                if (taken) pending = null;
            }
        }
        AndroidUtilities.runOnUIThread(() -> {
            synchronized (SendMenu.class) {
                if (taken) return;
            }
            Toast.makeText(ApplicationLoader.applicationContext,
                    "Herogramm не перехватил отправку, проверьте файл", Toast.LENGTH_LONG).show();
        }, 2000);
    }
}
