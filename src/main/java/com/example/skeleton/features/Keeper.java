package com.example.skeleton.features;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.text.SpannableStringBuilder;
import android.util.SparseArray;
import android.widget.ScrollView;
import android.widget.TextView;

import com.example.skeleton.Feature;
import com.example.skeleton.Main;
import com.example.skeleton.Prefs;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.telegram.SQLite.SQLiteCursor;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BaseController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_update;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.ChatActivity;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Удалённые остаются в чате с пометкой, у изменённых есть «История».
 * Подход взят из re-extera-fork (GPL-3.0), код написан заново.
 */
public final class Keeper implements Feature {
    // Те же ключи, что у архива: один переключатель на сохранение
    private static final String DELETED = "keep_deleted";
    private static final String EDITS = "keep_edits";
    private static final String STYLE = "deleted_mark";
    private static final String ALPHA = "deleted_alpha";
    private static final String[] MARKS = {"🗑", "✕", "👻", "удалено"};
    private static final int HISTORY = 0x486973;

    private final Set<String> deleted = ConcurrentHashMap.newKeySet();
    /** Удалённое самим пользователем с этого телефона удаляется как обычно. */
    private final Set<String> own = ConcurrentHashMap.newKeySet();
    private Db db;
    private int expected;
    private int installed;

    @Override
    public void register() {
        Prefs.register(STYLE, 0);
        Prefs.register(ALPHA, 60);
    }

    private interface Body {
        void run(XC_MethodHook.MethodHookParam param) throws Throwable;
    }

    private void hook(List<XC_MethodHook.Unhook> hooks, Class<?> owner, String name,
                      boolean after, Body body) {
        expected++;
        XC_MethodHook callback = new XC_MethodHook() {
            @Override
            public void beforeHookedMethod(MethodHookParam param) {
                if (!after) call(body, name, param);
            }

            @Override
            public void afterHookedMethod(MethodHookParam param) {
                if (after) call(body, name, param);
            }
        };
        int found = 0;
        for (Method method : owner.getDeclaredMethods()) {
            if (!method.getName().equals(name)) continue;
            try {
                method.setAccessible(true);
                hooks.add(XposedBridge.hookMethod(method, callback));
                found++;
            } catch (Throwable t) {
                Main.log("keeper hook " + name, t);
            }
        }
        if (found > 0) installed++;
    }

