package com.folio.service;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;

/** 先比较整帧的梯度，再核对局部笔画。始终只保留上一张已采用帧的缩略图。 */
final class FrameSignature {
    private static final int WIDTH = 320;
    private static final int HEIGHT = 180;
    private static final int MAX_HASH_DISTANCE = 5;
    private static final int CHANNEL_TOLERANCE = 32;
    private static final int CHANGED_PIXELS = 6;

    private final long differenceHash;
    private final int[] pixels;

    private FrameSignature(BufferedImage source) {
        var thumbnail = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = thumbnail.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(source, 0, 0, WIDTH, HEIGHT, null);
        } finally {
            graphics.dispose();
        }
        pixels = thumbnail.getRGB(0, 0, WIDTH, HEIGHT, null, 0, WIDTH);
        differenceHash = differenceHash(thumbnail);
    }

    static FrameSignature read(Path file) throws IOException {
        BufferedImage source = ImageIO.read(file.toFile());
        // 无法解码时仍交给 OCR 尝试，不能把未知画面当成空白页。
        return source == null ? null : new FrameSignature(source);
    }

    boolean matches(FrameSignature previous) {
        if (previous == null || Long.bitCount(differenceHash ^ previous.differenceHash) > MAX_HASH_DISTANCE) {
            return false;
        }
        // 两页 PPT 的 dHash 可能完全相同。少数高对比像素的变化也可能是一处关键文字，
        // 只容忍轻微的压缩噪声和孤立杂点，不能用整张图的平均误差抹平局部差异。
        int changed = 0;
        for (int i = 0; i < pixels.length; i++) {
            int a = pixels[i], b = previous.pixels[i];
            if (Math.abs((a & 255) - (b & 255)) > CHANNEL_TOLERANCE
                    || Math.abs(((a >> 8) & 255) - ((b >> 8) & 255)) > CHANNEL_TOLERANCE
                    || Math.abs(((a >> 16) & 255) - ((b >> 16) & 255)) > CHANNEL_TOLERANCE) {
                if (++changed >= CHANGED_PIXELS) return false;
            }
        }
        return true;
    }

    private static long differenceHash(BufferedImage thumbnail) {
        long hash = 0;
        for (int y = 0; y < 8; y++) {
            int row = (2 * y + 1) * HEIGHT / 16;
            int last = luminance(thumbnail.getRGB(WIDTH / 18, row));
            for (int x = 1; x <= 8; x++) {
                int next = luminance(thumbnail.getRGB((2 * x + 1) * WIDTH / 18, row));
                // 防止轻微色差在大块纯色背景上翻转大量哈希位。
                hash = (hash << 1) | (last - next > 8 ? 1 : 0);
                last = next;
            }
        }
        return hash;
    }

    private static int luminance(int rgb) {
        return (77 * ((rgb >> 16) & 255) + 150 * ((rgb >> 8) & 255) + 29 * (rgb & 255)) >> 8;
    }
}
