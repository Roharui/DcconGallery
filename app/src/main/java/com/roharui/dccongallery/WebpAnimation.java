package com.roharui.dccongallery;

import java.io.IOException;
import java.io.RandomAccessFile;

final class WebpAnimation {
    private final RandomAccessFile output;
    private final int width;
    private final int height;
    private boolean alpha;

    WebpAnimation(RandomAccessFile output, int width, int height, int playCount) throws IOException {
        this.output = output;
        this.width = width;
        this.height = height;
        output.setLength(0);
        output.writeBytes("RIFF");
        little(0, 4);
        output.writeBytes("WEBP");
        chunk("VP8X", 10);
        little(0x02, 4);
        little(width - 1, 3);
        little(height - 1, 3);
        chunk("ANIM", 6);
        little(0, 4);
        little(playCount, 2);
    }

    void frame(byte[] data, int durationMs) throws IOException {
        if (!tag(data, 0, "RIFF") || !tag(data, 8, "WEBP")) throw invalid();
        int start = -1;
        int end = -1;
        boolean image = false;
        for (int at = 12; at <= data.length - 8;) {
            long size = 0;
            for (int i = 0; i < 4; i++) size |= (long) (data[at + 4 + i] & 255) << (8 * i);
            long next = at + 8L + size + (size & 1);
            if (next > data.length) throw invalid();
            boolean transparency = tag(data, at, "ALPH");
            boolean lossless = tag(data, at, "VP8L");
            if (transparency || lossless || tag(data, at, "VP8 ")) {
                if (start < 0) start = at;
                if (end >= 0 && end != at) throw invalid();
                end = (int) next;
                alpha |= transparency || (lossless && size >= 5 && (data[at + 12] & 0x10) != 0);
                if (!transparency) {
                    image = true;
                    break;
                }
            }
            at = (int) next;
        }
        if (!image || durationMs < 1 || durationMs > 0xffffff) throw invalid();
        chunk("ANMF", 16 + end - start);
        little(0, 3); // X
        little(0, 3); // Y
        little(width - 1, 3);
        little(height - 1, 3);
        little(durationMs, 3);
        output.write(2); // Each full frame replaces all earlier pixels.
        output.write(data, start, end - start);
    }

    void finish() throws IOException {
        long size = output.length() - 8;
        if (size > 0xffffffffL) throw invalid();
        output.seek(4);
        little(size, 4);
        output.seek(20);
        output.write(alpha ? 0x12 : 0x02);
    }

    private void chunk(String name, int size) throws IOException {
        output.writeBytes(name);
        little(size, 4);
    }

    private void little(long value, int bytes) throws IOException {
        for (int i = 0; i < bytes; i++) output.write((int) (value >>> (8 * i)) & 255);
    }

    private static boolean tag(byte[] data, int offset, String tag) {
        if (offset > data.length - tag.length()) return false;
        for (int i = 0; i < tag.length(); i++) {
            if (data[offset + i] != tag.charAt(i)) return false;
        }
        return true;
    }

    private static IOException invalid() { return new IOException("WebP 애니메이션을 만들 수 없습니다."); }
}
