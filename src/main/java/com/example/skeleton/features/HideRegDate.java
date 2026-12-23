package com.example.skeleton.features;

import com.example.skeleton.Feature;
import com.example.skeleton.Main;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Cells.UserInfoCell;

import java.util.List;

/** Убирает строку о дате регистрации из карточки незнакомого собеседника. */
public final class HideRegDate implements Feature {
    @Override
    public void install(List<XC_MethodHook.Unhook> hooks) throws Exception {
        hooks.add(XposedBridge.hookMethod(
                UserInfoCell.class.getDeclaredMethod("set", long.class, TLRPC.PeerSettings.class),
                new XC_MethodHook() {
                    private final ThreadLocal<String> saved = new ThreadLocal<>();

                    @Override
                    public void beforeHookedMethod(MethodHookParam param) {
                        TLRPC.PeerSettings settings = (TLRPC.PeerSettings) param.args[1];
                        if (settings == null) return;
                        saved.set(settings.registration_month);
                        settings.registration_month = null;
                    }

                    @Override
                    public void afterHookedMethod(MethodHookParam param) {
                        TLRPC.PeerSettings settings = (TLRPC.PeerSettings) param.args[1];
                        if (settings != null) settings.registration_month = saved.get();
                        saved.remove();
                    }
                }));
    }
}
