package com.folio.controller;

import com.folio.common.Result;
import com.folio.dto.AnalysisMode;
import com.folio.mapper.AnalysisHistoryMapper.Turn;
import com.folio.service.AnalysisHistoryService;
import com.folio.service.AnalysisHistoryService.Report;
import com.folio.service.AuthService;
import com.folio.service.MediaService;
import com.folio.utils.AnalysisTaskKeys;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/analysis")
public class AnalysisHistoryController {
    private final MediaService media;
    private final AnalysisHistoryService history;

    public AnalysisHistoryController(MediaService media, AnalysisHistoryService history) {
        this.media = media;
        this.history = history;
    }

    @GetMapping("/history")
    public Result<List<Report>> reports(@RequestParam Long id,
                                        @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        media.requireOwnedMedia(id, userId);
        return Result.ok(history.reports(id));
    }

    @GetMapping("/turns")
    public Result<List<Turn>> turns(@RequestParam Long id, @RequestParam String goal,
                                    @RequestParam(required = false) String mode,
                                    @RequestAttribute(AuthService.REQUEST_USER_ID) Long userId) {
        media.requireOwnedMedia(id, userId);
        if (goal.isBlank() || goal.length() > 500) throw new IllegalArgumentException("分析目标长度应在 1 到 500 字之间");
        return Result.ok(history.recent(id, AnalysisTaskKeys.goalDigest(goal, AnalysisMode.fromRequest(mode)), 100));
    }
}
