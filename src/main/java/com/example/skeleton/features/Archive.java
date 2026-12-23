package com.example.skeleton.features;

import android.text.TextUtils;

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
import org.telegram.tgnet.tl.TL_update;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Сохраняет прежний текст сообщений, которые удалены или изменены по обновлению с сервера. */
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
        int found = 0;
        for (Method method : MessagesController.class.getDeclaredMethods()) {
            if (!method.getName().equals("processUpdateArray")) continue;
            hooks.add(XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                public void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (Prefs.get(DELETED) || Prefs.get(EDITS)) {
                            inspect(account.getInt(param.thisObject), (List<?>) param.args[0]);
                        }
                    } catch (Throwable t) {
                        Main.log("archive", t);
                    }
                }
            }));
            found++;
        }
        if (found == 0) throw new IllegalStateException("processUpdateArray не найден");
    }

    // Чтение ставится в очередь базы раньше, чем клиент поставит туда удаление или правку
    private void inspect(int account, List<?> updates) {
        for (Object update : updates) {
            if (update instanceof TL_update.TL_updateDeleteMessages && Prefs.get(DELETED)) {
                deleted(account, 0, ((TL_update.TL_updateDeleteMessages) update).messages);
            } else if (update instanceof TL_update.TL_updateDeleteChannelMessages && Prefs.get(DELETED)) {
                TL_update.TL_updateDeleteChannelMessages delete =
                        (TL_update.TL_updateDeleteChannelMessages) update;
                deleted(account, delete.channel_id, delete.messages);
            } else if (update instanceof TL_update.TL_updateEditMessage && Prefs.get(EDITS)) {
                edited(account, ((TL_update.TL_updateEditMessage) update).message);
            } else if (update instanceof TL_update.TL_updateEditChannelMessage && Prefs.get(EDITS)) {
                edited(account, ((TL_update.TL_updateEditChannelMessage) update).message);
            }
        }
    }

    private void deleted(int account, long channel, List<Integer> ids) {
        if (ids.isEmpty()) return;
        String list = TextUtils.join(",", new ArrayList<>(ids));
        String where = channel == 0 ? "is_channel = 0 AND mid IN(" + list + ")"
                : String.format(Locale.US, "uid = %d AND mid IN(%s)", -channel, list);
        read(account, where, null);
    }

    private void edited(int account, TLRPC.Message now) {
        if (now.out) return;
        long dialog = now.peer_id.channel_id != 0 ? -now.peer_id.channel_id
                : now.peer_id.chat_id != 0 ? -now.peer_id.chat_id
                : now.from_id == null ? now.peer_id.user_id : now.from_id.user_id;
        String text = now.message == null ? "" : now.message;
        read(account, String.format(Locale.US, "uid = %d AND mid = %d", dialog, now.id), text);
    }

    private void read(int account, String where, String newText) {
        MessagesStorage storage = MessagesStorage.getInstance(account);
        storage.getStorageQueue().postRunnable(() -> {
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
        });
    }

    private void keep(int account, long dialog, TLRPC.Message old, String newText) throws Exception {
        // Исчезающие сообщения не сохраняем
        if (old.ttl > 0 || old.ttl_period > 0 || (old.media != null && old.media.ttl_seconds > 0)) return;
        String was = old.message == null ? "" : old.message;
        if (newText != null && newText.equals(was)) return;

        JSONObject record = new JSONObject();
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
        return Math.max(10, Prefs.number(QUOTA)) * 1024L * 1024L;
    }

    private static long maxAge() {
        return Prefs.number(DAYS) * 86_400_000L;
    }

    private static int next(int value, int... choices) {
        for (int i = 0; i < choices.length - 1; i++) if (choices[i] == value) return choices[i + 1];
        return choices[0];
    }

    private void change(Ui ui, String key, int value) {
        Prefs.setNumber(key, value);
        io.execute(() -> vault().trim(quota(), maxAge(), System.currentTimeMillis()));
        ui.refresh();
    }

    @Override
    public void settings(Ui ui) {
        ui.header("Архив сообщений");
        ui.check("Сохранять удалённые", DELETED);
        ui.check("Сохранять историю правок", EDITS);
        ui.check("Копировать скачанные вложения", MEDIA);
        ui.row("Лимит", Prefs.number(QUOTA) + " МБ",
                () -> change(ui, QUOTA, next(Prefs.number(QUOTA), 100, 200, 500, 1024, 4096)));
        ui.row("Хранить", Prefs.number(DAYS) == 0 ? "без срока" : Prefs.number(DAYS) + " дн.",
                () -> change(ui, DAYS, next(Prefs.number(DAYS), 7, 30, 90, 0)));
        ui.row("Хранилище", "№" + (Prefs.number(PLACE) + 1) + " из " + places().length,
                () -> change(ui, PLACE, (Prefs.number(PLACE) + 1) % places().length));
        ui.row("Очистить архив", vault().size() / 1024 + " КБ", () -> {
            io.execute(() -> {
                vault().clear();
                AndroidUtilities.runOnUIThread(ui::refresh);
            });
        });
    }

    @Override
    public void stop() {
        io.shutdown();
    }
}
