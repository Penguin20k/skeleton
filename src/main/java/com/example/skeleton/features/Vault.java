package com.example.skeleton.features;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Папка с квотой. Имя записи начинается со времени создания (для удаления по возрасту),
 * lastModified отмечает последнее обращение (для LRU). Без зависимостей от Android.
 */
final class Vault {
    private final File dir;
    private long total = -1;
    private long swept;

    Vault(File dir) {
        this.dir = dir;
    }

    synchronized void put(String name, byte[] record, InputStream media,
                          long quota, long maxAge, long now) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("нет доступа к " + dir);
        String stem = now + "_" + name;
        long added = write(new File(dir, stem + ".json"),
                new java.io.ByteArrayInputStream(record), quota);
        // Один файл не должен вытеснить весь архив
        if (media != null) added += write(new File(dir, stem + ".bin"), media, quota / 4);
        if (total >= 0) total += added;
        if (total < 0 || total > quota || now - swept > 3_600_000L) trim(quota, maxAge, now);
    }

    /** Возвращает записанный размер; 0, если файл больше предела. */
    private static long write(File target, InputStream in, long limit) throws IOException {
        File temp = new File(target.getPath() + ".tmp");
        long size = 0;
        try (OutputStream out = new FileOutputStream(temp)) {
            byte[] buffer = new byte[32 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                size += read;
                if (size > limit) break;
                out.write(buffer, 0, read);
            }
        } catch (IOException e) {
            temp.delete();
            throw e;
        }
        if (size > limit || !temp.renameTo(target)) {
            temp.delete();
            return 0;
        }
        return size;
    }

    /** maxAge == 0: по возрасту не удаляем. */
    synchronized void trim(long quota, long maxAge, long now) {
        swept = now;
        total = 0;
        File[] files = dir.listFiles();
        if (files == null) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (File file : files) {
            // Писатель один и под тем же замком, значит .tmp остался после сбоя
            if (file.getName().endsWith(".json.tmp") || file.getName().endsWith(".bin.tmp")) {
                file.delete();
                continue;
            }
            long created = created(file);
            if (created < 0) continue;
            if (maxAge > 0 && now - created > maxAge && file.delete()) continue;
            total += file.length();
        }
        if (total <= quota) return;
        // Запас 10%, чтобы не чистить на каждой записи
        long goal = quota - quota / 10;
        for (File file : files) {
            if (total <= goal) break;
            if (created(file) < 0) continue;
            long size = file.length();
            if (file.delete()) total -= size;
        }
    }

    /** Без замка: вызывается из UI и не должен ждать копирования. */
    long size() {
        long sum = 0;
        File[] files = dir.listFiles();
        if (files != null) for (File file : files) if (created(file) >= 0) sum += file.length();
        return sum;
    }

    /** Тексты записей, новые первыми. */
    List<String> records(int limit) {
        List<String> result = new ArrayList<>();
        String[] names = dir.list((folder, name) -> name.endsWith(".json"));
        if (names == null) return result;
        Arrays.sort(names, Collections.reverseOrder());
        for (String name : names) {
            File file = new File(dir, name);
            if (result.size() >= limit) break;
            if (created(file) < 0) continue;
            try {
                result.add(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // запись удалена чисткой
            }
        }
        return result;
    }

    synchronized void clear() {
        File[] files = dir.listFiles();
        if (files != null) for (File file : files) if (created(file) >= 0) file.delete();
        total = 0;
    }

    /** Чужие файлы в папке не трогаем: для них -1. */
    private static long created(File file) {
        if (!file.getName().matches("\\d+_-?\\d+_\\d+_(del|edit)\\.(json|bin)")) return -1;
        return Long.parseLong(file.getName().substring(0, file.getName().indexOf('_')));
    }

    static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
