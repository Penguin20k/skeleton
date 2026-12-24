package com.example.skeleton.features;

import android.app.Activity;
import android.app.Dialog;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.text.InputType;
import android.util.Base64;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import com.example.skeleton.Feature;
import com.example.skeleton.Main;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.LaunchActivity;

import java.lang.reflect.Field;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Пароль на выбранные чаты. Защищает от посторонних рук, пока плагин включён; переписку не шифрует. */
public final class ChatLock implements Feature {
    private static final int RESET_CODE = 0x4C4B;
    private final Set<BaseFragment> unlocked = java.util.Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<BaseFragment, Dialog> screens = new WeakHashMap<>();

    private static SharedPreferences store() {
        return ApplicationLoader.applicationContext
                .getSharedPreferences("herogramm_lock", Context.MODE_PRIVATE);
    }

    private static View padded(EditText input) {
        FrameLayout box = new FrameLayout(input.getContext());
        int side = AndroidUtilities.dp(24);
        box.setPadding(side, 0, side, 0);
        box.addView(input, new FrameLayout.LayoutParams(-1, -2));
        return box;
    }

    private static Set<String> chats() {
        return new HashSet<>(store().getStringSet("chats", new HashSet<>()));
    }

    private static String key(ChatActivity chat) {
        return chat.getCurrentAccount() + ":" + chat.getDialogId();
    }

