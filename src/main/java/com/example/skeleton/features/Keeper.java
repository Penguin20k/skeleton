package com.example.skeleton.features;

import android.app.Dialog;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.text.SpannableStringBuilder;
import android.util.SparseArray;
import android.view.View;
import android.widget.LinearLayout;

import com.example.skeleton.Feature;
import com.example.skeleton.Main;
import com.example.skeleton.Prefs;
import com.example.skeleton.SpamFilter;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.telegram.SQLite.SQLiteCursor;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BaseController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_update;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Cells.CheckBoxCell;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.Components.AlertsCreator;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.List;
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
    private static final int DELETE_KEEP = 0x446B70;
    /** Пока идёт такое удаление, оно не считается своим и сообщение остаётся. */
    private boolean preserving;
    /** Галочка в открытом окне удаления. */
    private CheckBoxCell keepBox;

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
        Field secret = field(ChatActivity.class, "currentEncryptedChat");
        Field time = field(ChatMessageCell.class, "currentTimeString");
        Field textWidth = field(ChatMessageCell.class, "timeTextWidth");
        Field width = field(ChatMessageCell.class, "timeWidth");

        hook(hooks, MessagesController.class, "deleteMessages", false, p -> {
            if (preserving || !(p.args[0] instanceof ArrayList)) return;
            if (keepBox != null && keepBox.isChecked() && keepBox.isAttachedToWindow()) return;
            int current = account.getInt(p.thisObject);
            long dialog = (Long) p.args[3];
            for (Object id : (List<?>) p.args[0]) {
                own.add(current + ":" + dialog + ":" + id);
                forget(current + ":" + dialog + ":" + id);
            }
        });

        hook(hooks, AlertsCreator.class, "createDeleteMessagesAlert", true, p -> {
            keepBox = null;
            if (!Prefs.get(DELETED) || !(p.args[0] instanceof BaseFragment)) return;
            Dialog dialog = ((BaseFragment) p.args[0]).getVisibleDialog();
            if (dialog instanceof AlertDialog) addKeepBox((AlertDialog) dialog);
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
                Export.deleted(current, uid, message);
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
            boolean versions = edited || !history(message).isEmpty();
            boolean keepable = Prefs.get(DELETED) && message.isOutOwner() && message.getId() > 0
                    && !isDeleted(message) && !temporary(message.messageOwner)
                    && secret.get(p.thisObject) == null;
            @SuppressWarnings("unchecked")
            ArrayList<Integer> icons = (ArrayList<Integer>) p.args[1];
            @SuppressWarnings("unchecked")
            ArrayList<CharSequence> items = (ArrayList<CharSequence>) p.args[2];
            @SuppressWarnings("unchecked")
            ArrayList<Integer> options = (ArrayList<Integer>) p.args[3];
            Context context = ApplicationLoader.applicationContext;
            if (versions) {
                icons.add(0, context.getResources()
                        .getIdentifier("msg_recent", "drawable", context.getPackageName()));
                items.add(0, "Версии правок");
                options.add(0, HISTORY);
            }
            if (keepable) {
                icons.add(context.getResources()
                        .getIdentifier("msg_delete", "drawable", context.getPackageName()));
                items.add("Удалить у всех, оставить себе");
                options.add(DELETE_KEEP);
            }
        });
        hook(hooks, ChatActivity.class, "processSelectedOption", false, p -> {
            int option = (Integer) p.args[0];
            if (option != HISTORY && option != DELETE_KEEP) return;
            ChatActivity chat = (ChatActivity) p.thisObject;
            MessageObject message = (MessageObject) selected.get(chat);
            if (message == null) return;
            if (option == HISTORY) show(chat, message);
            else confirmDelete(chat, message);
        });
    }

    private void addKeepBox(AlertDialog dialog) throws Exception {
        LinearLayout column = (LinearLayout) field(AlertDialog.class, "scrollContainer").get(dialog);
        if (column == null) {
            Main.log("keep box", new IllegalStateException("нет scrollContainer"));
            return;
        }
        CheckBoxCell box = new CheckBoxCell(column.getContext(), 1, null);
        box.setBackground(Theme.getSelectorDrawable(false));
        box.setText("Сохранить у себя", "", false, false);
        box.setPadding(AndroidUtilities.dp(16), 0, AndroidUtilities.dp(16), 0);
        box.setOnClickListener(v -> box.setChecked(!box.isChecked(), true));
        column.addView(box, new LinearLayout.LayoutParams(-1, AndroidUtilities.dp(48)));
        keepBox = box;
    }

    private void confirmDelete(ChatActivity chat, MessageObject message) {
        ArrayList<Integer> ids = new ArrayList<>();
        ids.add(message.getId());
        long dialog = message.getDialogId();
        new AlertDialog.Builder(chat.getParentActivity())
                .setTitle("Удалить у всех?")
                .setMessage("У вас сообщение останется с пометкой.")
                .setPositiveButton("Удалить", (window, which) -> {
                    preserving = true;
                    try {
                        MessagesController.getInstance(message.currentAccount)
                                .deleteMessages(ids, null, null, dialog, 0, true, 0);
                    } finally {
                        preserving = false;
                    }
                })
                .setNegativeButton("Отмена", (window, which) -> {
                })
                .show();
    }

    private void openAll() {
        int account = UserConfig.selectedAccount;
        Map<Long, List<String>> dialogs = new HashMap<>();
        for (String key : deleted) {
            String[] parts = key.split(":");
            if (Integer.parseInt(parts[0]) != account) continue;
            dialogs.computeIfAbsent(Long.parseLong(parts[1]), id -> new ArrayList<>()).add(parts[2]);
        }
        MessagesStorage storage = MessagesStorage.getInstance(account);
        storage.getStorageQueue().postRunnable(() -> {
            List<DeletedScreen.Item> items = new ArrayList<>();
            for (Map.Entry<Long, List<String>> entry : dialogs.entrySet()) {
                String where = "uid = " + entry.getKey() + " AND mid IN("
                        + android.text.TextUtils.join(",", entry.getValue()) + ")";
                read(storage, where, (dialog, message) -> items.add(new DeletedScreen.Item(dialog, message)));
            }
            items.sort((a, b) -> Integer.compare(a.message.date, b.message.date));
            // Только последние 300, чтобы экран открывался быстро
            List<DeletedScreen.Item> recent = new ArrayList<>(
                    items.subList(Math.max(0, items.size() - 300), items.size()));
            AndroidUtilities.runOnUIThread(() -> {
                try {
                    BaseFragment last = LaunchActivity.getLastFragment();
                    if (last != null) last.presentFragment(new DeletedScreen(account, recent));
                } catch (Throwable t) {
                    Main.log("deleted screen", t);
                }
            });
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
        ContentValues row = new ContentValues();
        row.put("id", key);
        row.put("text", was);
        row.put("time", System.currentTimeMillis());
        // -1: такая версия уже записана из другой точки перехвата
        if (db.getWritableDatabase().insertWithOnConflict(
                "edits", null, row, SQLiteDatabase.CONFLICT_IGNORE) != -1) {
            Export.edited(key, was);
        }
    }

    private static boolean temporary(TLRPC.Message m) {
        return m.ttl > 0 || m.ttl_period > 0 || (m.media != null && m.media.ttl_seconds > 0);
    }

    private static String key(MessageObject m) {
        return m.currentAccount + ":" + m.getDialogId() + ":" + m.getId();
    }

    private boolean isDeleted(MessageObject message) {
        return message != null && (deleted.contains(key(message)) || SpamFilter.isMarked(message));
    }

    private void forget(String key) {
        if (deleted.remove(key)) {
            db.getWritableDatabase().execSQL("DELETE FROM deleted WHERE id = ?", new Object[]{key});
        }
    }

    private List<HistoryScreen.Version> history(MessageObject message) {
        List<HistoryScreen.Version> result = new ArrayList<>();
        // Время версии: когда она появилась, то есть отправка или предыдущая правка
        long since = message.messageOwner.date * 1000L;
        try (Cursor cursor = db.getReadableDatabase().rawQuery(
                "SELECT text, time FROM edits WHERE id = ? ORDER BY time", new String[]{key(message)})) {
            while (cursor.moveToNext()) {
                result.add(new HistoryScreen.Version(cursor.getString(0), since));
                since = cursor.getLong(1);
            }
        }
        return result;
    }

    private void show(ChatActivity chat, MessageObject message) {
        List<HistoryScreen.Version> versions = history(message);
        int edit = message.messageOwner.edit_date;
        String now = message.messageOwner.message == null ? "" : message.messageOwner.message;
        versions.add(new HistoryScreen.Version(now,
                (edit > 0 ? edit : message.messageOwner.date) * 1000L));
        MessagesController controller = MessagesController.getInstance(message.currentAccount);
        long from = message.getFromChatId();
        chat.presentFragment(new HistoryScreen(versions, message.isOutOwner(),
                from > 0 ? controller.getUser(from) : null,
                from < 0 ? controller.getChat(-from) : null));
    }

    @Override
    public void settings(Ui ui) {
        ui.header("Вид удалённых сообщений");
        ui.slider("Пометка", STYLE, new int[]{0, 1, 2, 3}, v -> MARKS[v]);
        ui.slider("Видимость", ALPHA, new int[]{30, 40, 50, 60, 70, 80, 90, 100}, v -> v + "%");
        ui.row("Все удалённые", "", this::openAll);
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
