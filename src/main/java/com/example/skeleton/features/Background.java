package com.example.skeleton.features;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;

import com.example.skeleton.Feature;
import com.example.skeleton.Main;
import com.example.skeleton.Prefs;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.NotificationsService;
import org.telegram.tgnet.ConnectionsManager;

import java.lang.reflect.Method;
import java.util.List;

/** Постоянное уведомление и соединение, которое не засыпает при сворачивании. */
public final class Background implements Feature {
    private static final String ON = "background_work";
    private static final String CHANNEL = "herogramm_background";
    private static final int ID = 0x4845524F;
    private boolean foreground;

    @Override
    public void register() {
        Prefs.register(ON);
    }

    @Override
    public boolean experimental() {
        return true;
    }

    @Override
    public void install(List<XC_MethodHook.Unhook> hooks) throws Exception {
        for (Method method : ConnectionsManager.class.getDeclaredMethods()) {
            if (!method.getName().equals("setAppPaused")) continue;
            method.setAccessible(true);
            hooks.add(XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                public void beforeHookedMethod(MethodHookParam param) {
                    if (Prefs.get(ON) && Boolean.TRUE.equals(param.args[0])) param.setResult(null);
                }
            }));
        }
        hooks.add(XposedBridge.hookMethod(NotificationsService.class.getDeclaredMethod(
                "onStartCommand", Intent.class, int.class, int.class), new XC_MethodHook() {
            @Override
            public void afterHookedMethod(MethodHookParam param) {
                if (!Prefs.get(ON)) return;
                try {
                    ((Service) param.thisObject).startForeground(ID, notification());
                    foreground = true;
                    param.setResult(Service.START_STICKY);
                } catch (Throwable t) {
                    // Клиенту не разрешена служба переднего плана: остаётся обычное уведомление
                    Main.log("background service", t);
                }
            }
        }));
        if (Prefs.get(ON)) start();
    }

    private static Context context() {
        return ApplicationLoader.applicationContext;
    }

    private static NotificationManager manager() {
        return (NotificationManager) context().getSystemService(Context.NOTIFICATION_SERVICE);
    }

    private static Notification notification() {
        manager().createNotificationChannel(new NotificationChannel(
                CHANNEL, "Работа в фоне", NotificationManager.IMPORTANCE_LOW));
        int icon = context().getResources()
                .getIdentifier("notification", "drawable", context().getPackageName());
        return new Notification.Builder(context(), CHANNEL)
                .setSmallIcon(icon != 0 ? icon : android.R.drawable.stat_notify_sync)
                .setContentTitle("Herogramm работает в фоне")
                .setOngoing(true)
                .setContentIntent(android.app.PendingIntent.getActivity(context(), 0,
                        context().getPackageManager().getLaunchIntentForPackage(context().getPackageName()),
                        android.app.PendingIntent.FLAG_IMMUTABLE))
                .build();
    }

    private void start() {
        try {
            manager().notify(ID, notification());
            context().startService(new Intent(context(), NotificationsService.class));
        } catch (Throwable t) {
            // Из фона Android не даёт запускать службы
            Main.log("background start", t);
        }
    }

    private void halt() {
        manager().cancel(ID);
        if (foreground) context().stopService(new Intent(context(), NotificationsService.class));
        foreground = false;
        ApplicationLoader.startPushService();
    }

    @Override
    public void settings(Ui ui) {
        ui.header("Фоновый режим");
        ui.row("Работать в фоне", Prefs.get(ON) ? "вкл" : "выкл", () -> {
            Prefs.set(ON, !Prefs.get(ON));
            if (Prefs.get(ON)) start();
            else halt();
            ui.refresh();
        });
        ui.row("Тип", foreground ? "служба" : "уведомление", ui::refresh);
        ui.row("Отключить экономию батареи", "", () -> ui.context()
                .startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)));
    }

    @Override
    public void stop() {
        if (Prefs.get(ON)) halt();
    }
}