    private static byte[] hash(String password, byte[] salt) {
        try {
            KeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 20000, 160);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).getEncoded();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void setPassword(String password) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        store().edit()
                .putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
                .putString("hash", Base64.encodeToString(hash(password, salt), Base64.NO_WRAP))
                .apply();
    }

    private static boolean matches(String password) {
        byte[] salt = Base64.decode(store().getString("salt", ""), Base64.NO_WRAP);
        byte[] saved = Base64.decode(store().getString("hash", ""), Base64.NO_WRAP);
        return salt.length > 0 && MessageDigest.isEqual(saved, hash(password, salt));
    }

    private static EditText field(Context context) {
        EditText input = new EditText(context);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint("Пароль");
        input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        input.setHintTextColor(Theme.getColor(Theme.key_dialogTextGray3));
        return input;
    }

    private static void toast(String text) {
        Toast.makeText(ApplicationLoader.applicationContext, text, Toast.LENGTH_SHORT).show();
    }

    private static void prompt(Context context, String title, Consumer<String> done) {
        EditText input = field(context);
        new AlertDialog.Builder(context).setTitle(title).setView(padded(input))
                .setPositiveButton("Готово", (dialog, which) -> done.accept(input.getText().toString()))
                .setNegativeButton("Отмена", (dialog, which) -> {
                })
                .show();
    }

    private static void newPassword(Context context, Runnable then) {
        prompt(context, "Новый пароль (от 4 знаков)", password -> {
            if (password.length() < 4) {
                toast("Пароль слишком короткий");
                return;
            }
            setPassword(password);
            then.run();
        });
    }

    @Override
    public void install(List<XC_MethodHook.Unhook> hooks) throws Exception {
        Field header = ChatActivity.class.getDeclaredField("headerItem");
        header.setAccessible(true);
        hooks.add(XposedBridge.hookMethod(
                ChatActivity.class.getDeclaredMethod("createView", Context.class), new XC_MethodHook() {
                    @Override
                    public void afterHookedMethod(MethodHookParam param) {
                        try {
                            ChatActivity chat = (ChatActivity) param.thisObject;
                            // Предпросмотр по долгому нажатию в списке чатов
                            if (chat.isInPreviewMode() && chats().contains(key(chat))) {
                                ((View) param.getResult()).setVisibility(View.INVISIBLE);
                            }
                            ActionBarMenuItem menu = (ActionBarMenuItem) header.get(chat);
                            if (menu == null) return;
                            int icon = chat.getParentActivity().getResources().getIdentifier(
                                    "msg_secret", "drawable", chat.getParentActivity().getPackageName());
                            menu.addSubItem(0x4C4F434B, icon, "Замок чата").setOnClickListener(v -> {
                                menu.closeSubMenu();
                                toggle(chat);
                            });
                        } catch (Throwable t) {
                            Main.log("lock menu", t);
                        }
                    }
                }));
        hooks.add(XposedBridge.hookMethod(
                ChatActivity.class.getDeclaredMethod("onResume"), new XC_MethodHook() {
                    @Override
                    public void afterHookedMethod(MethodHookParam param) {
                        try {
                            guard((ChatActivity) param.thisObject);
                        } catch (Throwable t) {
                            Main.log("lock", t);
                        }
                    }
                }));
        hooks.add(XposedBridge.hookMethod(
                ChatActivity.class.getDeclaredMethod("onFragmentDestroy"), new XC_MethodHook() {
                    @Override
                    public void afterHookedMethod(MethodHookParam param) {
                        dismiss((BaseFragment) param.thisObject);
                    }
                }));
        // Приложение свернули или погас экран: пароль нужен заново
        hooks.add(XposedBridge.hookMethod(
                LaunchActivity.class.getDeclaredMethod("onStop"), new XC_MethodHook() {
                    @Override
                    public void afterHookedMethod(MethodHookParam param) {
                        unlocked.clear();
                    }
                }));
        hooks.add(XposedBridge.hookMethod(LaunchActivity.class.getDeclaredMethod(
                "onActivityResult", int.class, int.class, Intent.class), new XC_MethodHook() {
            @Override
            public void beforeHookedMethod(MethodHookParam param) {
                if ((Integer) param.args[0] != RESET_CODE) return;
                param.setResult(null);
                if ((Integer) param.args[1] != Activity.RESULT_OK) {
                    BaseFragment current = LaunchActivity.getLastFragment();
                    if (current instanceof ChatActivity) guard((ChatActivity) current);
                    return;
                }
                for (BaseFragment fragment : new HashSet<>(screens.keySet())) dismiss(fragment);
                Activity activity = (Activity) param.thisObject;
                newPassword(activity, () -> toast("Пароль изменён, откройте чат снова"));
                BaseFragment last = LaunchActivity.getLastFragment();
                if (last instanceof ChatActivity) last.finishFragment();
            }
        }));
    }

    private void toggle(ChatActivity chat) {
        Context context = chat.getParentActivity();
        String key = key(chat);
        Set<String> chats = chats();
        Runnable save = () -> {
            boolean added = !chats.remove(key);
            if (added) chats.add(key);
            store().edit().putStringSet("chats", chats).apply();
            unlocked.add(chat);
            toast(added ? "Замок поставлен" : "Замок снят");
        };
        if (!store().contains("hash")) {
            newPassword(context, save);
        } else {
            prompt(context, chats.contains(key) ? "Пароль, чтобы снять замок" : "Пароль замка", password -> {
                if (matches(password)) save.run();
                else toast("Неверный пароль");
            });
        }
    }

    private void guard(ChatActivity chat) {
        View content = chat.getFragmentView();
        if (content == null || chat.isInPreviewMode()) return;
        if (!chats().contains(key(chat)) || unlocked.contains(chat)) {
            content.setVisibility(View.VISIBLE);
            return;
        }
        content.setVisibility(View.INVISIBLE);
        Dialog shown = screens.get(chat);
        Activity activity = chat.getParentActivity();
        if (activity == null || shown != null && shown.isShowing()) return;
        EditText input = field(activity);
        AlertDialog window = new AlertDialog.Builder(activity)
                .setTitle("🔒 Чат под замком")
                .setView(padded(input))
                .setPositiveButton("Открыть", (dialog, which) -> {
                    if (matches(input.getText().toString())) {
                        unlocked.add(chat);
                        content.setVisibility(View.VISIBLE);
                        screens.remove(chat);
                    } else {
                        toast("Неверный пароль");
                        // Окно закрывается само после нажатия, открываем заново
                        screens.remove(chat);
                        AndroidUtilities.runOnUIThread(() -> guard(chat), 250);
                    }
                })
                .setNegativeButton("Назад", (dialog, which) -> chat.finishFragment())
                .setNeutralButton("Забыли пароль?", (dialog, which) -> {
                    screens.remove(chat);
                    reset(activity);
                })
                .create();
        window.setCanceledOnTouchOutside(false);
        window.setOnCancelListener(dialog -> chat.finishFragment());
        screens.put(chat, window);
        window.show();
    }

    private void dismiss(BaseFragment fragment) {
        Dialog screen = screens.remove(fragment);
        if (screen != null && screen.isShowing()) screen.dismiss();
    }

    /** Новый пароль только после проверки блокировки самого телефона. */
    private static void reset(Activity activity) {
        KeyguardManager keyguard = (KeyguardManager) activity.getSystemService(Context.KEYGUARD_SERVICE);
        Intent intent = keyguard.createConfirmDeviceCredentialIntent("Сброс пароля", "Подтвердите, что это вы");
        if (intent == null) toast("На телефоне не настроена блокировка экрана");
        else activity.startActivityForResult(intent, RESET_CODE);
    }

    @Override
    public void settings(Ui ui) {
        ui.header("Замок на чаты");
        ui.row("Чатов под замком", String.valueOf(chats().size()), ui::refresh);
        if (!store().contains("hash")) return;
        ui.row("Сменить пароль", "", () -> prompt(ui.context(), "Текущий пароль", password -> {
            if (matches(password)) newPassword(ui.context(), () -> toast("Пароль изменён"));
            else toast("Неверный пароль");
        }));
    }
}
