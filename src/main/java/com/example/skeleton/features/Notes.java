package com.example.skeleton.features;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.text.InputFilter;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.example.skeleton.Feature;
import com.example.skeleton.Main;
import com.example.skeleton.Prefs;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ProfileActivity;

import java.lang.reflect.Field;
import java.util.List;

/** Жёлтый стикер-заметка в профиле. Хранится только на устройстве. */
public final class Notes implements Feature {
    private static final String ON = "notes_on";
    private static final String TAG = "herogramm_note";

    @Override
    public void register() {
        Prefs.register(ON);
    }

    @Override
    public void install(List<XC_MethodHook.Unhook> hooks) throws Exception {
        Field userId = ProfileActivity.class.getDeclaredField("userId");
        userId.setAccessible(true);
        hooks.add(XposedBridge.hookMethod(
                ProfileActivity.class.getDeclaredMethod("createView", Context.class),
                new XC_MethodHook() {
                    @Override
                    public void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (!Prefs.get(ON) || !(param.getResult() instanceof FrameLayout)) return;
                            long id = userId.getLong(param.thisObject);
                            if (id > 0) attach((FrameLayout) param.getResult(), id);
                        } catch (Throwable t) {
                            Main.log("note", t);
                        }
                    }
                }));
    }

    private static SharedPreferences store() {
        return ApplicationLoader.applicationContext
                .getSharedPreferences("herogramm_notes", Context.MODE_PRIVATE);
    }

    private static void attach(FrameLayout root, long id) {
        View old = root.findViewWithTag(TAG);
        if (old != null) root.removeView(old);

        TextView sticker = new TextView(root.getContext());
        sticker.setTag(TAG);
        sticker.setTextSize(13);
        sticker.setTextColor(0xFF3E3200);
        sticker.setMaxLines(4);
        sticker.setEllipsize(TextUtils.TruncateAt.END);
        sticker.setMaxWidth(AndroidUtilities.dp(200));
        int side = AndroidUtilities.dp(12);
        sticker.setPadding(side, AndroidUtilities.dp(8), side, AndroidUtilities.dp(8));
        GradientDrawable paper = new GradientDrawable();
        paper.setColor(0xFFFFE97A);
        paper.setCornerRadius(AndroidUtilities.dp(6));
        sticker.setBackground(paper);
        sticker.setElevation(AndroidUtilities.dp(4));
        sticker.setRotation(-2f);
        render(sticker, id);
        sticker.setOnClickListener(v -> edit(sticker, id));

        // Поверх экрана в углу: строки профиля не сдвигаются
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        params.setMargins(side, side, AndroidUtilities.dp(16), AndroidUtilities.dp(24));
        root.addView(sticker, params);
    }

    private static void render(TextView sticker, long id) {
        String note = store().getString(Long.toString(id), "");
        sticker.setText(note.isEmpty() ? "+ заметка" : note);
    }

    private static void edit(TextView sticker, long id) {
        Context context = sticker.getContext();
        String key = Long.toString(id);
        EditText input = new EditText(context);
        input.setMinLines(2);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(500)});
        input.setText(store().getString(key, ""));
        input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        input.setPadding(AndroidUtilities.dp(24), 0, AndroidUtilities.dp(24), AndroidUtilities.dp(8));
        new AlertDialog.Builder(context)
                .setTitle("Заметка")
                .setView(input)
                .setPositiveButton("Сохранить", (dialog, which) -> {
                    String text = input.getText().toString().trim();
                    SharedPreferences.Editor editor = store().edit();
                    if (text.isEmpty()) editor.remove(key);
                    else editor.putString(key, text);
                    editor.apply();
                    render(sticker, id);
                })
                .setNeutralButton("Удалить", (dialog, which) -> {
                    store().edit().remove(key).apply();
                    render(sticker, id);
                })
                .setNegativeButton("Отмена", (dialog, which) -> {
                })
                .show();
    }

    @Override
    public void settings(Ui ui) {
        ui.header("Заметки");
        ui.check("Стикер-заметка в профиле", ON);
    }
}
