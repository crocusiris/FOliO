package com.folio.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.folio.dto.TranscriptSegment;
import com.folio.dto.VideoContext;
import com.folio.utils.AliyunAsrUtils;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VideoTimelineTest {

    @Test
    void silentAsrResponseIsDifferentFromAMissingResult() throws Exception {
        var mapper = new ObjectMapper();
        assertThat(AliyunAsrUtils.parseTranscription(mapper.readTree("{\"text\":\"\"}"))).isEmpty();
        assertThat(AliyunAsrUtils.parseTranscription(mapper.readTree("{\"segments\":[]}"))).isEmpty();
        assertThatThrownBy(() -> AliyunAsrUtils.parseTranscription(mapper.readTree("{}")))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AliyunAsrUtils.parseTranscription(mapper.readTree("{\"error\":\"busy\",\"text\":\"\"}")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void sentenceTimestampsSurviveAndLaterFramesAreNotCollapsedToZero() {
        List<VideoContext.VideoSegment> segments = VideoTimeline.assemble(
                List.of(new TranscriptSegment(14_240, 18_240, "所以前序遍历适合用来复制一棵树。")),
                List.of(new VideoTimeline.Frame(30_000, "先压右子树，再压左子树", "frame-30.jpg")));

        assertThat(segments).extracting(VideoContext.VideoSegment::startMs).containsExactly(14_240L, 30_000L);
        assertThat(segments.get(0).transcript()).contains("复制一棵树");
        assertThat(segments.get(1).ocrTexts()).containsExactly("先压右子树，再压左子树");
        assertThat(segments.get(1).startMs()).isEqualTo(30_000L);
    }

    @Test
    void aFrameInsideASentenceKeepsThatSentencesRange() {
        List<VideoContext.VideoSegment> segments = VideoTimeline.assemble(
                List.of(new TranscriptSegment(0, 14_040, "先访问根节点，然后递归访问左子树。")),
                List.of(new VideoTimeline.Frame(2_000, "根节点 → 左子树 → 右子树", "frame-0.jpg")));

        assertThat(segments).hasSize(1);
        assertThat(segments.get(0).startMs()).isZero();
        assertThat(segments.get(0).ocrTexts()).containsExactly("根节点 → 左子树 → 右子树");
    }

    @Test
    void asrSegmentsAreShiftedByTheChunkOffset() {
        List<TranscriptSegment> placed = SegmentedTranscriptionService.placeOnTimeline(60_000, 60_000, List.of(
                new AliyunAsrUtils.TimedText(14.24, 18.24, "第二分钟里的这句话。")));

        assertThat(placed).singleElement().satisfies(segment -> {
            assertThat(segment.startMs()).isEqualTo(74_240L);
            assertThat(segment.endMs()).isEqualTo(78_240L);
        });
    }

    @Test
    void plainTextWithoutTimingUsesTheChunkStartRatherThanAlwaysZero() throws Exception {
        List<AliyunAsrUtils.TimedText> parsed = AliyunAsrUtils.parseTranscription(
                new ObjectMapper().readTree("{\"text\":\"整段没有句级时间\"}"));
        List<TranscriptSegment> placed = SegmentedTranscriptionService.placeOnTimeline(120_000, 60_000, parsed);

        assertThat(placed).singleElement().satisfies(segment -> {
            assertThat(segment.startMs()).isEqualTo(120_000L);
            assertThat(segment.endMs()).isEqualTo(180_000L);
        });
    }

    @Test
    void verboseJsonKeepsEachSentence() throws Exception {
        List<AliyunAsrUtils.TimedText> parsed = AliyunAsrUtils.parseTranscription(new ObjectMapper().readTree("""
                {"text":"第一句第二句","segments":[
                  {"start":0.0,"end":4.2,"text":"第一句"},
                  {"start":4.5,"end":8.0,"text":" 第二句 "}
                ]}
                """));

        assertThat(parsed).extracting(AliyunAsrUtils.TimedText::text).containsExactly("第一句", "第二句");
        assertThat(parsed.get(1).startSeconds()).isEqualTo(4.5);
        assertThat(parsed.get(1).hasTiming()).isTrue();
    }
}
