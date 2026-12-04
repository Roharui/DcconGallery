package com.roharui.dccongallery;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Point;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.RandomAccessFile;
import android.os.Build;
import java.io.IOException;
import java.util.Arrays;

final class AnimatedImages {
    private static final int MAX_LOOP = 30_000;
    private static final int MAX_SIDE = 384;

    static void write(Source first, Source second, int size, File output) throws IOException {
        try (RandomAccessFile stream = new RandomAccessFile(output, "rw")) {
            Point a = first.dimensions(size);
            Point b = second == null ? new Point() : second.dimensions(size);
            int width = a.x + b.x;
            int height = Math.max(a.y, b.y);
            Bitmap frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            try {
                Canvas canvas = new Canvas(frame);
                Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
                ByteArrayOutputStream encoded = new ByteArrayOutputStream();
                WebpAnimation writer = new WebpAnimation(stream, width, height,
                        second == null ? first.playCount() : 0);
                Bitmap.CompressFormat format = Build.VERSION.SDK_INT >= 30
                        ? Bitmap.CompressFormat.WEBP_LOSSLESS : Bitmap.CompressFormat.WEBP;
                int quality = Build.VERSION.SDK_INT >= 30 ? 35 : 100;
                int end = second == null ? first.period() : loopLength(first.period(), second.period());
                for (int time = 0; time < end;) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("WebP 합성이 중단되었습니다.");
                    int boundary = first.nextFrame(time);
                    if (second != null) boundary = Math.min(boundary, second.nextFrame(time));
                    int next = second == null ? Math.min(boundary, end) : nextOutputTime(time, boundary, end);
                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
                    ClipboardPhotos.draw(canvas, first.frame(time), 0, (height - a.y) / 2, a, paint);
                    if (second != null) {
                        ClipboardPhotos.draw(canvas, second.frame(time), a.x, (height - b.y) / 2, b, paint);
                    }
                    encoded.reset();
                    if (!frame.compress(format, quality, encoded)) {
                        throw new IOException("WebP 프레임을 만들 수 없습니다.");
                    }
                    writer.frame(encoded.toByteArray(), next - time);
                    time = next;
                }
                writer.finish();
            } finally {
                frame.recycle();
            }
        }
    }

    static int loopLength(int a, int b) {
        return Math.max(20, Math.min(MAX_LOOP, Math.max(a, b)));
    }

    static int nextOutputTime(int time, int boundary, int end) {
        int next = Math.min(end, Math.max(time + 20, boundary));
        // Keep the loop duration exact without leaving a sub-20ms tail.
        return end - next < 20 ? end : next;
    }

    static int frameAt(int[] ends, int time) {
        int index = Arrays.binarySearch(ends, Math.min(time, ends[ends.length - 1] - 1));
        return index < 0 ? -index - 1 : index + 1;
    }

    static int nextFrame(int[] ends, int time) {
        if (ends.length == 0) return Integer.MAX_VALUE;
        int index = frameAt(ends, time);
        return index == ends.length - 1 ? Integer.MAX_VALUE : ends[index];
    }

    static final class Source implements AutoCloseable {
        private final File file;
        private final GifFrames gif;
        private final WebpFrames webp;
        private Bitmap decoded;
        private int decodedIndex = -1;
        private final int[] ends;

        Source(File file, boolean pair) throws IOException {
            this.file = file;
            int maxDuration = pair ? MAX_LOOP : Integer.MAX_VALUE;
            gif = file.getName().endsWith(".gif") ? new GifFrames(file, maxDuration / 10) : null;
            webp = WebpFrames.open(file, maxDuration);
            if (gif != null) ends = Arrays.stream(gif.ends).map(end -> end * 10).toArray();
            else ends = webp != null ? webp.ends : new int[0];
        }

        boolean animated() { return ends.length != 0; }
        int playCount() { return gif != null ? gif.playCount : webp != null ? webp.playCount() : 0; }

        Point dimensions(int size) throws IOException {
            if (decoded == null) {
                if (gif != null) decoded = Bitmap.createBitmap(gif.width, gif.height, Bitmap.Config.ARGB_8888);
                else if (webp != null) decoded = Bitmap.createBitmap(webp.width, webp.height, Bitmap.Config.ARGB_8888);
                else decoded = ClipboardPhotos.decode(file);
            }
            int side = Math.max(decoded.getWidth(), decoded.getHeight());
            return ClipboardPhotos.dimensions(decoded.getWidth(), decoded.getHeight(),
                    size == 0 ? Math.min(side, MAX_SIDE) : size);
        }

        int period() { return ends.length == 0 ? 0 : ends[ends.length - 1]; }

        int nextFrame(int time) {
            return AnimatedImages.nextFrame(ends, time);
        }

        Bitmap frame(int time) throws IOException {
            if (animated()) {
                int index = frameAt(ends, time);
                if (index != decodedIndex) {
                    if (gif != null) {
                        decoded.setPixels(gif.pixels(index), 0, gif.width, 0, 0, gif.width, gif.height);
                    } else {
                        webp.render(index, decoded);
                    }
                    decodedIndex = index;
                }
            }
            return decoded;
        }

        @Override public void close() {
            if (decoded != null) decoded.recycle();
        }
    }
}
