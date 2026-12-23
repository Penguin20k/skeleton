package com.example.skeleton;

import de.robv.android.xposed.XC_MethodHook;

import java.util.ArrayList;
import java.util.List;

public final class Features {
    // Отсутствующий класс пропускается, поэтому модули ставятся и откатываются независимо
    private static final String[] NAMES = {"Ghost", "Premium", "Notes", "Keeper", "Archive", "HideRegDate", "Background"};
    private static final List<Feature> LOADED = new ArrayList<>();

    private Features() {
    }

    static void start(List<XC_MethodHook.Unhook> hooks) {
        for (String name : NAMES) {
            try {
                Feature feature = (Feature) Class
                        .forName("com.example.skeleton.features." + name)
                        .getDeclaredConstructor().newInstance();
                feature.register();
                LOADED.add(feature);
                feature.install(hooks);
            } catch (ClassNotFoundException ignored) {
                // модуль не входит в эту сборку
            } catch (Throwable t) {
                Main.log("feature " + name, t);
            }
        }
    }

    static void stop() {
        for (Feature feature : LOADED) {
            try {
                feature.stop();
            } catch (Throwable t) {
                Main.log("stop", t);
            }
        }
        LOADED.clear();
    }

    public static void settings(Feature.Ui ui, boolean experimental) {
        for (Feature feature : LOADED) {
            if (feature.experimental() == experimental) feature.settings(ui);
        }
    }
}
