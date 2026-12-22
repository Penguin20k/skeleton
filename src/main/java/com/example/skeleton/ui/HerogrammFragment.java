package com.example.skeleton.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

import com.example.skeleton.Main;
import com.example.skeleton.Prefs;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.HeaderCell;
import org.telegram.ui.Cells.TextCheckCell;
import org.telegram.ui.Cells.TextSettingsCell;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public class HerogrammFragment extends BaseFragment {
    private static final int EXPORT = 7101;
    private static final int IMPORT = 7102;
    private LinearLayout list;

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setTitle("Herogramm");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) finishFragment();
            }
        });
        ScrollView scroll = new ScrollView(context);
        scroll.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));
        list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        build(context);
        fragmentView = scroll;
        return fragmentView;
    }

    private void build(Context context) {
        list.removeAllViews();
        header(context, "Фильтр спама");
        check(context, "Скрывать одинаковые сообщения в группах", Prefs.DUPLICATES);
        check(context, "Скрывать по словам", Prefs.KEYWORDS_ON);
        button(context, "Список слов", v -> editKeywords(context));
        header(context, "Отправка файлом");
        check(context, "Переименовывать перед отправкой", Prefs.RENAME);
        check(context, "Предлагать удаление метаданных", Prefs.STRIP);
        header(context, "Настройки Herogramm");
        button(context, "Экспорт в файл", v -> pick(Intent.ACTION_CREATE_DOCUMENT, EXPORT));
        button(context, "Импорт из файла", v -> pick(Intent.ACTION_OPEN_DOCUMENT, IMPORT));
    }

    private void add(View view) {
        view.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        list.addView(view, new LinearLayout.LayoutParams(-1, -2));
    }

    private void header(Context context, String text) {
        HeaderCell cell = new HeaderCell(context);
        cell.setText(text);
        add(cell);
    }

    private void check(Context context, String text, String key) {
        TextCheckCell cell = new TextCheckCell(context);
        cell.setTextAndCheck(text, Prefs.get(key), true);
        cell.setOnClickListener(v -> {
            Prefs.set(key, !Prefs.get(key));
            cell.setChecked(Prefs.get(key));
        });
        add(cell);
    }

    private void button(Context context, String text, View.OnClickListener listener) {
        TextSettingsCell cell = new TextSettingsCell(context);
        cell.setText(text, true);
        cell.setOnClickListener(listener);
        add(cell);
    }

    private void editKeywords(Context context) {
        EditText input = new EditText(context);
        input.setMinLines(3);
        input.setHint("по одному слову или фразе в строке");
        input.setText(Prefs.keywords());
        input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        input.setHintTextColor(Theme.getColor(Theme.key_dialogTextGray3));
        input.setPadding(AndroidUtilities.dp(24), 0, AndroidUtilities.dp(24), AndroidUtilities.dp(8));
        showDialog(new AlertDialog.Builder(context)
                .setTitle("Список слов")
                .setView(input)
                .setPositiveButton("Сохранить", (dialog, which) -> Prefs.setKeywords(input.getText().toString()))
                .setNegativeButton("Отмена", (dialog, which) -> {
                })
                .create());
    }

    private void pick(String action, int code) {
        Intent intent = new Intent(action);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        if (code == EXPORT) {
            intent.setType("application/json");
            intent.putExtra(Intent.EXTRA_TITLE, "herogramm-settings.json");
        } else {
            intent.setType("*/*");
        }
        try {
            startActivityForResult(intent, code);
        } catch (Exception e) {
            toast("Не удалось открыть выбор файла");
        }
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return;
        Activity activity = getParentActivity();
        if (activity == null) return;
        try {
            if (requestCode == EXPORT) {
                try (OutputStream out = activity.getContentResolver().openOutputStream(data.getData(), "wt")) {
                    out.write(Prefs.export().getBytes(StandardCharsets.UTF_8));
                }
                toast("Настройки сохранены");
            } else if (requestCode == IMPORT) {
                try (InputStream in = activity.getContentResolver().openInputStream(data.getData())) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        bytes.write(buffer, 0, read);
                        if (bytes.size() > 256 * 1024) throw new IllegalArgumentException("файл слишком большой");
                    }
                    Prefs.importFrom(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
                }
                if (list != null) build(list.getContext());
                toast("Настройки загружены");
            }
        } catch (Exception e) {
            Main.log("settings file", e);
            toast("Ошибка: " + e.getMessage());
        }
    }

    private void toast(String text) {
        Activity activity = getParentActivity();
        if (activity != null) Toast.makeText(activity, text, Toast.LENGTH_LONG).show();
    }
}