    private static void call(Body body, String name, XC_MethodHook.MethodHookParam param) {
        try {
            body.run(param);
        } catch (Throwable t) {
            Main.log("keeper " + name, t);
        }
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @Override
    public void install(List<XC_MethodHook.Unhook> hooks) throws Exception {
        db = new Db(ApplicationLoader.applicationContext);
        try (Cursor cursor = db.getReadableDatabase().rawQuery("SELECT id FROM deleted", null)) {
            while (cursor.moveToNext()) deleted.add(cursor.getString(0));
        }
        Field account = field(BaseController.class, "currentAccount");
        Field dictionary = field(ChatActivity.class, "messagesDict");
        Field selected = field(ChatActivity.class, "selectedObject");
        Field time = field(ChatMessageCell.class, "currentTimeString");
        Field textWidth = field(ChatMessageCell.class, "timeTextWidth");
        Field width = field(ChatMessageCell.class, "timeWidth");

        hook(hooks, MessagesController.class, "deleteMessages", false, p -> {
            if (!(p.args[0] instanceof ArrayList)) return;
            int current = account.getInt(p.thisObject);
            long dialog = (Long) p.args[3];
            for (Object id : (List<?>) p.args[0]) {
                own.add(current + ":" + dialog + ":" + id);
                forget(current + ":" + dialog + ":" + id);
            }
        });

        // Уведомление экрану чата приходит отдельно от записи в базу
        hook(hooks, ChatActivity.class, "processDeletedMessages", false, p -> {
            if (!Prefs.get(DELETED)) return;
            ChatActivity chat = (ChatActivity) p.thisObject;
            long dialog = chat.getDialogId();
            long channel = (Long) p.args[1];
            if (channel != 0 && dialog != -channel) return;
            SparseArray<?> shown = ((SparseArray<?>[]) dictionary.get(chat))[0];
            ArrayList<Object> remove = new ArrayList<>();
            boolean kept = false;
            for (Object id : (List<?>) p.args[0]) {
                MessageObject message = (MessageObject) shown.get((Integer) id);
                if (message == null || message.messageOwner == null || temporary(message.messageOwner)
                        || own.contains(chat.getCurrentAccount() + ":" + dialog + ":" + id)
                        || own.contains(chat.getCurrentAccount() + ":0:" + id)
                        || (channel == 0 && message.messageOwner.peer_id.channel_id != 0)) {
                    remove.add(id);
                    continue;
                }
                deleted.add(chat.getCurrentAccount() + ":" + dialog + ":" + id);
                message.forceUpdate = true;
                kept = true;
            }
            p.args[0] = remove;
            if (kept) AndroidUtilities.runOnUIThread(chat::updateVisibleRows);
        });

        // Выполняется в потоке базы, поэтому читать её можно сразу
        hook(hooks, MessagesStorage.class, "markMessagesAsDeletedInternal", false, p -> {
            if (!Prefs.get(DELETED) || p.args.length != 5 || !(p.args[1] instanceof ArrayList)
                    || (Integer) p.args[3] != 0) return;
            int current = account.getInt(p.thisObject);
            long dialog = (Long) p.args[0];
            ArrayList<Integer> rest = new ArrayList<>();
            for (Object id : (List<?>) p.args[1]) rest.add((Integer) id);
            if (rest.isEmpty()) return;
            String ids = android.text.TextUtils.join(",", rest);
            String where = dialog == 0 ? "is_channel = 0 AND mid IN(" + ids + ")"
                    : "uid = " + dialog + " AND mid IN(" + ids + ")";
            read((MessagesStorage) p.thisObject, where, (uid, message) -> {
                String key = current + ":" + uid + ":" + message.id;
                // dialog 0 в deleteMessages: обычный чат без указания собеседника
                if (temporary(message) || own.contains(key)
                        || own.contains(current + ":0:" + message.id)) return;
                deleted.add(key);
                db.getWritableDatabase().execSQL("INSERT OR IGNORE INTO deleted VALUES(?)",
                        new Object[]{key});
                rest.remove(Integer.valueOf(message.id));
            });
            p.args[1] = rest;
            if (rest.isEmpty()) p.setResult(new ArrayList<Long>());
        });

        // Правки ловим в двух местах, повтор отсекает уникальный ключ в базе
        hook(hooks, MessagesController.class, "processUpdateArray", false, p -> {
            if (!Prefs.get(EDITS)) return;
            int current = account.getInt(p.thisObject);
            for (Object update : (List<?>) p.args[0]) {
                if (update instanceof TL_update.TL_updateEditMessage) {
                    edited(current, ((TL_update.TL_updateEditMessage) update).message);
                } else if (update instanceof TL_update.TL_updateEditChannelMessage) {
                    edited(current, ((TL_update.TL_updateEditChannelMessage) update).message);
                }
            }
        });
        hook(hooks, MessagesStorage.class, "putMessages", false, p -> {
            if (!Prefs.get(EDITS) || !(p.args[0] instanceof TLRPC.messages_Messages)
                    || (Integer) p.args[2] != -2) return;
            for (TLRPC.Message message : ((TLRPC.messages_Messages) p.args[0]).messages) {
                edited(account.getInt(p.thisObject), message);
            }
        });

        // Пока чат открыт, старый объект сообщения ещё хранит прежний текст
        hook(hooks, ChatActivity.class, "replaceMessageObjects", false, p -> {
            if (!Prefs.get(EDITS)) return;
            ChatActivity chat = (ChatActivity) p.thisObject;
            SparseArray<?> shown = ((SparseArray<?>[]) dictionary.get(chat))[(Integer) p.args[1]];
            for (Object item : (List<?>) p.args[0]) {
                MessageObject now = (MessageObject) item;
                MessageObject old = (MessageObject) shown.get(now.getId());
                if (old == null || old == now || old.messageOwner == null || now.messageOwner == null
                        || temporary(old.messageOwner)) continue;
                String was = old.messageOwner.message == null ? "" : old.messageOwner.message;
                String text = now.messageOwner.message == null ? "" : now.messageOwner.message;
                if (!was.equals(text)) remember(key(old), was);
            }
        });

        hook(hooks, ChatMessageCell.class, "measureTime", true, p -> {
            if (!isDeleted((MessageObject) p.args[0])) return;
            SpannableStringBuilder text = (SpannableStringBuilder) time.get(p.thisObject);
            if (text == null) return;
            String mark = MARKS[Math.min(Prefs.number(STYLE), MARKS.length - 1)] + " ";
            int extra = (int) Math.ceil(Theme.chat_timePaint.measureText(mark));
            text.insert(0, mark);
            textWidth.setInt(p.thisObject, textWidth.getInt(p.thisObject) + extra);
            width.setInt(p.thisObject, width.getInt(p.thisObject) + extra);
        });
        hook(hooks, ChatMessageCell.class, "setAlpha", false, p -> {
            if (isDeleted(((ChatMessageCell) p.thisObject).getMessageObject())) {
                p.args[0] = (Float) p.args[0] * Prefs.number(ALPHA) / 100f;
            }
        });
        // Ячейки переиспользуются: прозрачность пересчитывается при каждой привязке
        hook(hooks, ChatMessageCell.class, "setMessageObject", true,
                p -> ((ChatMessageCell) p.thisObject).setAlpha(1f));

        hook(hooks, ChatActivity.class, "fillMessageMenu", true, p -> {
            MessageObject message = (MessageObject) p.args[0];
            if (message == null || message.messageOwner == null) return;
            boolean edited = message.messageOwner.edit_date > 0 && !message.messageOwner.edit_hide;
            if (!edited && history(message).isEmpty()) return;
            @SuppressWarnings("unchecked")
            ArrayList<Integer> icons = (ArrayList<Integer>) p.args[1];
            @SuppressWarnings("unchecked")
            ArrayList<CharSequence> items = (ArrayList<CharSequence>) p.args[2];
            @SuppressWarnings("unchecked")
            ArrayList<Integer> options = (ArrayList<Integer>) p.args[3];
            Context context = ApplicationLoader.applicationContext;
            icons.add(0, context.getResources()
                    .getIdentifier("msg_recent", "drawable", context.getPackageName()));
            items.add(0, "Версии правок");
            options.add(0, HISTORY);
        });
        hook(hooks, ChatActivity.class, "processSelectedOption", false, p -> {
            if ((Integer) p.args[0] != HISTORY) return;
            ChatActivity chat = (ChatActivity) p.thisObject;
            MessageObject message = (MessageObject) selected.get(chat);
            if (message != null) show(chat.getParentActivity(), message);
        });
    }

    private interface Row {
        void accept(long dialog, TLRPC.Message message);
    }

    private static void read(MessagesStorage storage, String where, Row row) {
        SQLiteCursor cursor = null;
        try {
            cursor = storage.getDatabase()
                    .queryFinalized("SELECT uid, data FROM messages_v2 WHERE " + where);
            while (cursor.next()) {
                NativeByteBuffer data = cursor.byteBufferValue(1);
                if (data == null) continue;
                TLRPC.Message message = TLRPC.Message.TLdeserialize(data, data.readInt32(false), false);
                data.reuse();
                if (message != null) row.accept(cursor.longValue(0), message);
            }
        } catch (Throwable t) {
            Main.log("keeper read", t);
        } finally {
            if (cursor != null) cursor.dispose();
        }
    }

    private void edited(int account, TLRPC.Message now) {
        long dialog = MessageObject.getDialogId(now);
        String text = now.message == null ? "" : now.message;
        int id = now.id;
        MessagesStorage storage = MessagesStorage.getInstance(account);
        // Старый текст читается раньше, чем клиент запишет новый
        Runnable task = () -> read(storage, "uid = " + dialog + " AND mid = " + id, (uid, old) -> {
            String was = old.message == null ? "" : old.message;
            if (temporary(old) || was.equals(text)) return;
            remember(account + ":" + uid + ":" + id, was);
        });
        if (Thread.currentThread() == storage.getStorageQueue()) task.run();
        else storage.getStorageQueue().postRunnable(task);
    }

    private void remember(String key, String was) {
        db.getWritableDatabase().execSQL("INSERT OR IGNORE INTO edits VALUES(?,?,?)",
                new Object[]{key, was, System.currentTimeMillis()});
    }

    private static boolean temporary(TLRPC.Message m) {
        return m.ttl > 0 || m.ttl_period > 0 || (m.media != null && m.media.ttl_seconds > 0);
    }

    private static String key(MessageObject m) {
        return m.currentAccount + ":" + m.getDialogId() + ":" + m.getId();
    }

    private boolean isDeleted(MessageObject message) {
        return message != null && deleted.contains(key(message));
    }

    private void forget(String key) {
        if (deleted.remove(key)) {
            db.getWritableDatabase().execSQL("DELETE FROM deleted WHERE id = ?", new Object[]{key});
        }
    }

    private List<String> history(MessageObject message) {
        List<String> result = new ArrayList<>();
        SimpleDateFormat time = new SimpleDateFormat("dd.MM HH:mm", Locale.getDefault());
        try (Cursor cursor = db.getReadableDatabase().rawQuery(
                "SELECT text, time FROM edits WHERE id = ? ORDER BY time", new String[]{key(message)})) {
            while (cursor.moveToNext()) {
                result.add("До правки " + time.format(new Date(cursor.getLong(1))) + ":\n"
                        + cursor.getString(0));
            }
        }
        return result;
    }

    private void show(Context context, MessageObject message) {
        if (context == null) return;
        TextView view = new TextView(context);
        List<String> versions = history(message);
        view.setText((versions.isEmpty()
                ? "Прежние версии не сохранены: правка была до установки или не перехвачена."
                : android.text.TextUtils.join("\n\n", versions))
                + "\n\nСейчас:\n" + message.messageOwner.message);
        view.setTextIsSelectable(true);
        view.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        int pad = AndroidUtilities.dp(24);
        view.setPadding(pad, 0, pad, pad / 2);
        ScrollView scroll = new ScrollView(context);
        scroll.addView(view);
        new AlertDialog.Builder(context).setTitle("Версии правок").setView(scroll)
                .setPositiveButton("Закрыть", (dialog, which) -> {
                }).show();
    }

    @Override
    public void settings(Ui ui) {
        ui.header("Вид удалённых сообщений");
        ui.slider("Пометка", STYLE, new int[]{0, 1, 2, 3}, v -> MARKS[v]);
        ui.slider("Видимость", ALPHA, new int[]{30, 40, 50, 60, 70, 80, 90, 100}, v -> v + "%");
        ui.row("Перехватчики", installed + " из " + expected, ui::refresh);
    }

    @Override
    public void stop() {
        if (db != null) db.close();
    }

    private static final class Db extends SQLiteOpenHelper {
        Db(Context context) {
            super(context, "herogramm_keeper.db", null, 1);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE deleted(id TEXT PRIMARY KEY)");
            db.execSQL("CREATE TABLE edits(id TEXT, text TEXT, time INTEGER, UNIQUE(id, text))");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int from, int to) {
        }
    }
}
