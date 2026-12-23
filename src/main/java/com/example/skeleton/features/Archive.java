package com.example.skeleton.features;

import android.text.TextUtils;
import android.widget.ScrollView;
import android.widget.TextView;

import com.example.skeleton.Feature;
import com.example.skeleton.Main;
import com.example.skeleton.Prefs;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.json.JSONObject;
import org.telegram.SQLite.SQLiteCursor;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BaseController;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Сохраняет прежний текст сообщений, которые удалены или изменены в локальной базе. */
public final class Archive implements Feature {
    private static final String DELETED = "keep_deleted";
    private static final String EDITS = "keep_edits";
    private static final String MEDIA = "keep_media";
    private static final String QUOTA = "archive_quota_mb";
    private static final String DAYS = "archive_days";
    private static final String PLACE = "archive_dir";

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private Vault vault;
    private int vaultPlace = -1;

    @Override
    public void register() {
        Prefs.register(DELETED);
        Prefs.register(EDITS);
        Prefs.register(MEDIA);
        Prefs.register(QUOTA, 200);
        Prefs.register(DAYS, 30);
        Prefs.register(PLACE, 0);
    }

    @Override
    public void install(List<XC_MethodHook.Unhook> hooks) throws Exception {
        Field account = BaseController.class.getDeclaredField("currentAccount");
        account.setAccessible(true);
        // Любое удаление сообщений в локальной базе проходит здесь
        Method delete = MessagesStorage.class.getDeclaredMethod("markMessagesAsDeleted",
                long.class, ArrayList.class, boolean.class, boolean.class, int.class, int.class);
        hooks.add(XposedBridge.hookMethod(delete, new XC_MethodHook() {
            @Override
            public void beforeHookedMethod(MethodHookParam param) {
                try {
                    // mode != 0: отложенные и быстрые ответы
                    if (Prefs.get(DELETED) && (Integer) param.args[4] == 0) {
                        deleted(account.getInt(param.thisObject), (Long) param.args[0],
                                (List<?>) param.args[1]);
                    }
                } catch (Throwable t) {
                    Main.log("archive delete", t);
                }
            }
        }));
        Method put = MessagesStorage.class.getDeclaredMethod("putMessages", TLRPC.messages_Messages.class,
                long.class, int.class, int.class, boolean.class, int.class, long.class);
        hooks.add(XposedBridge.hookMethod(put, new XC_MethodHook() {
            @Override
            public void beforeHookedMethod(MethodHookParam param) {
                try {
                    // load_type -2: клиент записывает изменённые сообщения
                    if (!Prefs.get(EDITS) || (Integer) param.args[2] != -2) return;
                    long dialog = (Long) param.args[1];
                    for (TLRPC.Message now : ((TLRPC.messages_Messages) param.args[0]).messages) {
                        read(account.getInt(param.thisObject),
                                String.format(Locale.US, "uid = %d AND mid = %d", dialog, now.id),
                                now.message == null ? "" : now.message);
                    }
                } catch (Throwable t) {
                    Main.log("archive edit", t);
                }
            }
        }));
    }

    private void deleted(int account, long dialog, List<?> ids) {
        if (ids == null || ids.isEmpty()) return;
        String list = TextUtils.join(",", new ArrayList<>(ids));
        read(account, dialog == 0 ? "is_channel = 0 AND mid IN(" + list + ")"
                : String.format(Locale.US, "uid = %d AND mid IN(%s)", dialog, list), null);
    }

    private void read(int account, String where, String newText) {
        MessagesStorage storage = MessagesStorage.getInstance(account);
        Runnable task = () -> {
            SQLiteCursor cursor = null;
            try {
                cursor = storage.getDatabase()
                        .queryFinalized("SELECT uid, data FROM messages_v2 WHERE " + where);
                while (cursor.next()) {
                    NativeByteBuffer data = cursor.byteBufferValue(1);
                    if (data == null) continue;
                    TLRPC.Message old = TLRPC.Message.TLdeserialize(data, data.readInt32(false), false);
                    data.reuse();
                    if (old != null) keep(account, cursor.longValue(0), old, newText);
                }
            } catch (Throwable t) {
                Main.log("archive read", t);
            } finally {
                if (cursor != null) cursor.dispose();
            }
        };
        if (Thread.currentThread() == storage.getStorageQueue()) task.run();
        else storage.getStorageQueue().postRunnable(task);
    }

