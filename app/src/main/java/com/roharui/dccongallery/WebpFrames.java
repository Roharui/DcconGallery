package com.roharui.dccongallery;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

final class WebpFrames {
    private record Frame(int offset, int size, int x, int y, int width, int height,
                         boolean dispose, boolean replace) {
        Rect bounds() { return new Rect(x, y, x + width, y + height); }
    }

    final int width;
    final int height;
    final int[] ends;
    private int playCount;
    private final byte[] data;
    private final List<Frame> frames = new ArrayList<>();
    private int current = -1;

    static WebpFrames open(File file, int maxDuration) throws IOException {
        if (!file.getName().endsWith(".webp")) return null;
        byte[] data = Files.readAllBytes(file.toPath());
        if (data.length < 12 || !tag(data, 0, "RIFF") || !tag(data, 8, "WEBP")) throw invalid();
        if (data.length < 30 || !tag(data, 12, "VP8X") || (data[20] & 2) == 0) return null;
        return new WebpFrames(data, maxDuration);
    }

    private WebpFrames(byte[] data, int maxDuration) throws IOException {
        this.data = data;
        width = little(24, 3) + 1;
        height = little(27, 3) + 1;
        if ((long) width * height > 4_194_304) throw invalid();
        List<Integer> boundaries = new ArrayList<>();
        int elapsed = 0;
        for (int offset = 12; offset <= data.length - 8 && elapsed < maxDuration;) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("WebP 읽기가 중단되었습니다.");
            int size = little(offset + 4, 4);
            long next = offset + 8L + size + (size & 1);
            if (size < 0 || next > data.length) throw invalid();
            if (tag(data, offset, "ANIM")) {
                if (size < 6) throw invalid();
                playCount = little(offset + 12, 2);
            } else if (tag(data, offset, "ANMF")) {
                if (size < 24) throw invalid();
                int x = little(offset + 8, 3) * 2;
                int y = little(offset + 11, 3) * 2;
                int w = little(offset + 14, 3) + 1;
                int h = little(offset + 17, 3) + 1;
                if (x + w > width || y + h > height) throw invalid();
                int flags = data[offset + 23];
                frames.add(new Frame(offset + 24, size - 16, x, y, w, h,
                        (flags & 1) != 0, (flags & 2) != 0));
                int duration = Math.max(1, little(offset + 20, 3));
                if (elapsed > Integer.MAX_VALUE - duration) throw invalid();
                elapsed += duration;
                boundaries.add(elapsed);
            }
            offset = (int) next;
        }
        if (frames.isEmpty()) throw invalid();
        ends = boundaries.stream().mapToInt(Integer::intValue).toArray();
    }

    int playCount() { return playCount; }

    void render(int index, Bitmap bitmap) throws IOException {
        Canvas canvas = new Canvas(bitmap);
        if (index < current || current == -1) {
            canvas.drawColor(0, PorterDuff.Mode.CLEAR);
            current = -1;
        }
        while (current < index) {
            if (current >= 0 && frames.get(current).dispose()) clear(canvas, frames.get(current).bounds());
            Frame frame = frames.get(++current);
            Rect bounds = frame.bounds();
            if (frame.replace()) clear(canvas, bounds);
            Bitmap decoded = decode(frame);
            try {
                canvas.drawBitmap(decoded, null, bounds, null);
            } finally {
                decoded.recycle();
            }
        }
    }

    private static void clear(Canvas canvas, Rect area) {
        canvas.save();
        canvas.clipRect(area);
        canvas.drawColor(0, PorterDuff.Mode.CLEAR);
        canvas.restore();
    }

    private Bitmap decode(Frame frame) throws IOException {
        boolean alpha = tag(data, frame.offset(), "ALPH");
        ByteBuffer webp = ByteBuffer.allocate((alpha ? 30 : 12) + frame.size()).order(ByteOrder.LITTLE_ENDIAN);
        webp.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(webp.capacity() - 8);
        webp.put("WEBP".getBytes(StandardCharsets.US_ASCII));
        if (alpha) {
            webp.put("VP8X".getBytes(StandardCharsets.US_ASCII)).putInt(10).putInt(0x10);
            putDimension(webp, frame.width());
            putDimension(webp, frame.height());
        }
        webp.put(data, frame.offset(), frame.size());
        Bitmap bitmap = BitmapFactory.decodeByteArray(webp.array(), 0, webp.capacity());
        if (bitmap == null) throw invalid();
        return bitmap;
    }

    private static void putDimension(ByteBuffer buffer, int dimension) {
        int value = dimension - 1;
        buffer.putShort((short) value).put((byte) (value >>> 16));
    }

    private int little(int offset, int count) {
        int value = 0;
        for (int i = 0; i < count; i++) value |= (data[offset + i] & 255) << (8 * i);
        return value;
    }

    private static boolean tag(byte[] data, int offset, String tag) {
        for (int i = 0; i < tag.length(); i++) {
            if (data[offset + i] != tag.charAt(i)) return false;
        }
        return true;
    }

    private static IOException invalid() { return new IOException("WebP 애니메이션을 읽을 수 없습니다."); }
}
