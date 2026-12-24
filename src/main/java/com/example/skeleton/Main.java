package com.example.skeleton;

import android.util.Log;
import android.view.View;

import com.example.skeleton.ui.HerogrammFragment;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.SettingsActivity;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Точка входа DEX. Плагин вызывает initAndStart(), showSettings() и onUnload(). */
public final class Main {
    private static final String TAG = "Herogramm";
    private static final int SETTINGS_ROW_ID = 0x4865726F;
    private static final List<XC_MethodHook.Unhook> HOOKS = new ArrayList<>();
    private static boolean started;
    private static Runnable updateCheck;
    private static String version = "";

    private Main() {
    }

    public static synchronized void initAndStart() {
        if (started) return;
        started = true;
        Prefs.init(ApplicationLoader.applicationContext);
        SendHooks.cleanOldFiles();
        Features.start(HOOKS);
        // Каждая функция ставится отдельно: сбой одной не ломает остальные
        run("settings", Main::hookSettings);
        run("spam", Main::hookSpamFilter);
        run("send", () -> SendHooks.install(HOOKS));
        run("send menu", () -> SendMenu.install(HOOKS));
    }

    public static synchronized void onUnload() {
        for (XC_MethodHook.Unhook hook : HOOKS) {
            try {
                hook.unhook();
            } catch (Throwable t) {
                log("unhook", t);
            }
        }
        HOOKS.clear();
        Features.stop();
        updateCheck = null;
        started = false;
    }

    /** Плагин передаёт свою версию и проверку обновлений (она написана на Python). */
    public static void setHost(Runnable check, String pluginVersion) {
        updateCheck = check;
        version = pluginVersion;
    }

    public static String version() {
        return version;
    }

    public static void checkUpdates() {
        if (updateCheck != null) updateCheck.run();
    }

    public static boolean isAutoCheck() {
        return Prefs.get(Prefs.AUTO_CHECK);
    }

    public static void showSettings() {
        BaseFragment last = LaunchActivity.getLastFragment();
        if (last != null) last.presentFragment(new HerogrammFragment());
    }

    public static void log(String where, Throwable t) {
        Log.e(TAG, where, t);
    }

    private interface Step {
        void run() throws Exception;
    }

    private static void run(String name, Step step) {
        try {
            step.run();
        } catch (Throwable t) {
            log("hook " + name, t);
        }
    }

    /** Строка Herogramm сразу под настройками exteraGram. */
    private static void hookSettings() throws Exception {
        for (Method method : SettingsActivity.class.getDeclaredMethods()) {
            if (method.getName().equals("fillItems") && method.getParameterTypes().length == 2) {
                method.setAccessible(true);
                HOOKS.add(XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override
                    @SuppressWarnings("unchecked")
                    public void afterHookedMethod(MethodHookParam param) {
                        try {
                            addRow((ArrayList<UItem>) param.args[0]);
                        } catch (Throwable t) {
                            log("fillItems", t);
                        }
                    }
                }));
            } else if (method.getName().equals("onClick") && method.getParameterTypes().length == 5) {
                method.setAccessible(true);
                HOOKS.add(XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override
                    public void beforeHookedMethod(MethodHookParam param) {
                        try {
                            UItem item = (UItem) param.args[0];
                            if (item != null && item.id == SETTINGS_ROW_ID) {
                                ((BaseFragment) param.thisObject).presentFragment(new HerogrammFragment());
                                param.setResult(null);
                            }
                        } catch (Throwable t) {
                            log("onClick", t);
                        }
                    }
                }));
            }
        }
    }

    private static void addRow(ArrayList<UItem> items) {
        String extera = LocaleController.getString(R.string.Preferences);
        int position = items.size();
        for (int i = 0; i < items.size(); i++) {
            UItem item = items.get(i);
            if (item.id == SETTINGS_ROW_ID) return;
            String text = item.text == null ? "" : item.text.toString();
            if (position == items.size() && (text.equals(extera) || text.toLowerCase().contains("extera"))) {
                position = i + 1;
            }
        }
        items.add(position, SettingsActivity.SettingCell.Factory.of(
                SETTINGS_ROW_ID, 0xFF7B5CFA, 0xFF5B3CDA, R.drawable.msg_settings, "Herogramm"));
    }

    private static void hookSpamFilter() throws Exception {
        Method measure = org.telegram.ui.Cells.ChatMessageCell.class
                .getDeclaredMethod("onMeasure", int.class, int.class);
        measure.setAccessible(true);
        HOOKS.add(XposedBridge.hookMethod(measure, new XC_MethodHook() {
            @Override
            public void afterHookedMethod(MethodHookParam param) {
                try {
                    SpamFilter.collapse((org.telegram.ui.Cells.ChatMessageCell) param.thisObject);
                } catch (Throwable t) {
                    log("collapse", t);
                }
            }
        }));

        for (Method method : ChatActivity.class.getDeclaredMethods()) {
            if (method.getName().equals("processNewMessages") && method.getParameterTypes().length == 2) {
                method.setAccessible(true);
                HOOKS.add(XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override
                    @SuppressWarnings("unchecked")
                    public void beforeHookedMethod(MethodHookParam param) {
                        try {
                            ArrayList<MessageObject> messages = (ArrayList<MessageObject>) param.args[0];
                            if (messages != null) param.args[0] = SpamFilter.filter(messages);
                        } catch (Throwable t) {
                            log("processNewMessages", t);
                        }
                    }
                }));
            }
        }

        Method load = ChatActivity.class.getDeclaredMethod(
                "didReceivedNotification", int.class, int.class, Object[].class);
        HOOKS.add(XposedBridge.hookMethod(load, new XC_MethodHook() {
            @Override
            @SuppressWarnings("unchecked")
            public void beforeHookedMethod(MethodHookParam param) {
                try {
                    Object[] args = (Object[]) param.args[2];
                    if ((Integer) param.args[0] != NotificationCenter.messagesDidLoad
                            || args == null || args.length < 4) return;
                    ArrayList<MessageObject> messages = (ArrayList<MessageObject>) args[2];
                    ArrayList<MessageObject> kept = SpamFilter.filter(messages);
                    // Пустую порцию не отдаём, иначе чат может перестать подгружать историю
                    if (kept.size() == messages.size() || kept.isEmpty()) return;
                    Set<MessageObject> keep = new HashSet<>(kept);
                    messages.retainAll(keep);
                    args[1] = messages.size();
                } catch (Throwable t) {
                    log("messagesDidLoad", t);
                }
            }
        }));
    }
}
