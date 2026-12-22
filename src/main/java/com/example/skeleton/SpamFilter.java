package com.example.skeleton;

import org.telegram.messenger.MessageObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** Скрывает спам только на этом устройстве. На сервере ничего не удаляется. */
public final class SpamFilter {
    private static final int MIN_DUPLICATE_LENGTH = 15;
    private static final int LIMIT = 3000;

    // "чат|текст" -> id сообщения, которое остаётся видимым
    private static final Map<String, Integer> SEEN = new LinkedHashMap<String, Integer>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
            return size() > LIMIT;
        }
    };

    private SpamFilter() {
    }

    static synchronized void reset() {
        SEEN.clear();
    }

    static synchronized ArrayList<MessageObject> filter(ArrayList<MessageObject> messages) {
        boolean duplicates = Prefs.get(Prefs.DUPLICATES);
        boolean keywords = Prefs.get(Prefs.KEYWORDS_ON);
        if (!duplicates && !keywords) return messages;

        String[] words = keywords ? Prefs.keywords().toLowerCase().split("[\\n,]") : new String[0];
        ArrayList<MessageObject> result = new ArrayList<>(messages.size());
        for (MessageObject message : messages) {
            if (!isSpam(message, duplicates, words)) result.add(message);
        }
        return result;
    }

    private static boolean isSpam(MessageObject message, boolean duplicates, String[] words) {
        if (message == null || message.isOut() || message.messageOwner == null) return false;
        String text = message.messageOwner.message;
        if (text == null) return false;
        text = text.trim().toLowerCase().replaceAll("\\s+", " ");

        for (String word : words) {
            String clean = word.trim();
            if (!clean.isEmpty() && text.contains(clean)) return true;
        }
        // Повторы ищем только в группах и каналах
        long dialog = message.getDialogId();
        if (!duplicates || dialog >= 0 || text.length() < MIN_DUPLICATE_LENGTH) return false;
        String key = dialog + "|" + text;
        Integer first = SEEN.get(key);
        if (first == null) {
            SEEN.put(key, message.getId());
            return false;
        }
        return first != message.getId();
    }
}
