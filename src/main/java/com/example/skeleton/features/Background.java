package com.example.skeleton.features;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;

import com.example.skeleton.Feature;
import com.example.skeleton.Main;
import com.example.skeleton.Prefs;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.ui.LaunchActivity;

import java.lang.reflect.Method;
import java.util.List;

/** Держит клиент в памяти службой переднего плана, чтобы он видел удаления и правки. */
public final class Background implements Feature {
    private static final String ON = "background_work";
    private static final String CHANNEL = "herogramm_background";
    private static final String MARK = "herogramm";
    private static final int ID = 0x4845524F;
    // dataSync, remoteMessaging, specialUse: не требуют отдельных разрешений пользователя
    private static final int[] TYPES = {1 << 30, 1 << 9, 1};
    private static final String[] SERVICES = {
            "org.telegram.messenger.NotificationsService",
            "org.telegram.messenger.ImportingService",
            "org.telegram.messenger.FilesMigrationService",
            "org.telegram.messenger.VideoEncodingService",
            "org.telegram.ui.Stories.recorder.StoryUploadingService"};

    private Class<?> service;
    private int type;
    private Service running;
    private String status = "не запущена";

    @Override
    public void register() {
        Prefs.register(ON);
    }

    private static Context context() {
        return ApplicationLoader.applicationContext;
    }

    /** Служба из манифеста клиента, которой Android разрешит работать на переднем плане. */
    private void pick() throws Exception {
        for (String name : SERVICES) {
            try {
                int declared = 0;
                if (Build.VERSION.SDK_INT >= 34) {
                    declared = context().getPackageManager()
                            .getServiceInfo(new ComponentName(context(), name), 0)
                            .getForegroundServiceType();
                    int usable = 0;
                    for (int candidate : TYPES) {
                        if ((declared & candidate) != 0) {
                            usable = candidate;
                            break;
                        }
                    }
                    if (usable == 0) continue;
                    declared = usable;
                }
                service = Class.forName(name, false, context().getClassLoader());
                service.getDeclaredMethod("onStartCommand", Intent.class, int.class, int.class);
                type = declared;
                return;
            } catch (PackageManager.NameNotFoundException | ReflectiveOperationException e) {
                service = null;
            }
        }
        status = "нет подходящей службы в клиенте";
    }

    @Override
    public void install(List<XC_MethodHook.Unhook> hooks) throws Exception {
        pick();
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
        if (service == null) return;
        hooks.add(XposedBridge.hookMethod(service.getDeclaredMethod(
                "onStartCommand", Intent.class, int.class, int.class), new XC_MethodHook() {
            @Override
            public void beforeHookedMethod(MethodHookParam param) {
                Intent intent = (Intent) param.args[0];
                // null приходит, когда система перезапускает службу сама
                if (!Prefs.get(ON) || (intent != null && !intent.hasExtra(MARK))) return;
                promote((Service) param.thisObject);
                param.setResult(Service.START_STICKY);
            }
        }));
        // Android 15 ограничивает dataSync 6 часами в сутки: по сигналу надо остановиться
        XC_MethodHook timeout = new XC_MethodHook() {
            @Override
            public void beforeHookedMethod(MethodHookParam param) {
                if (param.thisObject != running) return;
                running.stopForeground(true);
                running.stopSelf();
                running = null;
                status = "остановлена системой по лимиту времени";
            }
        };
        for (Method method : Service.class.getDeclaredMethods()) {
            if (method.getName().equals("onTimeout")) hooks.add(XposedBridge.hookMethod(method, timeout));
        }
        hooks.add(XposedBridge.hookMethod(LaunchActivity.class.getDeclaredMethod("onResume"),
                new XC_MethodHook() {
                    @Override
                    public void afterHookedMethod(MethodHookParam param) {
                        if (Prefs.get(ON) && running == null) start();
                    }
                }));
        if (Prefs.get(ON)) start();
    }

    private void promote(Service target) {
        try {
            if (Build.VERSION.SDK_INT >= 34) target.startForeground(ID, notification(), type);
            else target.startForeground(ID, notification());
            running = target;
            status = "работает";
        } catch (Throwable t) {
            Main.log("background service", t);
            status = "отклонена: " + t.getClass().getSimpleName();
            target.stopSelf();
        }
    }

    private static Notification notification() {
        NotificationManager manager =
                (NotificationManager) context().getSystemService(Context.NOTIFICATION_SERVICE);
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, "Работа в фоне", NotificationManager.IMPORTANCE_LOW));
        int icon = context().getResources()
                .getIdentifier("notification", "drawable", context().getPackageName());
        return new Notification.Builder(context(), CHANNEL)
                .setSmallIcon(icon != 0 ? icon : android.R.drawable.stat_notify_sync)
                .setContentTitle("Herogramm работает в фоне")
                .setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(context(), 0,
                        context().getPackageManager().getLaunchIntentForPackage(context().getPackageName()),
                        PendingIntent.FLAG_IMMUTABLE))
                .build();
    }

    private void start() {
        if (service == null) return;
        try {
            context().startService(new Intent(context(), service).putExtra(MARK, true));
        } catch (Throwable t) {
            // Из фона Android не даёт запускать службы
            Main.log("background start", t);
        }
    }

    private void halt() {
        if (running == null) return;
        running.stopForeground(true);
        running.stopSelf();
        running = null;
        status = "не запущена";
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
        ui.row("Служба", status, ui::refresh);
        ui.row("Отключить экономию батареи", "", () -> ui.context()
                .startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)));
    }

    @Override
    public void stop() {
        halt();
    }
}
