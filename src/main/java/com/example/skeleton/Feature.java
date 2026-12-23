package com.example.skeleton;

import android.content.Context;

import de.robv.android.xposed.XC_MethodHook;

import java.util.List;

/** Отключаемый модуль. Новый модуль = новый файл в пакете features. */
public interface Feature {
    default void register() {
    }

    void install(List<XC_MethodHook.Unhook> hooks) throws Exception;

    /** true: настройки показываются на вкладке «Экспериментальные». */
    default boolean experimental() {
        return false;
    }

    default void settings(Ui ui) {
    }

    default void stop() {
    }

    interface Ui {
        Context context();

        void header(String text);

        void check(String text, String key);

        void row(String text, String value, Runnable action);

        void refresh();

        /** Ползунок по списку значений; значение хранится как число. */
        void slider(String title, String key, int[] values, java.util.function.IntFunction<String> label);
    }
}
