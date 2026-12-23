package com.example.skeleton.features;

import com.example.skeleton.Feature;
import com.example.skeleton.Prefs;

import de.robv.android.xposed.XC_MethodHook;

import java.util.List;

/** Настройка «спрашивать перед отправкой»; сам перехват в SendHooks. */
public final class SendAsk implements Feature {
    @Override
    public void register() {
        Prefs.register("send_ask");
    }

    @Override
    public void install(List<XC_MethodHook.Unhook> hooks) {
    }

    @Override
    public void settings(Ui ui) {
        ui.header("Отправка");
        ui.check("Спрашивать режим перед отправкой файла", "send_ask");
    }
}
