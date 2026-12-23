package com.example.skeleton.features;

import com.example.skeleton.Feature;
import com.example.skeleton.Prefs;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.telegram.messenger.UserConfig;

import java.util.List;

/** Только интерфейс на этом устройстве: сервер премиум-функции не выдаёт. */
public final class Premium implements Feature {
    private static final String ON = "local_premium";

    @Override
    public void register() {
        Prefs.register(ON);
    }

    @Override
    public void install(List<XC_MethodHook.Unhook> hooks) throws Exception {
        hooks.add(XposedBridge.hookMethod(UserConfig.class.getDeclaredMethod("isPremium"),
                new XC_MethodHook() {
                    @Override
                    public void afterHookedMethod(MethodHookParam param) {
                        if (Prefs.get(ON)) param.setResult(true);
                    }
                }));
    }

    @Override
    public void settings(Ui ui) {
        ui.header("Локальный премиум");
        ui.check("Включить (после перезапуска)", ON);
    }
}
