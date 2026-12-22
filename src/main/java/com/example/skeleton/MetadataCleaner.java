package com.example.skeleton;

import android.media.ExifInterface;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;

/** Пишет копию файла без метаданных. Качество не меняется. */
final class MetadataCleaner {
    private MetadataCleaner() {
    }

    static boolean supports(String name) {
        String n = name.toLowerCase();
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
                || n.endsWith(".mp4") || n.endsWith(".mov") || n.endsWith(".m4v");
    }

    static void clean(File source, File target) throws IOException {
        String n = target.getName().toLowerCase();
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) {
            jpeg(source, target);
        } else if (n.endsWith(".png")) {
            png(source, target);
        } else {
            video(source, target);
        }
    }

    private static DataInputStream open(File file) throws IOException {
        return new DataInputStream(new BufferedInputStream(new FileInputStream(file)));
    }

    private static void jpeg(File source, File target) throws IOException {
        int orientation = new ExifInterface(source.getAbsolutePath())
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        try (DataInputStream in = open(source);
             OutputStream out = new BufferedOutputStream(new FileOutputStream(target))) {
            if (in.readUnsignedShort() != 0xFFD8) throw new IOException("это не JPEG");
            out.write(0xFF);
            out.write(0xD8);
            while (true) {
                if (in.readUnsignedByte() != 0xFF) throw new IOException("повреждённый JPEG");
                int marker = in.readUnsignedByte();
                while (marker == 0xFF) marker = in.readUnsignedByte();
                if (marker == 0xDA) {
                    // Дальше только изображение. Всё после конца картинки отбрасываем
                    out.write(0xFF);
                    out.write(marker);
                    int previous = 0;
                    int current;
                    while ((current = in.read()) != -1) {
                        out.write(current);
                        if (previous == 0xFF && current == 0xD9) break;
                        previous = current;
                    }
                    break;
                }
                int length = in.readUnsignedShort();
                byte[] data = new byte[length - 2];
                in.readFully(data);
                // APP1..APP15 и комментарии; APP2 (цвет) и APP14 (Adobe) нужны картинке
                boolean drop = marker == 0xFE || (marker >= 0xE1 && marker <= 0xEF
                        && marker != 0xE2 && marker != 0xEE);
                if (marker == 0xE2) drop = !new String(data, "ISO-8859-1").startsWith("ICC_PROFILE");
                if (drop) continue;
                out.write(0xFF);
                out.write(marker);
                out.write(length >> 8);
                out.write(length & 0xFF);
                out.write(data);
            }
        }
        if (orientation != ExifInterface.ORIENTATION_NORMAL
                && orientation != ExifInterface.ORIENTATION_UNDEFINED) {
            ExifInterface exif = new ExifInterface(target.getAbsolutePath());
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(orientation));
            exif.saveAttributes();
        }
    }

    private static void png(File source, File target) throws IOException {
        try (DataInputStream in = open(source);
             OutputStream out = new BufferedOutputStream(new FileOutputStream(target))) {
            byte[] signature = new byte[8];
            in.readFully(signature);
            if (signature[1] != 'P' || signature[2] != 'N' || signature[3] != 'G') {
                throw new IOException("это не PNG");
            }
            out.write(signature);
            while (true) {
                byte[] header = new byte[8];
                in.readFully(header);
                int length = ByteBuffer.wrap(header).getInt();
                if (length < 0 || length > source.length()) throw new IOException("повреждённый PNG");
                String type = new String(header, 4, 4, "ISO-8859-1");
                byte[] data = new byte[length + 4];
                in.readFully(data);
                if (!type.equals("tEXt") && !type.equals("zTXt") && !type.equals("iTXt")
                        && !type.equals("eXIf") && !type.equals("tIME")) {
                    out.write(header);
                    out.write(data);
                }
                if (type.equals("IEND")) break;
            }
        } catch (EOFException e) {
            throw new IOException("повреждённый PNG");
        }
    }

    /** Перепаковывает только видео и звук, без перекодирования. */
    private static void video(File source, File target) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        MediaMuxer muxer = null;
        try {
            extractor.setDataSource(source.getAbsolutePath());
            muxer = new MediaMuxer(target.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int[] tracks = new int[extractor.getTrackCount()];
            int size = 4 * 1024 * 1024;
            for (int i = 0; i < tracks.length; i++) {
                tracks[i] = -1;
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null || !(mime.startsWith("video/") || mime.startsWith("audio/"))) continue;
                tracks[i] = muxer.addTrack(format);
                extractor.selectTrack(i);
                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    size = Math.max(size, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
                }
            }
            retriever.setDataSource(source.getAbsolutePath());
            String rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            if (rotation != null) muxer.setOrientationHint(Integer.parseInt(rotation));

            muxer.start();
            ByteBuffer buffer = ByteBuffer.allocate(size);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                int length = extractor.readSampleData(buffer, 0);
                if (length < 0) break;
                int flags = (extractor.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                info.set(0, length, extractor.getSampleTime(), flags);
                muxer.writeSampleData(tracks[extractor.getSampleTrackIndex()], buffer, info);
                extractor.advance();
            }
            muxer.stop();
        } catch (RuntimeException e) {
            throw new IOException("этот формат видео не поддерживается", e);
        } finally {
            extractor.release();
            try {
                retriever.release();
                if (muxer != null) muxer.release();
            } catch (Exception e) {
                Main.log("release", e);
            }
        }
    }
}
