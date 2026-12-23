package com.example.skeleton.features;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.InputFilter;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.example.skeleton.Feature;
import com.example.skeleton.Main;
import com.example.skeleton.Prefs;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ProfileActivity;

import java.lang.reflect.Field;
import java.util.List;

/** До пяти бумажных стикеров в профиле, перетаскиваются пальцем. Хранится только на устройстве. */
public final class Notes implements Feature {
    private static final String ON = "notes_on";
    private static final String TAG = "herogramm_note";
    private static final int LIMIT = 5;
    private static final int SIZE = 150;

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
        // Прозрачный слой: касания мимо стикеров проходят к профилю
        FrameLayout layer = new FrameLayout(root.getContext());
        layer.setTag(TAG);
        root.addView(layer, new FrameLayout.LayoutParams(-1, -1));
        fill(layer, id);
    }

    private static JSONArray load(long id) {
        try {
            String saved = store().getString("list_" + id, null);
            if (saved != null) return new JSONArray(saved);
            JSONArray list = new JSONArray();
            // Заметка из прошлой версии становится первым стикером
            String single = store().getString(Long.toString(id), "");
            if (!single.isEmpty()) list.put(note(single, 0.9, 0.7));
            return list;
        } catch (JSONException e) {
            Main.log("notes", e);
            return new JSONArray();
        }
    }

    private static JSONObject note(String text, double x, double y) throws JSONException {
        return new JSONObject().put("t", text).put("x", x).put("y", y);
    }

    private static void save(long id, JSONArray list) {
        store().edit().putString("list_" + id, list.toString()).remove(Long.toString(id)).apply();
    }

    private static void fill(FrameLayout layer, long id) {
        layer.removeAllViews();
        JSONArray list = load(id);
        for (int i = 0; i < list.length(); i++) sticker(layer, id, list, i);
        if (list.length() >= LIMIT) return;
        TextView add = new TextView(layer.getContext());
        add.setText("+ стикер");
        add.setTextColor(0xFF3E3200);
        int pad = AndroidUtilities.dp(12);
        add.setPadding(pad, pad / 2, pad, pad / 2);
        GradientDrawable chip = new GradientDrawable();
        chip.setColor(0xFFFFE97A);
        chip.setCornerRadius(pad);
        add.setBackground(chip);
        add.setOnClickListener(v -> edit(layer, id, -1));
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        params.setMargins(pad, pad, pad, pad * 2);
        layer.addView(add, params);
    }

    private static void sticker(FrameLayout layer, long id, JSONArray list, int index) {
        JSONObject note = list.optJSONObject(index);
        if (note == null) return;
        TextView view = new TextView(layer.getContext());
        view.setText(note.optString("t"));
        view.setTextSize(15);
        view.setTextColor(0xFF3E3200);
        view.setTypeface(Typeface.create("casual", Typeface.NORMAL));
        view.setMaxLines(6);
        view.setEllipsize(TextUtils.TruncateAt.END);
        int pad = AndroidUtilities.dp(14);
        view.setPadding(pad, AndroidUtilities.dp(22), pad, pad);
        view.setBackground(new Paper());
        view.setElevation(AndroidUtilities.dp(6));
        view.setRotation(new float[]{-3f, 2f, -1.5f, 3f, -2f}[index % 5]);
        int side = AndroidUtilities.dp(SIZE);
        layer.addView(view, new FrameLayout.LayoutParams(side, side));
        layer.post(() -> {
            view.setTranslationX((float) note.optDouble("x") * Math.max(0, layer.getWidth() - side));
            view.setTranslationY((float) note.optDouble("y") * Math.max(0, layer.getHeight() - side));
        });

        int slop = ViewConfiguration.get(layer.getContext()).getScaledTouchSlop();
        view.setOnTouchListener(new View.OnTouchListener() {
            private float downX, downY, startX, startY;
            private boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                float maxX = Math.max(1, layer.getWidth() - side);
                float maxY = Math.max(1, layer.getHeight() - side);
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getRawX();
                        downY = event.getRawY();
                        startX = v.getTranslationX();
                        startY = v.getTranslationY();
                        moved = false;
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - downX;
                        float dy = event.getRawY() - downY;
                        moved |= Math.hypot(dx, dy) > slop;
                        if (moved) {
                            v.setTranslationX(Math.max(0, Math.min(maxX, startX + dx)));
                            v.setTranslationY(Math.max(0, Math.min(maxY, startY + dy)));
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (moved) {
                            try {
                                note.put("x", v.getTranslationX() / maxX).put("y", v.getTranslationY() / maxY);
                                save(id, list);
                            } catch (JSONException e) {
                                Main.log("notes", e);
                            }
                        } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                            edit(layer, id, index);
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    /** Листок с загнутым уголком и полоской скотча. */
    private static final class Paper extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float fold = b.width() * 0.16f;
            Path sheet = new Path();
            sheet.moveTo(b.left, b.top);
            sheet.lineTo(b.right, b.top);
            sheet.lineTo(b.right, b.bottom - fold);
            sheet.lineTo(b.right - fold, b.bottom);
            sheet.lineTo(b.left, b.bottom);
            sheet.close();
            paint.setColor(0xFFFFE97A);
            canvas.drawPath(sheet, paint);
            Path corner = new Path();
            corner.moveTo(b.right, b.bottom - fold);
            corner.lineTo(b.right - fold, b.bottom - fold);
            corner.lineTo(b.right - fold, b.bottom);
            corner.close();
            paint.setColor(0xFFE3C94F);
            canvas.drawPath(corner, paint);
            paint.setColor(0x80FFFFFF);
            canvas.drawRect(b.width() * 0.3f, b.top, b.width() * 0.7f, b.top + b.height() * 0.1f, paint);
        }

        @Override
        public void getOutline(Outline outline) {
            outline.setRect(getBounds());
            outline.setAlpha(0.9f);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** index < 0: новый стикер. */
    private static void edit(FrameLayout layer, long id, int index) {
        Context context = layer.getContext();
        JSONArray list = load(id);
        EditText input = new EditText(context);
        input.setMinLines(3);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(500)});
        if (index >= 0) input.setText(list.optJSONObject(index).optString("t"));
        input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        input.setPadding(AndroidUtilities.dp(24), 0, AndroidUtilities.dp(24), AndroidUtilities.dp(8));
        AlertDialog.Builder builder = new AlertDialog.Builder(context)
                .setTitle("Стикер")
                .setView(input)
                .setPositiveButton("Сохранить", (dialog, which) -> {
                    String text = input.getText().toString().trim();
                    if (text.isEmpty()) return;
                    try {
                        if (index >= 0) list.optJSONObject(index).put("t", text);
                        else list.put(note(text, 0.1 + 0.15 * list.length(), 0.5 + 0.08 * list.length()));
                        save(id, list);
                        fill(layer, id);
                    } catch (JSONException e) {
                        Main.log("notes", e);
                    }
                })
                .setNegativeButton("Отмена", (dialog, which) -> {
                });
        if (index >= 0) {
            builder.setNeutralButton("Удалить", (dialog, which) -> {
                list.remove(index);
                save(id, list);
                fill(layer, id);
            });
        }
        builder.show();
    }

    @Override
    public void settings(Ui ui) {
        ui.header("Заметки");
        ui.check("Стикеры в профиле (до 5)", ON);
    }
}
