package com.example.skeleton.features;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

import com.example.skeleton.Feature;
import com.example.skeleton.Main;
import com.example.skeleton.Prefs;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_account;
import org.telegram.tgnet.tl.TL_stories;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.SimpleTextView;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.LaunchActivity;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

public final class Ghost implements Feature {
    private static final String ONLINE = "ghost_online";
    private static final String TYPING = "ghost_typing";
    private static final String READ = "ghost_read";
    private static final String STORIES = "ghost_stories";
    /** Скрытие историй без режима призрака. */
    private static final String STORIES_ONLY = "hide_stories";
    private static final String BUTTON = "ghost_button";
    private static final String[] MODE = {ONLINE, TYPING, READ, STORIES};
    private static final int BUTTON_ID = 0x47686F73;
    private static final Map<SimpleTextView, Drawable> REPLACED = new WeakHashMap<>();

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

        // Главный экран создаётся раньше плагина, поэтому одного createView мало
        for (Method method : DialogsActivity.class.getDeclaredMethods()) {
            String name = method.getName();
            if (!name.equals("createView") && !name.equals("onResume") && !name.equals("updateStatus")) {
                continue;
            }
            hooks.add(XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                public void afterHookedMethod(MethodHookParam param) {
                    decorate((BaseFragment) param.thisObject);
                }
            }));
        }
        AndroidUtilities.runOnUIThread(() -> {
            BaseFragment last = LaunchActivity.getLastFragment();
            if (last instanceof DialogsActivity) decorate(last);
        }, 1000);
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

    private static boolean anyOn() {
        return Prefs.get(ONLINE) || Prefs.get(TYPING) || Prefs.get(READ) || Prefs.get(STORIES);
    }

    /** Кнопка в шапке и призрак рядом с названием на месте эмодзи-статуса. */
    private static void decorate(BaseFragment fragment) {
        try {
            ActionBar bar = fragment.getActionBar();
            if (bar == null) return;
            if (Prefs.get(BUTTON)) {
                ActionBarMenu menu = bar.createMenu();
                ActionBarMenuItem item = menu.getItem(BUTTON_ID);
                if (item == null) {
                    item = menu.addItem(BUTTON_ID, new Emoji());
                    item.setOnClickListener(v -> {
                        toggleAll();
                        decorate(fragment);
                    });
                }
                item.setAlpha(allOn() ? 1f : 0.4f);
            }
            SimpleTextView title = bar.getTitleTextView();
            if (title == null) return;
            if (anyOn()) {
                if (!(title.getRightDrawable() instanceof Emoji)) {
                    REPLACED.put(title, title.getRightDrawable());
                    title.setRightDrawable(new Emoji());
                }
            } else if (title.getRightDrawable() instanceof Emoji) {
                title.setRightDrawable(REPLACED.remove(title));
            }
        } catch (Throwable t) {
            Main.log("ghost ui", t);
        }
    }

    private static final class Emoji extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(b.height() * 0.85f);
            canvas.drawText("\uD83D\uDC7B", b.exactCenterX(),
                    b.exactCenterY() - (paint.ascent() + paint.descent()) / 2, paint);
        }

        @Override
        public int getIntrinsicWidth() {
            return AndroidUtilities.dp(26);
        }

        @Override
        public int getIntrinsicHeight() {
            return AndroidUtilities.dp(26);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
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
        ui.check("Кнопка на экране чатов", BUTTON);
    }
}
