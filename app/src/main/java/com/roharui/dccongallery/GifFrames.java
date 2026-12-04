package com.roharui.dccongallery;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class GifFrames {
    private record Frame(int x, int y, int width, int height, boolean interlaced, int[] palette,
                         int transparent, int disposal, int delay, int codeSize, byte[] data) {}

    final int width;
    final int height;
    final int[] ends;
    int playCount = 1;
    private final int background;
    private final List<Frame> frames = new ArrayList<>();
    private final int[] pixels;
    private int[] previousPixels;
    private int current = -1;

    GifFrames(File file, int maxDuration) throws IOException {
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            byte[] header = new byte[6];
            input.readFully(header);
            String signature = new String(header, java.nio.charset.StandardCharsets.US_ASCII);
            if (!signature.equals("GIF89a") && !signature.equals("GIF87a")) throw invalid();
            width = word(input);
            height = word(input);
            if (width <= 0 || height <= 0 || (long) width * height > 4_194_304) throw invalid();
            int flags = input.readUnsignedByte();
            int backgroundIndex = input.readUnsignedByte();
            input.readUnsignedByte();
            int[] global = palette(input, flags);
            background = global != null && backgroundIndex < global.length ? global[backgroundIndex] : 0;
            int transparent = -1;
            int disposal = 0;
            int delay = 10;
            int elapsed = 0;
            while (elapsed < maxDuration) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("GIF 읽기가 중단되었습니다.");
                int marker = input.readUnsignedByte();
                if (marker == 0x3b) break;
                if (marker == 0x21) {
                    int label = input.readUnsignedByte();
                    if (label == 0xf9) {
                        if (input.readUnsignedByte() != 4) throw invalid();
                        int control = input.readUnsignedByte();
                        disposal = (control >> 2) & 7;
                        int value = word(input);
                        delay = value < 2 ? 10 : value;
                        int index = input.readUnsignedByte();
                        transparent = (control & 1) != 0 ? index : -1;
                        if (input.readUnsignedByte() != 0) throw invalid();
                    } else if (label == 0xff) {
                        byte[] application = blocks(input);
                        if (application.length >= 14 && application[11] == 1) {
                            String identifier = new String(application, 0, 11,
                                    java.nio.charset.StandardCharsets.US_ASCII);
                            if (identifier.equals("NETSCAPE2.0") || identifier.equals("ANIMEXTS1.0")) {
                                int repeats = (application[12] & 255) | ((application[13] & 255) << 8);
                                playCount = repeats == 0 ? 0 : Math.min(65535, repeats + 1);
                            }
                        }
                    } else {
                        skipBlocks(input);
                    }
                    continue;
                }
                if (marker != 0x2c) throw invalid();
                int x = word(input);
                int y = word(input);
                int w = word(input);
                int h = word(input);
                if (w <= 0 || h <= 0 || (long) w * h > 4_194_304) throw invalid();
                int imageFlags = input.readUnsignedByte();
                int[] local = palette(input, imageFlags);
                int[] colors = local == null ? global : local;
                if (colors == null) throw invalid();
                int codeSize = input.readUnsignedByte();
                if (codeSize < 2 || codeSize > 8) throw invalid();
                frames.add(new Frame(x, y, w, h, (imageFlags & 64) != 0, colors,
                        transparent, disposal, delay, codeSize, blocks(input)));
                if (elapsed > Integer.MAX_VALUE / 10 - delay) throw invalid();
                elapsed += delay;
                transparent = -1;
                disposal = 0;
                delay = 10;
            }
        }
        if (frames.isEmpty()) throw invalid();
        pixels = new int[width * height];
        ends = new int[frames.size()];
        int elapsed = 0;
        for (int index = 0; index < ends.length; index++) {
            elapsed += frames.get(index).delay();
            ends[index] = elapsed;
        }
    }

    int[] pixels(int index) throws IOException {
        if (index < current || current == -1) {
            Arrays.fill(pixels, frames.get(0).transparent() >= 0 ? 0 : background);
            previousPixels = null;
            current = -1;
        }
        while (current < index) {
            if (current >= 0) dispose(frames.get(current));
            Frame frame = frames.get(++current);
            if (frame.disposal() == 3) previousPixels = pixels.clone();
            byte[] raster = decode(frame);
            int sourceRow = 0;
            if (frame.interlaced()) {
                int[] starts = {0, 4, 2, 1};
                int[] steps = {8, 8, 4, 2};
                for (int pass = 0; pass < 4; pass++) {
                    for (int row = starts[pass]; row < frame.height(); row += steps[pass]) {
                        paintRow(frame, raster, sourceRow++, row);
                    }
                }
            } else {
                for (int row = 0; row < frame.height(); row++) paintRow(frame, raster, row, row);
            }
        }
        return pixels;
    }

    private void dispose(Frame frame) {
        if (frame.disposal() == 3 && previousPixels != null) {
            System.arraycopy(previousPixels, 0, pixels, 0, pixels.length);
            previousPixels = null;
        } else if (frame.disposal() == 2 && frame.x() < width) {
            int color = frame.transparent() >= 0 ? 0 : background;
            for (int y = frame.y(); y < Math.min(height, frame.y() + frame.height()); y++) {
                Arrays.fill(pixels, y * width + frame.x(), y * width + Math.min(width, frame.x() + frame.width()), color);
            }
        }
    }

    private void paintRow(Frame frame, byte[] raster, int from, int row) throws IOException {
        int y = frame.y() + row;
        if (y >= height) return;
        int w = Math.min(frame.width(), width - frame.x());
        for (int x = 0; x < w; x++) {
            int index = raster[from * frame.width() + x] & 255;
            if (index == frame.transparent()) continue;
            if (index >= frame.palette().length) throw invalid();
            pixels[y * width + frame.x() + x] = frame.palette()[index];
        }
    }

    private static byte[] decode(Frame frame) throws IOException {
        byte[] result = new byte[frame.width() * frame.height()];
        int clear = 1 << frame.codeSize();
        int end = clear + 1;
        int next = end + 1;
        int bits = frame.codeSize() + 1;
        int[] prefix = new int[4096];
        byte[] tail = new byte[4096];
        byte[] stack = new byte[4097];
        byte[] data = frame.data();
        int offset = 0;
        int accumulator = 0;
        int available = 0;
        int previous = -1;
        int first = 0;
        int written = 0;
        while (written < result.length) {
            while (available < bits) {
                if (offset == data.length) throw invalid();
                accumulator |= (data[offset++] & 255) << available;
                available += 8;
            }
            int code = accumulator & ((1 << bits) - 1);
            accumulator >>>= bits;
            available -= bits;
            if (code == clear) {
                next = end + 1;
                bits = frame.codeSize() + 1;
                previous = -1;
                continue;
            }
            if (code == end) break;
            int incoming = code;
            int depth = 0;
            if (code == next && previous >= 0) {
                stack[depth++] = (byte) first;
                code = previous;
            } else if (code >= next) {
                throw invalid();
            }
            while (code >= clear) {
                if (code <= end || depth >= 4096) throw invalid();
                stack[depth++] = tail[code];
                code = prefix[code];
            }
            first = code;
            stack[depth++] = (byte) first;
            while (depth > 0 && written < result.length) result[written++] = stack[--depth];
            if (previous >= 0 && next < 4096) {
                prefix[next] = previous;
                tail[next++] = (byte) first;
                if (next == 1 << bits && bits < 12) bits++;
            }
            previous = incoming;
        }
        if (written != result.length) throw invalid();
        return result;
    }

    private static int word(RandomAccessFile input) throws IOException {
        return input.readUnsignedByte() | input.readUnsignedByte() << 8;
    }

    private static int[] palette(RandomAccessFile input, int flags) throws IOException {
        if ((flags & 128) == 0) return null;
        int[] colors = new int[2 << (flags & 7)];
        for (int i = 0; i < colors.length; i++) {
            colors[i] = 0xff000000 | input.readUnsignedByte() << 16
                    | input.readUnsignedByte() << 8 | input.readUnsignedByte();
        }
        return colors;
    }

    private static void skipBlocks(RandomAccessFile input) throws IOException {
        int size;
        while ((size = input.readUnsignedByte()) != 0) input.seek(input.getFilePointer() + size);
    }

    private static byte[] blocks(RandomAccessFile input) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[255];
        int size;
        while ((size = input.readUnsignedByte()) != 0) {
            input.readFully(buffer, 0, size);
            result.write(buffer, 0, size);
        }
        return result.toByteArray();
    }

    private static IOException invalid() { return new IOException("GIF 프레임을 읽을 수 없습니다."); }
}
