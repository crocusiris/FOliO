package com.folio.service;

import com.folio.dto.AnalysisMode;
import com.folio.mapper.AnalysisHistoryMapper;
import com.folio.mapper.AnalysisHistoryMapper.Turn;
import com.folio.utils.AnalysisTaskKeys;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Service
public class AnalysisHistoryService {
    public record Report(String goal, AnalysisMode mode, LocalDateTime updatedAt) {}

    private final AnalysisHistoryMapper mapper;

    public AnalysisHistoryService(AnalysisHistoryMapper mapper) {
        this.mapper = mapper;
    }

    public List<Report> reports(Long mediaId) {
        List<Report> reports = new ArrayList<>();
        for (var row : mapper.reports(mediaId)) {
            if (row.goal() == null || row.goal().isBlank() || row.goal().length() > 500) continue;
            // Legacy checkpoints contain the goal, but encode the mode only in the key.
            for (AnalysisMode mode : AnalysisMode.values()) {
                if (row.checkpointKey().equals("goal:" + AnalysisTaskKeys.goalDigest(row.goal(), mode) + ":result")) {
                    reports.add(new Report(row.goal(), mode, row.updatedAt()));
                    break;
                }
            }
        }
        return reports;
    }

    public List<Turn> recent(Long mediaId, String digest, int limit) {
        return mapper.turns(mediaId, digest, limit).reversed();
    }

    public void append(Long mediaId, String digest, Turn turn) {
        mapper.append(mediaId, digest, turn);
    }
}
