package com.roharui.kakaoemoji;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.RandomAccessFile;
import android.os.Build;
import java.io.IOException;
import java.util.Arrays;

final class GifPair {
    private static final int MAX_LOOP = 3000;
    private static final int MAX_SIDE = 384;

    static void write(File left, boolean leftGif, File right, boolean rightGif, File output) throws IOException {
        try (FrameSource first = new FrameSource(left, leftGif);
             FrameSource second = new FrameSource(right, rightGif);
             RandomAccessFile stream = new RandomAccessFile(output, "rw")) {
            int width = first.width + second.width;
            int height = Math.max(first.height, second.height);
            Bitmap frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            try {
                Canvas canvas = new Canvas(frame);
                ByteArrayOutputStream encoded = new ByteArrayOutputStream();
                WebpAnimation writer = new WebpAnimation(stream, width, height);
                Bitmap.CompressFormat format = Build.VERSION.SDK_INT >= 30
                        ? Bitmap.CompressFormat.WEBP_LOSSLESS : Bitmap.CompressFormat.WEBP;
                int quality = Build.VERSION.SDK_INT >= 30 ? 35 : 100;
                int end = loopLength(first.period(), second.period());
                for (int time = 0; time < end;) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("WebP 합성이 중단되었습니다.");
                    int next = nextOutputTime(time, Math.min(first.nextFrame(time), second.nextFrame(time)), end);
                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
                    first.draw(canvas, 0, (height - first.height) / 2, time);
                    second.draw(canvas, first.width, (height - second.height) / 2, time);
                    encoded.reset();
                    if (!frame.compress(format, quality, encoded)) {
                        throw new IOException("WebP 프레임을 만들 수 없습니다.");
                    }
                    writer.frame(encoded.toByteArray(), (next - time) * 10);
                    time = next;
                }
                writer.finish();
            } finally {
                frame.recycle();
            }
        }
    }

    static int loopLength(int a, int b) {
        return Math.max(2, Math.min(MAX_LOOP, Math.max(a, b)));
    }

    static int nextOutputTime(int time, int boundary, int end) {
        int next = Math.min(end, Math.max(time + 2, boundary));
        // Keep the loop duration exact without leaving a one-tick tail.
        return end - next < 2 ? end : next;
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

    private static final class FrameSource implements AutoCloseable {
        private final GifFrames gif;
        private final Bitmap decoded;
        private int decodedIndex = -1;
        private final Bitmap still;
        private final int[] ends;
        private final int width;
        private final int height;

        FrameSource(File file, boolean gif) throws IOException {
            this.gif = gif ? new GifFrames(file, MAX_LOOP) : null;
            ends = gif ? this.gif.ends : new int[0];
            still = gif ? null : ClipboardPhotos.decode(file);
            int w = gif ? this.gif.width : still.getWidth();
            int h = gif ? this.gif.height : still.getHeight();
            decoded = gif ? Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) : null;
            float scale = Math.min(1f, (float) MAX_SIDE / Math.max(w, h));
            width = Math.max(1, Math.round(w * scale));
            height = Math.max(1, Math.round(h * scale));
        }

        int period() { return ends.length == 0 ? 0 : ends[ends.length - 1]; }

        int nextFrame(int time) {
            return GifPair.nextFrame(ends, time);
        }

        void draw(Canvas canvas, int x, int y, int time) throws IOException {
            Bitmap image = still;
            if (gif != null) {
                int index = frameAt(ends, time);
                if (index != decodedIndex) {
                    decoded.setPixels(gif.pixels(index), 0, gif.width, 0, 0, gif.width, gif.height);
                    decodedIndex = index;
                }
                image = decoded;
            }
            canvas.drawBitmap(image, null, new Rect(x, y, x + width, y + height),
                    new Paint(Paint.FILTER_BITMAP_FLAG));
        }

        @Override public void close() {
            if (still != null) still.recycle();
            if (decoded != null) decoded.recycle();
        }
    }
}