    private void keep(int account, long dialog, TLRPC.Message old, String newText) throws Exception {
        // Исчезающие сообщения не сохраняем
        if (old.ttl > 0 || old.ttl_period > 0 || (old.media != null && old.media.ttl_seconds > 0)) return;
        String was = old.message == null ? "" : old.message;
        if (newText != null && newText.equals(was)) return;

        JSONObject record = new JSONObject();
        MessagesController controller = MessagesController.getInstance(account);
        TLRPC.Chat chat = dialog < 0 ? controller.getChat(-dialog) : null;
        TLRPC.User user = dialog > 0 ? controller.getUser(dialog) : null;
        record.put("name", chat != null ? chat.title : user != null ? user.first_name : String.valueOf(dialog));
        record.put("account", account).put("dialog", dialog).put("id", old.id)
                .put("sent", old.date).put("saved", System.currentTimeMillis()).put("was", was);
        if (newText != null) record.put("now", newText);

        InputStream media = null;
        if (newText == null && Prefs.get(MEDIA) && old.media != null) {
            File file = FileLoader.getInstance(account).getPathToMessage(old);
            // Открытый поток переживёт удаление файла самим клиентом
            if (file != null && file.isFile()) media = new FileInputStream(file);
        }
        InputStream stream = media;
        String name = dialog + "_" + old.id + "_" + (newText == null ? "del" : "edit");
        byte[] bytes = Vault.utf8(record.toString());
        io.execute(() -> {
            try (InputStream in = stream) {
                vault().put(name, bytes, in, quota(), maxAge(), System.currentTimeMillis());
            } catch (Throwable t) {
                Main.log("archive write", t);
            }
        });
    }

    private static File[] places() {
        return ApplicationLoader.applicationContext.getExternalFilesDirs("herogramm_archive");
    }

    private synchronized Vault vault() {
        int place = Prefs.number(PLACE);
        File[] places = places();
        if (place >= places.length || places[place] == null) place = 0;
        if (vault == null || place != vaultPlace) {
            vault = new Vault(places[place]);
            vaultPlace = place;
        }
        return vault;
    }

    private static long quota() {
        return Prefs.number(QUOTA) == 0 ? Long.MAX_VALUE : Prefs.number(QUOTA) * 1024L * 1024L;
    }

    private static long maxAge() {
        return Prefs.number(DAYS) * 86_400_000L;
    }

    @Override
    public void settings(Ui ui) {
        ui.header("Архив сообщений");
        ui.check("Сохранять удалённые", DELETED);
        ui.check("Сохранять историю правок", EDITS);
        ui.check("Копировать скачанные вложения", MEDIA);
        ui.slider("Память", QUOTA, new int[]{100, 200, 500, 1024, 2048, 4096, 10240, 0},
                v -> v == 0 ? "без ограничений" : v < 1024 ? v + " МБ" : v / 1024 + " ГБ");
        ui.slider("Хранить", DAYS, new int[]{1, 3, 7, 14, 30, 90, 180, 365, 0},
                v -> v == 0 ? "бессрочно" : v + " дн.");
        if (places().length > 1) {
            ui.row("Хранилище", "№" + (Prefs.number(PLACE) + 1) + " из " + places().length, () -> {
                Prefs.setNumber(PLACE, (Prefs.number(PLACE) + 1) % places().length);
                ui.refresh();
            });
        }
        ui.row("Журнал", vault().size() / 1024 + " КБ", () -> journal(ui));
        ui.row("Очистить архив", "", () -> io.execute(() -> {
            vault().clear();
            AndroidUtilities.runOnUIThread(ui::refresh);
        }));
    }

    private void journal(Ui ui) {
        io.execute(() -> {
            vault().trim(quota(), maxAge(), System.currentTimeMillis());
            StringBuilder out = new StringBuilder();
            SimpleDateFormat time = new SimpleDateFormat("dd.MM HH:mm", Locale.getDefault());
            for (String text : vault().records(200)) {
                try {
                    JSONObject record = new JSONObject(text);
                    out.append(time.format(new Date(record.getLong("saved")))).append(" · ")
                            .append(record.optString("name")).append('\n');
                    if (record.has("now")) {
                        out.append("Изменено. Было: ").append(record.optString("was"))
                                .append("\nСтало: ").append(record.optString("now"));
                    } else {
                        String was = record.optString("was");
                        out.append("Удалено: ").append(was.isEmpty() ? "(вложение без подписи)" : was);
                    }
                    out.append("\n\n");
                } catch (Exception e) {
                    Main.log("journal", e);
                }
            }
            AndroidUtilities.runOnUIThread(() -> {
                TextView view = new TextView(ui.context());
                view.setText(out.length() == 0 ? "Пока пусто" : out);
                view.setTextIsSelectable(true);
                view.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
                int pad = AndroidUtilities.dp(24);
                view.setPadding(pad, 0, pad, pad / 2);
                ScrollView scroll = new ScrollView(ui.context());
                scroll.addView(view);
                new AlertDialog.Builder(ui.context()).setTitle("Журнал").setView(scroll)
                        .setPositiveButton("Закрыть", (dialog, which) -> {
                        }).show();
            });
        });
    }

    @Override
    public void stop() {
        io.shutdown();
    }
}
