package com.example.skeleton;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.LaunchActivity;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Переименование и очистка метаданных при отправке файлом. */
final class SendHooks {
    private SendHooks() {
    }

    /** Один отправляемый файл: путь или content:// и способ подставить копию. */
    private static final class Item {
        String path;
        Uri uri;
        String name;
        SendMessagesHelper.SendingMediaInfo media;
    }

    static void install(List<XC_MethodHook.Unhook> hooks) {
        hook(hooks, "prepareSendingDocuments", false);
        hook(hooks, "prepareSendingMedia", true);
    }

    private static void hook(List<XC_MethodHook.Unhook> hooks, String name, boolean isMedia) {
        // Остальные перегрузки вызывают самую длинную
        Method longest = null;
        for (Method method : SendMessagesHelper.class.getDeclaredMethods()) {
            if (method.getName().equals(name) && (longest == null
                    || method.getParameterTypes().length > longest.getParameterTypes().length)) {
                longest = method;
            }
        }
        if (longest == null) throw new IllegalStateException(name + " не найден");
        final Method target = longest;
        target.setAccessible(true);
        hooks.add(XposedBridge.hookMethod(target, new XC_MethodHook() {
            @Override
            public void beforeHookedMethod(MethodHookParam param) {
                SendMenu.Action action = SendMenu.take();
                if (action == SendMenu.Action.AS_IS) return;
                boolean always = Prefs.get(Prefs.STRIP_ALWAYS);
                boolean choose = action == null && Prefs.get("send_ask");
                if (action == null && !always && !choose) return;
                try {
                    // 7-й аргумент prepareSendingMedia: forceDocument
                    boolean asFile = !isMedia || Boolean.TRUE.equals(param.args[7]);
                    if (action == null && !asFile) return;
                    Object[] args = param.args.clone();
                    List<Item> items = isMedia ? fromMedia(args) : fromDocuments(args);
                    // Дальше решаем сами: без обработки файл не уйдёт
                    param.setResult(null);
                    if (choose) {
                        chooseMode(target, args, items, isMedia);
                    } else {
                        process(target, args, items, isMedia, action, asFile);
                    }
                } catch (Throwable t) {
                    param.setResult(null);
                    fail(t);
                }
            }
        }));
    }

    /** action == null означает автоматическую очистку. */
    private static void process(Method target, Object[] args, List<Item> items, boolean isMedia,
                                SendMenu.Action action, boolean asFile) throws IOException {
        if (action == SendMenu.Action.RENAME || action == SendMenu.Action.STRIP_RENAME) {
            if (!asFile || items.size() != 1) {
                throw new IOException("переименовать можно только один файл, отправляемый файлом");
            }
            ask(target, args, items, isMedia, action == SendMenu.Action.STRIP_RENAME);
            return;
        }
        List<Item> clean = new ArrayList<>();
        for (Item item : items) {
            if (MetadataCleaner.supports(item.name)) {
                // Сжимаемое видео Telegram перекодирует сам
                if (asFile || item.media == null || item.media.videoEditedInfo == null) clean.add(item);
            } else if (asFile) {
                throw new IOException("не умею очищать " + item.name);
            }
        }
        if (items.isEmpty()) throw new IOException("не удалось прочитать файл");
        new Thread(() -> send(target, args, items, isMedia, null, clean)).start();
    }

    private static void chooseMode(Method target, Object[] args, List<Item> items, boolean isMedia) {
        AndroidUtilities.runOnUIThread(() -> {
            BaseFragment fragment = LaunchActivity.getLastFragment();
            if (fragment == null || fragment.getParentActivity() == null) {
                fail(new IOException("не удалось открыть окно"));
                return;
            }
            CharSequence[] titles = {"Очистить метаданные", "Переименовать",
                    "Очистить и переименовать", "Без изменений"};
            SendMenu.Action[] actions = {SendMenu.Action.STRIP, SendMenu.Action.RENAME,
                    SendMenu.Action.STRIP_RENAME, SendMenu.Action.AS_IS};
            new AlertDialog.Builder(fragment.getParentActivity())
                    .setTitle("Как отправить")
                    .setItems(titles, (dialog, which) -> {
                        try {
                            if (actions[which] == SendMenu.Action.AS_IS) {
                                XposedBridge.invokeOriginalMethod(target, null, args);
                            } else {
                                process(target, args, items, isMedia, actions[which], true);
                            }
                        } catch (Throwable t) {
                            fail(t);
                        }
                    })
                    .show();
        });
    }

    @SuppressWarnings("unchecked")
    private static List<Item> fromMedia(Object[] args) {
        List<Item> items = new ArrayList<>();
        for (SendMessagesHelper.SendingMediaInfo media : (ArrayList<SendMessagesHelper.SendingMediaInfo>) args[1]) {
            Item item = new Item();
            item.media = media;
            item.path = media.path;
            item.uri = media.path == null ? media.uri : null;
            if (item.path == null && item.uri == null) return new ArrayList<>();
            item.name = nameOf(item);
            items.add(item);
        }
        return items;
    }

    @SuppressWarnings("unchecked")
    private static List<Item> fromDocuments(Object[] args) {
        List<Item> items = new ArrayList<>();
        ArrayList<String> paths = (ArrayList<String>) args[1];
        ArrayList<Uri> uris = (ArrayList<Uri>) args[3];
        if (paths != null) {
            for (String path : paths) {
                Item item = new Item();
                item.path = path;
                item.name = nameOf(item);
                items.add(item);
            }
        }
        if (uris != null) {
            for (Uri uri : uris) {
                Item item = new Item();
                item.uri = uri;
                item.name = nameOf(item);
                items.add(item);
            }
        }
        return items;
    }

