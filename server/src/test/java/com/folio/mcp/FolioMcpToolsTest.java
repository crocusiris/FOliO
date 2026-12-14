package com.folio.mcp;

import com.folio.dto.AnalysisMode;
import com.folio.dto.VideoEvidenceHit;
import com.folio.entity.MediaFile;
import com.folio.exception.BusinessException;
import com.folio.common.ErrorCode;
import com.folio.service.AiService;
import com.folio.service.AnalysisDispatchService;
import com.folio.service.FollowUpService;
import com.folio.service.MediaService;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FolioMcpToolsTest {

    private final MediaService media = mock(MediaService.class);
    private final AiService ai = mock(AiService.class);
    private final FollowUpService followUps = mock(FollowUpService.class);
    private final AnalysisDispatchService dispatch = mock(AnalysisDispatchService.class);
    private final FolioMcpTools tools = new FolioMcpTools(media, ai, followUps, dispatch, 3L);

    @Test
    void registersTheFourToolsUnderStableNames() {
        ToolCallback[] callbacks = MethodToolCallbackProvider.builder().toolObjects(tools).build().getToolCallbacks();

        assertThat(Arrays.stream(callbacks).map(callback -> callback.getToolDefinition().name()))
                .containsExactlyInAnyOrder("list_videos", "search_video_evidence", "get_video_notes", "ask_video");
    }

    @Test
    void evidenceSearchChecksOwnershipAndFormatsTimestamps() {
        when(ai.searchEvidence(7L, "显式栈")).thenReturn(List.of(new VideoEvidenceHit(
                522_000, 582_000, "ASR", "", "迭代版本用一个栈", List.of("前序遍历"))));

        List<FolioMcpTools.EvidenceItem> items = tools.searchVideoEvidence(7L, " 显式栈 ");

        verify(media).requireOwnedMedia(7L, 3L);
        assertThat(items).singleElement().satisfies(item -> {
            assertThat(item.time()).isEqualTo("08:42");
            assertThat(item.screenText()).containsExactly("前序遍历");
        });
    }

    @Test
    void foreignVideosAreRejectedBeforeAnyModelCall() {
        doThrow(new BusinessException(ErrorCode.FORBIDDEN, "无权访问该视频")).when(media).requireOwnedMedia(9L, 3L);

        assertThatThrownBy(() -> tools.askVideo(9L, "讲了什么")).isInstanceOf(BusinessException.class);
        verifyNoInteractions(followUps);
    }

    @Test
    void askVideoUsesTheFastPathAndQuota() {
        when(followUps.answer(eq(7L), isNull(), eq("迭代版怎么写？"), eq(AnalysisMode.GENERAL), any()))
                .thenReturn(new FollowUpService.Answer("用显式栈 [08:42]", List.of(),
                        List.of(new FollowUpService.Citation("[08:42]", 522_000, true)), 1.0));

        FolioMcpTools.VideoAnswer answer = tools.askVideo(7L, "迭代版怎么写？");

        verify(dispatch).requireAiQuota(3L);
        assertThat(answer.citations()).isEqualTo(1);
        assertThat(answer.supportRate()).isEqualTo(1.0);
    }

    @Test
    void notesFallBackToAHintWhenTheVideoWasNeverAnalysed() {
        when(media.requireOwnedMedia(7L, 3L)).thenReturn(new MediaFile());

        assertThat(tools.getVideoNotes(7L)).contains("还没有分析笔记");
    }
}
