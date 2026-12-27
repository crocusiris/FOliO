package com.folio.controller;

import com.folio.dto.AgentFeedback;
import com.folio.dto.AnalysisMode;
import com.folio.dto.AgentState;
import com.folio.dto.AnalysisResult;
import com.folio.dto.VideoContext;
import com.folio.entity.MediaFile;
import com.folio.service.*;
import com.folio.service.mode.ModeRouter;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AnalysisControllerTest {
    @Test
    void timelineChecksOwnershipAndUsesTheRequestedGoalAndMode() {
        MediaService media = mock(MediaService.class);
        AgentCheckpointService checkpoints = mock(AgentCheckpointService.class);
        var controller = new AnalysisController(mock(AiService.class), mock(AnalysisDispatchService.class),
                checkpoints, mock(AgentEvaluationService.class), mock(AgentTelemetry.class), media,
                mock(TaskEventService.class), mock(AnalysisStatusService.class), mock(ModeRouter.class),
                mock(FollowUpService.class), Runnable::run, 180_000L);
        when(media.requireOwnedMedia(7L, 9L)).thenThrow(new IllegalArgumentException());
        assertThrows(IllegalArgumentException.class, () -> controller.timeline(7L, "goal", "LEARNING", 9L));
        verifyNoInteractions(checkpoints);

        var evidence = List.of(new AnalysisResult.Evidence(127800, "OCR", "content", "claim"));
        var result = new AnalysisResult("title", List.of(), evidence, List.of(), List.of());
        when(checkpoints.loadContext(7L)).thenReturn(new VideoContext("video", "", List.of(), List.of(30, 100)));
        when(checkpoints.loadResult(7L, "goal", AnalysisMode.LEARNING))
                .thenReturn(new AgentState("goal", null, result, null, 1));
        var data = controller.timeline(7L, " goal ", "LEARNING", 3L).data();
        assertEquals(List.of(30, 100), data.waveform());
        assertEquals(evidence, data.evidence());
        assertEquals(List.of(), controller.timeline(7L, "goal", "GENERAL", 3L).data().evidence());
    }

    @Test
    void revisionUsesBodyModeWhenQueryIsMissingAndAllowsExplicitQueryOverride() {
        AiService ai = mock(AiService.class);
        AnalysisDispatchService dispatch = mock(AnalysisDispatchService.class);
        MediaService media = mock(MediaService.class);
        MediaFile owned = new MediaFile();
        when(media.requireOwnedMedia(7L, 3L)).thenReturn(owned);
        when(ai.revisionGoal(any())).thenReturn("goal");
        when(dispatch.submit(any(), anyString(), any(), any()))
                .thenReturn(AnalysisDispatchService.SubmissionResult.ACCEPTED);
        AnalysisController controller = new AnalysisController(ai, dispatch,
                mock(AgentCheckpointService.class), mock(AgentEvaluationService.class),
                mock(AgentTelemetry.class), media, mock(TaskEventService.class),
                mock(AnalysisStatusService.class), mock(ModeRouter.class), mock(FollowUpService.class),
                Runnable::run, 180_000L);
        AgentFeedback feedback = new AgentFeedback(7L, "goal", "LEARNING", null,
                null, null, null, List.of("new task"), null, null, null);

        assertEquals(202, controller.reviseAgentResult(feedback, null, 3L).getStatusCode().value());
        verify(dispatch).submit(owned, "goal", feedback, AnalysisMode.LEARNING);
        assertEquals(202, controller.reviseAgentResult(feedback, "REVIEW", 3L).getStatusCode().value());
        verify(dispatch).submit(owned, "goal", feedback, AnalysisMode.REVIEW);
    }
}
