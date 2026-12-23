package com.example.skeleton.features;

import android.view.View;
import android.widget.Toast;

import com.example.skeleton.Feature;
import com.example.skeleton.Main;
import com.example.skeleton.Prefs;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_account;
import org.telegram.tgnet.tl.TL_stories;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.DialogsActivity;

import java.lang.reflect.Method;
import java.util.List;

public final class Ghost implements Feature {
    private static final String ONLINE = "ghost_online";
    private static final String TYPING = "ghost_typing";
    private static final String READ = "ghost_read";
    private static final String STORIES = "ghost_stories";
    /** Скрытие историй без режима призрака. */
    private static final String STORIES_ONLY = "hide_stories";
    private static final String BUTTON = "ghost_button";
    private static final String[] MODE = {ONLINE, TYPING, READ, STORIES};

    @Override
    public void register() {
        for (String key : MODE) Prefs.register(key);
        Prefs.register(STORIES_ONLY);
        Prefs.register(BUTTON);
    }

    @Override
    public void install(List<XC_MethodHook.Unhook> hooks) {
        // Через этот метод проходят все запросы клиента, поэтому точка перехвата одна
        int found = 0;
        for (Method method : ConnectionsManager.class.getDeclaredMethods()) {
            if (!method.getName().equals("sendRequestInternal")) continue;
            method.setAccessible(true);
            hooks.add(XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                public void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (block(param.args[0])) param.setResult(null);
                    } catch (Throwable t) {
                        Main.log("ghost", t);
                    }
                }
            }));
            found++;
        }
        if (found == 0) throw new IllegalStateException("sendRequestInternal не найден");

        for (Method method : DialogsActivity.class.getDeclaredMethods()) {
            if (!method.getName().equals("createView")) continue;
            hooks.add(XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                public void afterHookedMethod(MethodHookParam param) {
                    try {
                        addButton((BaseFragment) param.thisObject);
                    } catch (Throwable t) {
                        Main.log("ghost button", t);
                    }
                }
            }));
        }
    }

    /** true: запрос не должен уйти на сервер. Локальное состояние клиента не меняется. */
    private static boolean block(Object request) {
        if (request instanceof TL_account.updateStatus) {
            // Не отбрасываем, а отправляем «не в сети»
            if (Prefs.get(ONLINE)) ((TL_account.updateStatus) request).offline = true;
            return false;
        }
        if (request instanceof TLRPC.TL_messages_setTyping
                || request instanceof TLRPC.TL_messages_setEncryptedTyping) {
            return Prefs.get(TYPING);
        }
        if (request instanceof TLRPC.TL_messages_readHistory
                || request instanceof TLRPC.TL_channels_readHistory
                || request instanceof TLRPC.TL_messages_readDiscussion
                || request instanceof TLRPC.TL_messages_readSavedHistory
                || request instanceof TLRPC.TL_messages_readEncryptedHistory
                || request instanceof TLRPC.TL_messages_readMessageContents
                || request instanceof TLRPC.TL_channels_readMessageContents) {
            return Prefs.get(READ);
        }
        if (request instanceof TL_stories.TL_stories_readStories
                || request instanceof TL_stories.TL_stories_incrementStoryViews) {
            return Prefs.get(STORIES) || Prefs.get(STORIES_ONLY);
        }
        return false;
    }

    private static boolean allOn() {
        for (String key : MODE) if (!Prefs.get(key)) return false;
        return true;
    }

    private static void toggleAll() {
        boolean value = !allOn();
        for (String key : MODE) Prefs.set(key, value);
    }

    private static void addButton(BaseFragment fragment) {
        if (!Prefs.get(BUTTON) || fragment.getActionBar() == null) return;
        int icon = fragment.getParentActivity().getResources().getIdentifier(
                "msg_secret", "drawable", fragment.getParentActivity().getPackageName());
        if (icon == 0) return;
        View item = fragment.getActionBar().createMenu().addItem(0x47686F73, icon);
        item.setOnClickListener(v -> {
            toggleAll();
            Toast.makeText(v.getContext(), allOn() ? "Режим призрака включён"
                    : "Режим призрака выключен", Toast.LENGTH_SHORT).show();
        });
    }

    @Override
    public void settings(Ui ui) {
        ui.header("Режим призрака");
        ui.row("Включить всё сразу", allOn() ? "вкл" : "выкл", () -> {
            toggleAll();
            ui.refresh();
        });
        ui.check("Не показывать «в сети»", ONLINE);
        ui.check("Не показывать набор и запись", TYPING);
        ui.check("Не отправлять прочтение", READ);
        ui.check("Скрывать просмотр историй (в призраке)", STORIES);
        ui.check("Всегда скрывать просмотр историй", STORIES_ONLY);
        ui.check("Кнопка на экране чатов (после перезапуска)", BUTTON);
    }
}
