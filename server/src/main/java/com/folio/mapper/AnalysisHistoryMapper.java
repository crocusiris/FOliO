package com.folio.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface AnalysisHistoryMapper {
    record StoredReport(String checkpointKey, String goal, LocalDateTime updatedAt) {}
    record Turn(String question, String answer, Integer citations, Double supportRate) {}

    // Only fetch the goal from each report. A full payload may contain thousands of words.
    @Select("""
            SELECT checkpoint_key, JSON_UNQUOTE(JSON_EXTRACT(payload, '$.goal')), updated_at
            FROM agent_checkpoints
            WHERE media_id = #{mediaId} AND checkpoint_key LIKE 'goal:%:result' AND JSON_VALID(payload)
              AND CHAR_LENGTH(JSON_UNQUOTE(JSON_EXTRACT(payload, '$.goal'))) BETWEEN 1 AND 500
              AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.goal')) NOT LIKE '这是对同一视频的继续追问。请结合原始视频证据和已有分析回答当前问题。%'
            ORDER BY updated_at DESC, checkpoint_key LIMIT 100
            """)
    List<StoredReport> reports(@Param("mediaId") Long mediaId);

    @Select("""
            SELECT question, answer, citation_count, support_rate
            FROM follow_up_turns WHERE media_id = #{mediaId} AND goal_digest = #{digest}
            ORDER BY id DESC LIMIT #{limit}
            """)
    List<Turn> turns(@Param("mediaId") Long mediaId, @Param("digest") String digest, @Param("limit") int limit);

    @Insert("""
            INSERT INTO follow_up_turns(media_id, goal_digest, question, answer, citation_count, support_rate)
            VALUES(#{mediaId}, #{digest}, #{turn.question}, #{turn.answer}, #{turn.citations}, #{turn.supportRate})
            """)
    void append(@Param("mediaId") Long mediaId, @Param("digest") String digest, @Param("turn") Turn turn);
}
