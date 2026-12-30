package com.folio.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.folio.dto.TimedTranscript;
import com.folio.dto.TranscriptSegment;
import com.folio.entity.MediaFile;
import com.folio.service.AudioExportService;
import com.folio.service.MediaService;
import com.folio.service.TaskEventService;
import com.folio.service.TranscriptionTaskService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MediaProcessingControllerTest {
    @Test
    void transcriptRequiresOwnershipAndReadsOnlySpeechWithoutDispatching() throws Exception {
        MediaService media = mock(MediaService.class);
        var tasks = mock(TranscriptionTaskService.class);
        var controller = new MediaProcessingController(mock(AudioExportService.class), media,
                tasks, mock(TaskEventService.class));
        when(media.requireOwnedMedia(7L, 8L)).thenThrow(new SecurityException());
        assertThrows(SecurityException.class, () -> controller.transcript(7L, 8L));
        verify(media, never()).findTranscript(any());

        MediaFile owned = new MediaFile();
        when(media.requireOwnedMedia(7L, 3L)).thenReturn(owned);
        assertEquals(TimedTranscript.EMPTY, controller.transcript(7L, 3L).data());
        var transcript = new TimedTranscript(List.of(new TranscriptSegment(452, 5190, "时间轴")), true);
        when(media.findTranscript(owned)).thenReturn(Optional.of(transcript));
        var mapper = new ObjectMapper();
        assertEquals(mapper.readTree("""
                {"code":0,"message":"success","data":{"incomplete":true,
                    "segments":[{"startMs":452,"endMs":5190,"text":"时间轴"}]}}
                """), mapper.readTree(mapper.writeValueAsBytes(controller.transcript(7L, 3L))));
        verifyNoInteractions(tasks);
    }
}
