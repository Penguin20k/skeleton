package com.example.skeleton;

import org.telegram.messenger.MessageObject;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Скрывает спам только на этом устройстве. На сервере ничего не удаляется. */
public final class SpamFilter {
    private static final int LIMIT = 3000;

    // "чат|текст" -> id первых сообщений, которые остаются видимыми
    private static final Map<String, TreeSet<Integer>> SEEN = new LinkedHashMap<String, TreeSet<Integer>>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, TreeSet<Integer>> eldest) {
            return size() > LIMIT;
        }
    };

    /** Свёрнутые ячейки, чтобы вернуть им видимость при переиспользовании. */
    private static final Set<android.view.View> COLLAPSED =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    static void collapse(org.telegram.ui.Cells.ChatMessageCell cell) throws Exception {
        MessageObject message = cell.getMessageObject();
        if (message != null && hides(message)) {
            Method size = android.view.View.class.getDeclaredMethod(
                    "setMeasuredDimension", int.class, int.class);
            size.setAccessible(true);
            size.invoke(cell, cell.getMeasuredWidth(), 0);
            cell.setVisibility(android.view.View.INVISIBLE);
            COLLAPSED.add(cell);
        } else if (COLLAPSED.remove(cell)) {
            cell.setVisibility(android.view.View.VISIBLE);
        }
    }

    private static final Set<String> MARKED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public static boolean isMarked(MessageObject message) {
        return Prefs.get(Prefs.FILTER_MARK)
                && MARKED.contains(message.getDialogId() + ":" + message.getId());
    }

    private SpamFilter() {
    }

    static synchronized void reset() {
        SEEN.clear();
        MARKED.clear();
    }

    static synchronized ArrayList<MessageObject> filter(ArrayList<MessageObject> messages) {
        boolean duplicates = Prefs.get(Prefs.DUPLICATES);
        boolean keywords = Prefs.get(Prefs.KEYWORDS_ON);
        boolean other = Prefs.get(Prefs.FORWARDS) || Prefs.get(Prefs.LINKS) || Prefs.get(Prefs.BUTTONS)
                || Prefs.get(Prefs.STICKERS) || Prefs.get(Prefs.GIFS);
        if (!duplicates && !keywords && !other) return messages;

        String[] words = words();
        // От старых к новым: видимыми остаются самые ранние копии, в каком бы порядке ни пришли
        ArrayList<MessageObject> ordered = new ArrayList<>(messages);
        ordered.sort(Comparator.comparingInt(m -> m == null ? 0 : m.getId()));
        Set<MessageObject> hidden = new HashSet<>();
        for (MessageObject message : ordered) {
            if (hides(message, duplicates, words)) hidden.add(message);
        }
        if (hidden.isEmpty()) return messages;
        ArrayList<MessageObject> result = new ArrayList<>(messages);
        result.removeAll(hidden);
        return result;
    }

    /** Решение для одной ячейки: ловит то, что прошло мимо списка. */
    static synchronized boolean hides(MessageObject message) {
        return hides(message, Prefs.get(Prefs.DUPLICATES), words());
    }

    private static String[] words() {
        return Prefs.get(Prefs.KEYWORDS_ON)
                ? Prefs.keywords().toLowerCase().split("[\\n,]") : new String[0];
    }

    private static boolean hides(MessageObject message, boolean duplicates, String[] words) {
        if (!isSpam(message, duplicates, words)) return false;
        if (!Prefs.get(Prefs.FILTER_MARK)) return true;
        MARKED.add(message.getDialogId() + ":" + message.getId());
        return false;
    }

    private static boolean isSpam(MessageObject message, boolean duplicates, String[] words) {
        if (message == null || message.isOut() || message.messageOwner == null) return false;
        long dialog = message.getDialogId();
        boolean group = dialog < 0;
        // Личные чаты фильтруются только по отдельной настройке
        if (!group && !Prefs.get(Prefs.PRIVATE)) return false;

        if (Prefs.get(Prefs.FORWARDS) && message.messageOwner.fwd_from != null) return true;
        if (Prefs.get(Prefs.BUTTONS) && message.messageOwner.reply_markup != null) return true;
        if (Prefs.get(Prefs.STICKERS) && (message.isSticker() || message.isAnimatedSticker())) return true;
        if (Prefs.get(Prefs.GIFS) && message.isGif()) return true;

        String text = message.messageOwner.message;
        text = text == null ? "" : text.trim().toLowerCase().replaceAll("\\s+", " ");
        if (Prefs.get(Prefs.LINKS)
                && (text.contains("http://") || text.contains("https://") || text.contains("t.me/"))) {
            return true;
        }
        for (String word : words) {
            String clean = word.trim();
            if (!clean.isEmpty() && text.contains(clean)) return true;
        }
        if (!duplicates) return false;
        String key;
        if (message.isSticker() || message.isAnimatedSticker() || message.isGif()) {
            if (message.getDocument() == null) return false;
            key = dialog + "|doc:" + message.getDocument().id;
        } else {
            int minimum = Prefs.get(Prefs.LONG_DUPLICATES) ? 60 : 1;
            if (text.length() < minimum) return false;
            key = dialog + "|" + text;
        }
        TreeSet<Integer> visible = SEEN.get(key);
        if (visible == null) SEEN.put(key, visible = new TreeSet<>());
        visible.add(message.getId());
        if (visible.size() <= Math.max(1, Prefs.number(Prefs.REPEAT_AFTER))) return false;
        visible.pollLast();
        return !visible.contains(message.getId());
    }
}
