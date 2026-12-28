package com.folio.controller;

import com.folio.dto.AnalysisMode;
import com.folio.mapper.AnalysisHistoryMapper;
import com.folio.mapper.AnalysisHistoryMapper.StoredReport;
import com.folio.mapper.AnalysisHistoryMapper.Turn;
import com.folio.service.AnalysisHistoryService;
import com.folio.service.MediaService;
import com.folio.utils.AnalysisTaskKeys;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AnalysisHistoryControllerTest {
    private final MediaService media = mock(MediaService.class);
    private final AnalysisHistoryMapper mapper = mock(AnalysisHistoryMapper.class);
    private final AnalysisHistoryService history = new AnalysisHistoryService(mapper);
    private final AnalysisHistoryController controller = new AnalysisHistoryController(media, history);

    @Test
    void authenticatesBothHistoryEndpointsBeforeReadingStorage() {
        when(media.requireOwnedMedia(7L, 3L)).thenThrow(new SecurityException());
        assertThatThrownBy(() -> controller.reports(7L, 3L)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> controller.turns(7L, "goal", "GENERAL", 3L)).isInstanceOf(SecurityException.class);
        verifyNoInteractions(mapper);
    }

    @Test
    void recoversLegacyAndModeSpecificReportsAndIgnoresCorruptKeys() {
        var now = LocalDateTime.now();
        when(mapper.reports(7L)).thenReturn(List.of(
                new StoredReport("goal:" + AnalysisTaskKeys.goalDigest("笔记", AnalysisMode.LEARNING) + ":result", "笔记", now),
                new StoredReport("goal:broken:result", "笔记", now),
                new StoredReport("goal:" + AnalysisTaskKeys.goalDigest("笔记") + ":result", "笔记", now)));
        assertThat(controller.reports(7L, 3L).data()).extracting(AnalysisHistoryService.Report::mode)
                .containsExactly(AnalysisMode.LEARNING, AnalysisMode.GENERAL);
    }

    @Test
    void listsNewestTurnsChronologicallyWithinTheRequestedMode() {
        var older = new Turn("why", "because", 1, 0.0);
        var newer = new Turn("next", "answer", 2, 0.5);
        var scope = AnalysisTaskKeys.goalDigest("goal", AnalysisMode.REVIEW);
        when(mapper.turns(7L, scope, 100)).thenReturn(List.of(newer, older));
        assertThat(controller.turns(7L, "goal", "REVIEW", 3L).data()).containsExactly(older, newer);
        assertThat(controller.turns(7L, "goal", "GENERAL", 3L).data()).isEmpty();
        assertThatThrownBy(() -> controller.turns(7L, " ", null, 3L)).isInstanceOf(IllegalArgumentException.class);
    }
}
