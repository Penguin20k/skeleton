package com.example.skeleton;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Настройки Herogramm, их экспорт и импорт. */
public final class Prefs {
    public static final String DUPLICATES = "filter_duplicates";
    public static final String KEYWORDS_ON = "filter_keywords_on";
    public static final String KEYWORDS = "filter_keywords";
    public static final String RENAME = "menu_rename";
    public static final String STRIP = "menu_strip";
    public static final String STRIP_ALWAYS = "strip_every_file";
    public static final String FORWARDS = "filter_forwards";
    public static final String LINKS = "filter_links";
    public static final String BUTTONS = "filter_bot_buttons";
    public static final String STICKERS = "filter_stickers";
    public static final String GIFS = "filter_gifs";
    public static final String LONG_DUPLICATES = "filter_only_long_duplicates";
    public static final String PRIVATE = "filter_private_chats";
    public static final String SETTINGS_ROW = "settings_row";

    public static final String AUTO_CHECK = "auto_check";

    private static final String[] FLAGS = {DUPLICATES, KEYWORDS_ON, RENAME, STRIP, AUTO_CHECK,
            STRIP_ALWAYS, FORWARDS, LINKS, BUTTONS, STICKERS, GIFS, LONG_DUPLICATES, PRIVATE, SETTINGS_ROW};
    private static final Set<String> EXTRA = new LinkedHashSet<>();
    private static final Map<String, Integer> NUMBERS = new LinkedHashMap<>();
    private static SharedPreferences prefs;

    public static final String REPEAT_AFTER = "filter_repeat_after";
    public static final String FILTER_MARK = "filter_as_deleted";

    static {
        NUMBERS.put(REPEAT_AFTER, 1);
        EXTRA.add(FILTER_MARK);
    }

    private Prefs() {
    }

    static void init(Context context) {
        prefs = context.getSharedPreferences("herogramm", Context.MODE_PRIVATE);
    }

    public static boolean get(String key) {
        if (RENAME.equals(key) || STRIP.equals(key)) return true;
        if (STRIP_ALWAYS.equals(key)) return false;
        // Проверка обновлений включена по умолчанию, остальное выключено
        boolean fallback = AUTO_CHECK.equals(key) || RENAME.equals(key)
                || STRIP.equals(key) || SETTINGS_ROW.equals(key);
        return prefs == null ? fallback : prefs.getBoolean(key, fallback);
    }

    public static void set(String key, boolean value) {
        prefs.edit().putBoolean(key, value).apply();
        SpamFilter.reset();
    }

    /** Флаг модуля: по умолчанию выключен, попадает в экспорт. */
    public static void register(String key) {
        EXTRA.add(key);
    }

    public static void register(String key, int fallback) {
        NUMBERS.put(key, fallback);
    }

    public static int number(String key) {
        Integer fallback = NUMBERS.get(key);
        int value = fallback == null ? 0 : fallback;
        return prefs == null ? value : prefs.getInt(key, value);
    }

    public static void setNumber(String key, int value) {
        prefs.edit().putInt(key, value).apply();
        SpamFilter.reset();
    }

    public static String keywords() {
        return prefs == null ? "" : prefs.getString(KEYWORDS, "");
    }

    public static void setKeywords(String value) {
        prefs.edit().putString(KEYWORDS, value).apply();
        SpamFilter.reset();
    }

    public static void reset() {
        prefs.edit().clear().apply();
        SpamFilter.reset();
    }

    public static String export() throws JSONException {
        JSONObject json = new JSONObject();
        json.put("app", "herogramm");
        for (String key : FLAGS) json.put(key, get(key));
        for (String key : EXTRA) json.put(key, get(key));
        for (String key : NUMBERS.keySet()) json.put(key, number(key));
        json.put(KEYWORDS, keywords());
        return json.toString(2);
    }

    /** Берёт только известные ключи. Чужой файл отклоняется целиком. */
    public static void importFrom(String text) throws JSONException {
        JSONObject json = new JSONObject(text);
        if (!"herogramm".equals(json.optString("app"))) {
            throw new JSONException("это не файл настроек Herogramm");
        }
        SharedPreferences.Editor editor = prefs.edit();
        for (String key : FLAGS) {
            if (json.has(key)) editor.putBoolean(key, json.getBoolean(key));
        }
        for (String key : EXTRA) {
            if (json.has(key)) editor.putBoolean(key, json.getBoolean(key));
        }
        for (String key : NUMBERS.keySet()) {
            if (json.has(key)) editor.putInt(key, Math.max(0, json.getInt(key)));
        }
        if (json.has(KEYWORDS)) editor.putString(KEYWORDS, json.getString(KEYWORDS));
        editor.apply();
        SpamFilter.reset();
    }
}
