package com.example.skeleton.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import com.example.skeleton.Feature;
import com.example.skeleton.Features;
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
import org.telegram.ui.Cells.TextCell;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.IntFunction;

public class HerogrammFragment extends BaseFragment {
    private static final int EXPORT = 7101;
    private static final int IMPORT = 7102;

    private static final int HOME = 0;
    private static final int SPAM = 1;
    private static final int FILES = 2;
    private static final int SETTINGS = 3;
    private static final int UPDATES = 4;
    private static final int MODULES = 5;
    private static final String[] TITLES = {
            "Herogramm", "Фильтр спама", "Отправка файлов", "Настройки", "Обновление", "Модули"};


    private final int page;
    private LinearLayout list;

    public HerogrammFragment() {
        this(HOME);
    }

    private HerogrammFragment(int page) {
        super();
        this.page = page;
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setTitle(page == HOME ? "" : TITLES[page]);
        // Заголовок того же цвета, что и экран, без тени
        int textColor = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText);
        actionBar.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        actionBar.setItemsColor(textColor, false);
        actionBar.setTitleColor(textColor);
        actionBar.setItemsBackgroundColor(Theme.getColor(Theme.key_listSelector), false);
        actionBar.setCastShadows(false);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) finishFragment();
            }
        });
        ScrollView scroll = new ScrollView(context);
        scroll.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        build(context);
        fragmentView = scroll;
        return fragmentView;
    }

    private void build(Context context) {
        list.removeAllViews();
        if (page == HOME) {
            logo(context);
            header(context, "Категории");
            row(context, "Модули", null, "msg_settings", true, v -> open(MODULES));
            row(context, "Фильтр спама", null, "msg_block", true, v -> open(SPAM));
            row(context, "Отправка файлов", null, "msg_sendfile", true, v -> open(FILES));
            row(context, "Настройки", null, "msg_settings", false, v -> open(SETTINGS));
            header(context, "О плагине");
            row(context, "Обновление", Main.version(), "msg_retry", false, v -> open(UPDATES));
        } else if (page == MODULES) {
            Features.settings(ui(context));
        } else if (page == SPAM) {
            header(context, "Повторы и слова");
            check(context, "Скрывать одинаковые сообщения", Prefs.DUPLICATES);
            slider(context, "Показывать копий до скрытия", Prefs.REPEAT_AFTER,
                    new int[]{1, 2, 3, 4, 5, 7, 10, 15, 20}, String::valueOf);
            check(context, "Только длинные повторы (от 60 знаков)", Prefs.LONG_DUPLICATES);
            check(context, "Скрывать по словам", Prefs.KEYWORDS_ON);
            row(context, "Список слов", null, "msg_edit", false, v -> editKeywords(context));
            header(context, "Что ещё скрывать");
            check(context, "Пересланные сообщения", Prefs.FORWARDS);
            check(context, "Сообщения со ссылками", Prefs.LINKS);
            check(context, "Сообщения с кнопками ботов", Prefs.BUTTONS);
            check(context, "Стикеры", Prefs.STICKERS);
            check(context, "GIF", Prefs.GIFS);
            header(context, "Где");
            check(context, "Фильтровать и личные чаты", Prefs.PRIVATE);
        } else if (page == FILES) {
            header(context, "Меню по зажатию кнопки отправки");
            check(context, "Пункт «Без метаданных»", Prefs.STRIP);
            check(context, "Пункт «Переименовать»", Prefs.RENAME);
            header(context, "Автоматически");
            check(context, "Очищать каждый отправляемый файл", Prefs.STRIP_ALWAYS);
        } else if (page == SETTINGS) {
            header(context, "Резервная копия");
            row(context, "Экспорт в файл", null, "msg_share", true,
                    v -> pick(Intent.ACTION_CREATE_DOCUMENT, EXPORT));
            row(context, "Импорт из файла", null, "msg_download", true,
                    v -> pick(Intent.ACTION_OPEN_DOCUMENT, IMPORT));
            row(context, "Сбросить настройки", null, "msg_delete", false, v -> {
                Prefs.reset();
                build(context);
                toast("Настройки сброшены");
            });
        } else {
            row(context, "Проверить обновления", Main.version(), "msg_retry", true, v -> Main.checkUpdates());
            check(context, "Проверять при запуске", Prefs.AUTO_CHECK);
        }
    }

    private Feature.Ui ui(Context context) {
        return new Feature.Ui() {
            @Override
            public Context context() {
                return context;
            }

            @Override
            public void header(String text) {
                HerogrammFragment.this.header(context, text);
            }

            @Override
            public void check(String text, String key) {
                TextCheckCell cell = new TextCheckCell(context);
                cell.setTextAndCheck(text, Prefs.get(key), true);
                cell.setOnClickListener(v -> {
                    Prefs.set(key, !Prefs.get(key));
                    refresh();
                });
                add(cell);
            }

            @Override
            public void row(String text, String value, Runnable action) {
                HerogrammFragment.this.row(context, text, value, "msg_settings", true, v -> action.run());
            }

            @Override
            public void slider(String title, String key, int[] values, IntFunction<String> label) {
                HerogrammFragment.this.slider(context, title, key, values, label);
            }

            @Override
            public void refresh() {
                build(context);
            }
        };
    }

    private void slider(Context context, String title, String key, int[] values,
                        IntFunction<String> label) {
        int index = 0;
        for (int i = 0; i < values.length; i++) if (values[i] == Prefs.number(key)) index = i;
        TextView text = new TextView(context);
        text.setTextSize(16);
        text.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        text.setPadding(AndroidUtilities.dp(21), AndroidUtilities.dp(12), AndroidUtilities.dp(21), 0);
        text.setText(title + ": " + label.apply(values[index]));
        add(text);
        SeekBar bar = new SeekBar(context);
        bar.setMax(values.length - 1);
        bar.setProgress(index);
        bar.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(12),
                AndroidUtilities.dp(24), AndroidUtilities.dp(12));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seek, int progress, boolean fromUser) {
                text.setText(title + ": " + label.apply(values[progress]));
            }

            @Override
            public void onStartTrackingTouch(SeekBar seek) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seek) {
                Prefs.setNumber(key, values[seek.getProgress()]);
            }
        });
        add(bar);
    }

    private void open(int target) {
        presentFragment(new HerogrammFragment(target));
    }

    /** Значок, название и версия, как на экране настроек exteraGram. */
    private void logo(Context context) {
        ImageView icon = new ImageView(context);
        icon.setImageBitmap(Avatar.load());
        icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(AndroidUtilities.dp(22));
        icon.setBackground(shape);
        icon.setClipToOutline(true);

        LinearLayout.LayoutParams square = new LinearLayout.LayoutParams(
                AndroidUtilities.dp(84), AndroidUtilities.dp(84));
        square.gravity = Gravity.CENTER_HORIZONTAL;
        square.topMargin = AndroidUtilities.dp(16);
        list.addView(icon, square);

        centered(context, "Herogramm", 20, Theme.key_windowBackgroundWhiteBlackText, 16);
        centered(context, Main.version(), 15, Theme.key_windowBackgroundWhiteBlackText, 4);
    }

    private void centered(Context context, String text, int size, int color, int top) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(Theme.getColor(color));
        view.setGravity(Gravity.CENTER);
        view.setPadding(0, AndroidUtilities.dp(top), 0, 0);
        list.addView(view, new LinearLayout.LayoutParams(-1, -2));
    }

    private void add(View view) {
        list.addView(view, new LinearLayout.LayoutParams(-1, -2));
    }

    private void header(Context context, String text) {
        HeaderCell cell = new HeaderCell(context);
        cell.setText(text);
        cell.setPadding(0, AndroidUtilities.dp(16), 0, 0);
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

    private void row(Context context, String text, String value, String iconName, boolean divider,
                     View.OnClickListener listener) {
        // Значок ищется по имени при запуске: в новых версиях номера ресурсов другие
        int icon = context.getResources().getIdentifier(iconName, "drawable", context.getPackageName());
        if (icon == 0) icon = R.drawable.msg_settings;
        TextCell cell = new TextCell(context);
        if (value == null) {
            cell.setTextAndIcon(text, icon, divider);
        } else {
            cell.setTextAndValueAndIcon(text, value, icon, divider);
        }
        cell.setBackground(Theme.getSelectorDrawable(false));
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
