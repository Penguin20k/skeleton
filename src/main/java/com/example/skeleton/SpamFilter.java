package com.example.skeleton;

import org.telegram.messenger.MessageObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Скрывает спам только на этом устройстве. На сервере ничего не удаляется. */
public final class SpamFilter {
    private static final int MIN_DUPLICATE_LENGTH = 15;
    private static final int LIMIT = 3000;

    // "чат|текст" -> id первых сообщений, которые остаются видимыми
    private static final Map<String, Set<Integer>> SEEN = new LinkedHashMap<String, Set<Integer>>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Set<Integer>> eldest) {
            return size() > LIMIT;
        }
    };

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

        String[] words = keywords ? Prefs.keywords().toLowerCase().split("[\\n,]") : new String[0];
        ArrayList<MessageObject> result = new ArrayList<>(messages.size());
        for (MessageObject message : messages) {
            if (!isSpam(message, duplicates, words)) {
                result.add(message);
            } else if (Prefs.get(Prefs.FILTER_MARK)) {
                MARKED.add(message.getDialogId() + ":" + message.getId());
                result.add(message);
            }
        }
        return result;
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
        if (text == null) return false;
        text = text.trim().toLowerCase().replaceAll("\\s+", " ");
        if (Prefs.get(Prefs.LINKS)
                && (text.contains("http://") || text.contains("https://") || text.contains("t.me/"))) {
            return true;
        }
        for (String word : words) {
            String clean = word.trim();
            if (!clean.isEmpty() && text.contains(clean)) return true;
        }
        int minimum = Prefs.get(Prefs.LONG_DUPLICATES) ? 60 : MIN_DUPLICATE_LENGTH;
        if (!duplicates || text.length() < minimum) return false;
        String key = dialog + "|" + text;
        Set<Integer> visible = SEEN.get(key);
        if (visible == null) SEEN.put(key, visible = new HashSet<>());
        if (visible.contains(message.getId())) return false;
        if (visible.size() >= Math.max(1, Prefs.number(Prefs.REPEAT_AFTER))) return true;
        visible.add(message.getId());
        return false;
    }
}
