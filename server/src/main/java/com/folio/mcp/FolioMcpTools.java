package com.folio.mcp;

import com.folio.dto.AnalysisMode;
import com.folio.dto.VideoEvidenceHit;
import com.folio.entity.MediaFile;
import com.folio.service.AiService;
import com.folio.service.AnalysisDispatchService;
import com.folio.service.FollowUpService;
import com.folio.service.MediaService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.util.List;

/**
 * 通过 MCP 暴露给外部 Agent（Cursor、Claude Desktop 等）的视频学习工具。
 * 所有工具都以配置的 MCP 用户身份执行，并复用网页端同样的归属校验和 AI 限流。
 */
public class FolioMcpTools {

    private static final int MAX_QUERY_LENGTH = 500;

    public record VideoItem(Long id, String filename, String status, String uploadTime) { }

    public record EvidenceItem(String time, String source, String transcript, List<String> screenText) { }

    public record VideoAnswer(String answer, int citations, double supportRate) { }

    private final MediaService mediaService;
    private final AiService aiService;
    private final FollowUpService followUpService;
    private final AnalysisDispatchService dispatchService;
    private final Long userId;

    public FolioMcpTools(MediaService mediaService,
                          AiService aiService,
                          FollowUpService followUpService,
                          AnalysisDispatchService dispatchService,
                          Long userId) {
        if (userId == null) throw new IllegalStateException("启用 MCP 时必须配置 MCP_USER_ID");
        this.mediaService = mediaService;
        this.aiService = aiService;
        this.followUpService = followUpService;
        this.dispatchService = dispatchService;
        this.userId = userId;
    }

    @Tool(name = "list_videos", description = "列出 FOliO 视频库里的视频，返回 id、文件名、处理状态和上传时间。")
    public List<VideoItem> listVideos() {
        return mediaService.listByUser(userId).stream()
                .map(media -> new VideoItem(media.getId(), media.getFilename(), media.getStatus(),
                        media.getUploadTime() == null ? null : media.getUploadTime().toString()))
                .toList();
    }

    @Tool(name = "search_video_evidence",
            description = "在指定视频的语音转写和画面文字中检索与查询相关的片段，返回可回放的时间点和原文。")
    public List<EvidenceItem> searchVideoEvidence(
            @ToolParam(description = "视频 id，可先调用 list_videos 获取") Long videoId,
            @ToolParam(description = "要找的内容，例如某个概念、公式或代码片段") String query) {
        mediaService.requireOwnedMedia(videoId, userId);
        List<VideoEvidenceHit> hits = aiService.searchEvidence(videoId, requireText(query, "query"));
        return hits.stream()
                .map(hit -> new EvidenceItem(clock(hit.startMs()), hit.source(), hit.transcript(), hit.ocrTexts()))
                .toList();
    }

    @Tool(name = "get_video_notes", description = "获取指定视频最近一次 Agent 分析生成的 Markdown 笔记，时间戳格式为 [mm:ss]。")
    public String getVideoNotes(@ToolParam(description = "视频 id") Long videoId) {
        MediaFile media = mediaService.requireOwnedMedia(videoId, userId);
        String notes = media.getAiSummary();
        return notes == null || notes.isBlank()
                ? "这个视频还没有分析笔记，请先在 FOliO 网页端发起一次分析。"
                : notes;
    }

    @Tool(name = "ask_video",
            description = "基于指定视频的内容回答问题。回答中的 [mm:ss] 是原视频时间戳，并附带引用数量和能在检索证据中核实的比例。")
    public VideoAnswer askVideo(@ToolParam(description = "视频 id") Long videoId,
                                @ToolParam(description = "关于视频内容的问题") String question) {
        mediaService.requireOwnedMedia(videoId, userId);
        dispatchService.requireAiQuota(userId);
        FollowUpService.Answer answer = followUpService.answer(
                videoId, null, requireText(question, "question"), AnalysisMode.GENERAL, null);
        return new VideoAnswer(answer.text(), answer.citations().size(), answer.supportRate());
    }

    private String requireText(String value, String field) {
        if (value == null || value.isBlank() || value.length() > MAX_QUERY_LENGTH) {
            throw new IllegalArgumentException(field + " 不能为空且不能超过 " + MAX_QUERY_LENGTH + " 字");
        }
        return value.trim();
    }

    private static String clock(long timestampMs) {
        long seconds = Math.max(0, timestampMs / 1000);
        long hours = seconds / 3600;
        String minuteSecond = String.format("%02d:%02d", (seconds % 3600) / 60, seconds % 60);
        return hours > 0 ? hours + ":" + minuteSecond : minuteSecond;
    }
}
