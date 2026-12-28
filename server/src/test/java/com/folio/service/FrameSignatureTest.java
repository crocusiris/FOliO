package com.folio.service;

import com.folio.utils.FfmpegUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FrameSignatureTest {
    @TempDir Path dir;

    @Test void preservesSmallTextChangesOnAnOtherwiseIdenticalSlide() throws Exception {
        FrameSignature first = FrameSignature.read(slide(0, Color.WHITE, Color.BLACK, false));
        FrameSignature second = FrameSignature.read(slide(1, Color.WHITE, Color.BLACK, true));
        assertFalse(first.matches(null));
        assertFalse(second.matches(first));
        assertTrue(second.matches(FrameSignature.read(dir.resolve("slide1.png"))));
    }

    @Test void ignoresMildCompressionNoiseButPreservesAnInvertedSlide() throws Exception {
        FrameSignature first = FrameSignature.read(slide(0, Color.WHITE, Color.BLACK, false));
        FrameSignature near = FrameSignature.read(slide(1, new Color(250, 250, 250), new Color(6, 6, 6), false));
        FrameSignature inverted = FrameSignature.read(slide(2, Color.BLACK, Color.WHITE, false));
        assertTrue(near.matches(first));
        assertFalse(inverted.matches(first));
    }

    @EnabledIfEnvironmentVariable(named = "FOLIO_MEDIA_SMOKE", matches = "1")
    @Test void keepsBothFramesAtTheRealSceneChangeInAShortSlideVideo() throws Exception {
        slide(0, Color.WHITE, Color.BLACK, false);
        slide(1, Color.BLACK, Color.WHITE, true);
        Path file = dir.resolve("slides.mp4");
        var ffmpeg = new FfmpegUtils("");
        var process = new ProcessBuilder(List.of(ffmpeg.executable(), "-loglevel", "error", "-framerate", "1/15",
                "-i", dir.resolve("slide%d.png").toString(), "-vf", "fps=1", "-c:v", "libx264",
                "-pix_fmt", "yuv420p", "-threads", "2", file.toString())).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        assertEquals(0, process.waitFor(), output);
        ffmpeg.extractKeyFrames(file.toString(), dir.resolve("frame_%06d.jpg"), line -> {});
        FrameSignature first = FrameSignature.read(dir.resolve("frame_000001.jpg"));
        FrameSignature second = FrameSignature.read(dir.resolve("frame_000002.jpg"));
        assertFalse(second.matches(first));
    }

    // A sparse equation, changing only the vertical stroke of a "+".
    private Path slide(int number, Color background, Color ink, boolean plus) throws Exception {
        var image = new BufferedImage(960, 540, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
            g.setColor(background);
            g.fillRect(0, 0, image.getWidth(), image.getHeight());
            g.setColor(ink);
            g.fillRect(375, 255, 5, 30);
            g.fillRect(408, 267, 30, 5);
            if (plus) g.fillRect(420, 255, 5, 30);
            g.fillRect(466, 255, 5, 30);
        } finally {
            g.dispose();
        }
        Path path = dir.resolve("slide" + number + ".png");
        ImageIO.write(image, "png", path.toFile());
        return path;
    }
}