    private static String nameOf(Item item) {
        if (item.path != null) return new File(item.path).getName();
        try (Cursor cursor = ApplicationLoader.applicationContext.getContentResolver()
                .query(item.uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) {
                return cursor.getString(0);
            }
        } catch (Exception e) {
            Main.log("name", e);
        }
        String last = item.uri.getLastPathSegment();
        return last == null ? "file" : new File(last).getName();
    }

    private static void ask(Method target, Object[] args, List<Item> items, boolean isMedia,
                            boolean strip) {
        AndroidUtilities.runOnUIThread(() -> {
            BaseFragment fragment = LaunchActivity.getLastFragment();
            if (fragment == null || fragment.getParentActivity() == null) {
                fail(new IOException("не удалось открыть окно"));
                return;
            }
            Context context = fragment.getParentActivity();
            LinearLayout layout = new LinearLayout(context);
            layout.setPadding(AndroidUtilities.dp(24), 0, AndroidUtilities.dp(24), 0);
            EditText input = new EditText(context);
            input.setSingleLine(true);
            input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
            input.setText(items.get(0).name);
            layout.addView(input, new LinearLayout.LayoutParams(-1, -2));

            new AlertDialog.Builder(context)
                    .setTitle("Имя файла")
                    .setView(layout)
                    .setPositiveButton("Отправить", (dialog, which) -> {
                        String newName = safeName(input.getText().toString(), items.get(0).name);
                        if (strip && !MetadataCleaner.supports(newName)) {
                            fail(new IOException("не умею очищать " + newName));
                            return;
                        }
                        List<Item> clean = strip ? items : new ArrayList<>();
                        new Thread(() -> send(target, args, items, isMedia, newName, clean)).start();
                    })
                    .setNegativeButton("Отмена", (dialog, which) -> {
                    })
                    .show();
        });
    }

    private static String safeName(String typed, String original) {
        String name = typed.trim().replaceAll("[/\\\\\\x00-\\x1f]", "_");
        if (name.isEmpty() || name.equals(".") || name.equals("..")) return original;
        int dot = original.lastIndexOf('.');
        String extension = dot < 0 ? "" : original.substring(dot);
        return name.toLowerCase().endsWith(extension.toLowerCase()) ? name : name + extension;
    }

    private static void send(Method target, Object[] args, List<Item> items, boolean isMedia,
                             String newName, List<Item> toClean) {
        try {
            ArrayList<String> paths = new ArrayList<>();
            for (Item item : items) {
                String name = newName != null ? newName : item.name;
                boolean clean = toClean.contains(item);
                if (newName != null || clean) {
                    File copy = prepare(item, name, clean);
                    item.path = copy.getAbsolutePath();
                    item.uri = null;
                    if (item.media != null) {
                        item.media.path = item.path;
                        item.media.uri = null;
                    }
                }
                if (item.path != null) paths.add(item.path);
            }
            if (!isMedia && (newName != null || !toClean.isEmpty())) {
                args[1] = paths;
                args[2] = new ArrayList<>(paths);
                args[3] = null;
            }
            AndroidUtilities.runOnUIThread(() -> {
                try {
                    XposedBridge.invokeOriginalMethod(target, null, args);
                } catch (Throwable t) {
                    fail(t);
                }
            });
        } catch (Throwable t) {
            // Если очистить не удалось, файл не отправляется вовсе
            fail(t);
        }
    }

    private static void fail(Throwable t) {
        Main.log("send", t);
        AndroidUtilities.runOnUIThread(() -> Toast.makeText(ApplicationLoader.applicationContext,
                "Файл не отправлен: " + t.getMessage(), Toast.LENGTH_LONG).show());
    }

    // Папка должна быть внешней: файлы из личной папки приложения Telegram не отправляет
    private static File root() {
        return new File(ApplicationLoader.applicationContext.getExternalCacheDir(), "herogramm");
    }

    private static File folder() throws IOException {
        File dir = new File(root(), UUID.randomUUID().toString());
        if (!dir.mkdirs()) throw new IOException("не удалось создать папку");
        return dir;
    }

    private static File prepare(Item item, String name, boolean clean) throws IOException {
        File copy = new File(folder(), name);
        try (InputStream in = item.path != null ? new FileInputStream(item.path)
                : ApplicationLoader.applicationContext.getContentResolver().openInputStream(item.uri);
             OutputStream out = new FileOutputStream(copy)) {
            if (in == null) throw new IOException("файл недоступен");
            byte[] buffer = new byte[65536];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        }
        if (!clean) return copy;
        File result = new File(folder(), name);
        MetadataCleaner.clean(copy, result);
        copy.delete();
        return result;
    }

    /** Удаляет копии старше суток. */
    static void cleanOldFiles() {
        File[] dirs = root().listFiles();
        if (dirs == null) return;
        long limit = System.currentTimeMillis() - 24 * 60 * 60 * 1000L;
        for (File dir : dirs) {
            if (dir.lastModified() > limit) continue;
            File[] files = dir.listFiles();
            if (files != null) for (File file : files) file.delete();
            dir.delete();
        }
    }
}
