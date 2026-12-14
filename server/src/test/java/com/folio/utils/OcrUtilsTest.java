package com.folio.utils;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisabledOnOs(OS.WINDOWS)
class OcrUtilsTest {

    @TempDir
    Path dir;

    @Test
    void diagnosticsOnStderrDoNotLeakIntoRecognizedText() throws Exception {
        OcrUtils ocr = new OcrUtils(fakeTesseract("""
                echo 'Estimating resolution as 634' >&2
                printf '前序遍历\\n根节点 左子树 右子树\\n'
                """).toString());

        assertThat(ocr.recognize(frame().toFile())).isEqualTo("前序遍历\n根节点 左子树 右子树");
    }

    @Test
    void failureMessageCarriesStderr() throws Exception {
        OcrUtils ocr = new OcrUtils(fakeTesseract("""
                echo 'Failed loading language chi_sim' >&2
                exit 1
                """).toString());

        assertThatThrownBy(() -> ocr.recognize(frame().toFile()))
                .hasRootCauseMessage("OCR process failed with exit code 1: Failed loading language chi_sim");
    }

    private Path fakeTesseract(String body) throws Exception {
        Path script = dir.resolve("tesseract");
        Files.writeString(script, "#!/bin/sh\n" + body);
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"));
        return script;
    }

    private Path frame() throws Exception {
        return Files.write(dir.resolve("frame.jpg"), new byte[] { 1 });
    }
}
