package com.example.skeleton.features;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;
import android.widget.Toast;

import com.example.skeleton.Feature;
import com.example.skeleton.Main;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.MessagesController;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.LaunchActivity;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Копии удалённых сообщений и прежних версий в папке, которую выбрал пользователь. */
public final class Export implements Feature {
    private static final int PICK_CODE = 0x4C4C;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

    private static Context context() {
        return ApplicationLoader.applicationContext;
    }

    private static SharedPreferences store() {
        return context().getSharedPreferences("herogramm_export", Context.MODE_PRIVATE);
    }

    private static Uri folder() {
        String saved = store().getString("tree", null);
        return saved == null ? null : Uri.parse(saved);
    }

    static void deleted(int account, long dialog, TLRPC.Message message) {
        if (folder() == null || DialogObject.isEncryptedDialog(dialog)) return;
        String stem = stem(account, dialog, message.id);
        String text = message.message == null ? "" : message.message;
        InputStream media = null;
        String extension = "";
        try {
            if (message.media != null) {
                File file = FileLoader.getInstance(account).getPathToMessage(message);
                // Поток открыт сразу: копия получится, даже если клиент удалит файл
                if (file != null && file.isFile()) {
                    media = new FileInputStream(file);
                    int dot = file.getName().lastIndexOf('.');
                    if (dot >= 0) extension = file.getName().substring(dot + 1);
                }
            }
        } catch (Exception e) {
            Main.log("export media", e);
        }
        InputStream stream = media;
        String suffix = extension;
        IO.execute(() -> {
            try (InputStream in = stream) {
                if (!text.isEmpty()) write(stem + "_удалено.txt", "text/plain", text);
                if (in != null) {
                    String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(suffix);
                    copy(stem + "_удалено" + (suffix.isEmpty() ? "" : "." + suffix),
                            mime == null ? "application/octet-stream" : mime, in);
                }
            } catch (Exception e) {
                Main.log("export", e);
            }
        });
    }

    /** key: account:dialog:id */
    static void edited(String key, String was) {
        if (folder() == null || was.isEmpty()) return;
        String[] parts = key.split(":");
        long dialog = Long.parseLong(parts[1]);
        if (DialogObject.isEncryptedDialog(dialog)) return;
        String stem = stem(Integer.parseInt(parts[0]), dialog, Integer.parseInt(parts[2]));
        IO.execute(() -> {
            try {
                write(stem + "_до_правки.txt", "text/plain", was);
            } catch (Exception e) {
                Main.log("export", e);
            }
        });
    }

    private static String stem(int account, long dialog, int id) {
        MessagesController controller = MessagesController.getInstance(account);
        TLRPC.Chat chat = dialog < 0 ? controller.getChat(-dialog) : null;
        TLRPC.User user = dialog > 0 ? controller.getUser(dialog) : null;
        String name = chat != null ? chat.title : user != null ? user.first_name : null;
        if (name == null) name = String.valueOf(dialog);
        name = name.replaceAll("[^\\p{L}\\p{N} _-]", "").trim();
        if (name.length() > 40) name = name.substring(0, 40);
        String time = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(new Date());
        return (name.isEmpty() ? String.valueOf(dialog) : name) + "_" + time + "_" + id;
    }

    private static void write(String name, String mime, String text) throws Exception {
        copy(name, mime, new java.io.ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static void copy(String name, String mime, InputStream in) throws Exception {
        Uri tree = folder();
        if (tree == null) return;
        ContentResolver resolver = context().getContentResolver();
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(
                tree, DocumentsContract.getTreeDocumentId(tree));
        Uri file = DocumentsContract.createDocument(resolver, parent, mime, name);
        if (file == null) return;
        try (OutputStream out = resolver.openOutputStream(file)) {
            byte[] buffer = new byte[32 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        }
    }

    @Override
    public void install(List<XC_MethodHook.Unhook> hooks) throws Exception {
        hooks.add(XposedBridge.hookMethod(LaunchActivity.class.getDeclaredMethod(
                "onActivityResult", int.class, int.class, Intent.class), new XC_MethodHook() {
            @Override
            public void beforeHookedMethod(MethodHookParam param) {
                if ((Integer) param.args[0] != PICK_CODE) return;
                param.setResult(null);
                Intent data = (Intent) param.args[2];
                if ((Integer) param.args[1] != Activity.RESULT_OK || data == null
                        || data.getData() == null) return;
                try {
                    context().getContentResolver().takePersistableUriPermission(data.getData(),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    store().edit().putString("tree", data.getData().toString()).apply();
                    Toast.makeText(context(), "Папка выбрана", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Main.log("export folder", e);
                }
            }
        }));
    }

    @Override
    public void settings(Ui ui) {
        ui.header("Копии в папку");
        Uri tree = folder();
        String label = "не выбрана";
        if (tree != null) {
            String id = DocumentsContract.getTreeDocumentId(tree);
            label = id.substring(id.lastIndexOf(':') + 1);
        }
        ui.row("Папка", label, () -> {
            // Контекст страницы может быть обёрткой, поэтому берём Activity у фрагмента
            BaseFragment fragment = LaunchActivity.getLastFragment();
            if (fragment != null && fragment.getParentActivity() != null) {
                fragment.getParentActivity().startActivityForResult(
                        new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_CODE);
            }
        });
        if (tree != null) {
            ui.row("Не сохранять в папку", "", () -> {
                store().edit().remove("tree").apply();
                ui.refresh();
            });
        }
    }
}
