package com.example.skeleton.features;

import android.app.Activity;

import com.example.skeleton.Feature;
import com.example.skeleton.Main;
import com.example.skeleton.Prefs;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.telegram.messenger.MessageObject;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.voip.VoIPHelper;
import org.telegram.ui.LaunchActivity;

import java.lang.reflect.Method;
import java.util.List;

/** «Отправить?» перед стикером, GIF, голосовым, кружком и звонком. */
public final class SendConfirm implements Feature {
    private static final String STICKER = "confirm_sticker";
    private static final String GIF = "confirm_gif";
    private static final String VOICE = "confirm_voice";
    private static final String ROUND = "confirm_round";
    private static final String CALL = "confirm_call";
    /** Подтверждённый вызов: вложенные перегрузки не спрашивают повторно. */
    private boolean confirmed;

    @Override
    public void register() {
        for (String key : new String[]{STICKER, GIF, VOICE, ROUND, CALL}) Prefs.register(key);
    }

    @Override
    public void install(List<XC_MethodHook.Unhook> hooks) throws Exception {
        Method send = SendMessagesHelper.class.getDeclaredMethod(
                "sendMessage", SendMessagesHelper.SendMessageParams.class);
        hooks.add(XposedBridge.hookMethod(send, ask(send, false)));
        for (Method method : VoIPHelper.class.getDeclaredMethods()) {
            if (!method.getName().equals("startCall")) continue;
            method.setAccessible(true);
            hooks.add(XposedBridge.hookMethod(method, ask(method, true)));
        }
    }

    private static String question(SendMessagesHelper.SendMessageParams params) {
        if (params.retryMessageObject != null) return null;
        TLRPC.Document document = params.document;
        if (params.videoEditedInfo != null && params.videoEditedInfo.roundVideo
                || document != null && MessageObject.isRoundVideoDocument(document)) {
            return Prefs.get(ROUND) ? "Отправить кружок?" : null;
        }
        if (document == null) return null;
        if (MessageObject.isVoiceDocument(document)) {
            return Prefs.get(VOICE) ? "Отправить голосовое? При отмене запись пропадёт." : null;
        }
        if (MessageObject.isStickerDocument(document)
                || MessageObject.isAnimatedStickerDocument(document, true)) {
            return Prefs.get(STICKER) ? "Отправить стикер?" : null;
        }
        return Prefs.get(GIF) && MessageObject.isGifDocument(document) ? "Отправить GIF?" : null;
    }

    private XC_MethodHook ask(Method method, boolean call) {
        return new XC_MethodHook() {
            @Override
            public void beforeHookedMethod(MethodHookParam param) {
                try {
                    if (confirmed) return;
                    String text = call ? (Prefs.get(CALL) ? "Позвонить?" : null)
                            : question((SendMessagesHelper.SendMessageParams) param.args[0]);
                    if (text == null) return;
                    BaseFragment fragment = LaunchActivity.getLastFragment();
                    Activity activity = fragment == null ? null : fragment.getParentActivity();
                    if (activity == null) return;
                    Object target = param.thisObject;
                    Object[] args = param.args.clone();
                    new AlertDialog.Builder(activity)
                            .setTitle(text)
                            .setPositiveButton(call ? "Позвонить" : "Отправить", (dialog, which) -> {
                                confirmed = true;
                                try {
                                    XposedBridge.invokeOriginalMethod(method, target, args);
                                } catch (Throwable t) {
                                    Main.log("confirm", t);
                                } finally {
                                    confirmed = false;
                                }
                            })
                            .setNegativeButton("Отмена", (dialog, which) -> {
                            })
                            .show();
                    param.setResult(null);
                } catch (Throwable t) {
                    Main.log("confirm", t);
                }
            }
        };
    }

    @Override
    public void settings(Ui ui) {
        ui.header("Спрашивать перед отправкой");
        ui.check("Стикеры", STICKER);
        ui.check("GIF", GIF);
        ui.check("Голосовые", VOICE);
        ui.check("Кружки", ROUND);
        ui.check("Звонки", CALL);
    }
}
