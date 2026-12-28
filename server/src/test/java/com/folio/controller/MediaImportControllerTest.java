package com.folio.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.folio.common.ErrorCode;
import com.folio.config.AuthInterceptor;
import com.folio.config.ThreadPoolConfig;
import com.folio.entity.MediaFile;
import com.folio.exception.BusinessException;
import com.folio.service.AuthService;
import com.folio.service.ChunkUploadService;
import com.folio.service.MediaIngestService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class MediaImportControllerTest {
    private static final String LINK = "b23.tv/abc";
    private final MediaIngestService ingest = mock(MediaIngestService.class);
    private final ChunkUploadService chunks = mock(ChunkUploadService.class);
    private final ThreadPoolTaskExecutor executor = new ThreadPoolConfig().videoImportExecutor();
    private MockMvc mvc;

    @BeforeEach void setup() {
        executor.initialize();
        AuthService auth = mock(AuthService.class);
        when(auth.resolveUser("Bearer session")).thenReturn(42L);
        when(auth.resolveUser(null)).thenThrow(new SecurityException("请登录"));
        mvc = MockMvcBuilders.standaloneSetup(new MediaController(chunks, ingest, null, executor))
                .addInterceptors(new AuthInterceptor(auth, new ObjectMapper()))
                .setControllerAdvice(new ApiExceptionHandler()).build();
    }

    @AfterEach void cleanup() { executor.shutdown(); }

    @Test void authAndRequiredParametersAreCheckedBeforeDownload() throws Exception {
        mvc.perform(multipart("/media/upload-url").param("url", LINK)).andExpect(status().isUnauthorized());
        mvc.perform(multipart("/media/upload-url").header("Authorization", "Bearer session"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ingest);
    }

    @Test void asyncDownloadPreservesMediaEnvelopeAndUsesAuthenticatedOwner() throws Exception {
        MediaFile file = new MediaFile();
        file.setId(12L);
        file.setFilename("课程.mp4");
        file.setStatus("COMPLETED");
        file.setFilePath("private");
        when(ingest.ingestUrl(LINK, 42L)).thenReturn(file);
        var request = mvc.perform(multipart("/media/upload-url").header("Authorization", "Bearer session")
                .param("url", LINK).param("userId", "11")).andExpect(request().asyncStarted()).andReturn();
        mvc.perform(asyncDispatch(request)).andExpect(status().isOk()).andExpect(jsonPath("code").value(0))
                .andExpect(jsonPath("data.id").value(12)).andExpect(jsonPath("data.filename").value("课程.mp4"))
                .andExpect(jsonPath("data.status").value("COMPLETED")).andExpect(jsonPath("data.filePath").doesNotExist());
        verify(ingest).ingestUrl(LINK, 42L);
    }

    @Test void directAndChunkedImportsReturnThePlayableFilenameAndAuthenticatedOwner() throws Exception {
        MediaFile file = new MediaFile();
        file.setId(13L);
        file.setFilename("课程.mp4");
        file.setStatus("COMPLETED");
        when(ingest.ingestFile(any(), eq(42L))).thenReturn(file);
        when(chunks.complete("upload-id", 42L)).thenReturn(file);
        var direct = mvc.perform(multipart("/media/upload").file("file", new byte[]{1, 2})
                .header("Authorization", "Bearer session")).andExpect(request().asyncStarted()).andReturn();
        mvc.perform(asyncDispatch(direct)).andExpect(status().isOk())
                .andExpect(jsonPath("data.filename").value("课程.mp4"));
        var merged = mvc.perform(post("/media/complete-upload").param("uploadId", "upload-id")
                .header("Authorization", "Bearer session")).andExpect(request().asyncStarted()).andReturn();
        mvc.perform(asyncDispatch(merged)).andExpect(status().isOk())
                .andExpect(jsonPath("data.filename").value("课程.mp4"));
    }

    @Test void asyncErrorsRetainStatusAndReadableMessage() throws Exception {
        when(ingest.ingestUrl(LINK, 42L)).thenThrow(new BusinessException(ErrorCode.UNPROCESSABLE, "源站限制访问"));
        var request = mvc.perform(multipart("/media/upload-url").header("Authorization", "Bearer session")
                .param("url", LINK)).andExpect(request().asyncStarted()).andReturn();
        mvc.perform(asyncDispatch(request)).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("code").value(42200)).andExpect(jsonPath("message").value("源站限制访问"));
    }

    @Test void saturatedWorkersRejectImmediatelyWithoutStartingAnotherDownload() throws Exception {
        CountDownLatch busy = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        try {
            for (int i = 0; i < 2; i++) executor.execute(() -> {
                busy.countDown();
                try { release.await(10, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            assertTrue(busy.await(3, TimeUnit.SECONDS));
            mvc.perform(multipart("/media/upload-url").header("Authorization", "Bearer session")
                    .param("url", LINK)).andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("code").value(42900));
            mvc.perform(post("/media/complete-upload").param("uploadId", "upload-id")
                    .header("Authorization", "Bearer session")).andExpect(status().isTooManyRequests());
            verifyNoInteractions(ingest, chunks);
        } finally {
            release.countDown();
        }
    }
}
