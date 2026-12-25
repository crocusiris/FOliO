package com.folio.service.mode;

import com.folio.dto.AnalysisMode;
import com.folio.dto.ModeClassification;
import com.folio.llm.VideoAgentModel;
import org.junit.jupiter.api.Test;
import org.redisson.api.RRateLimiter;
import org.redisson.api.RateType;
import org.redisson.api.RedissonClient;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class ModeRouterTest {
    @Test void honorsUserAndGlobalQuotasBeforeCallingTheModel() {
        VideoAgentModel model = mock(VideoAgentModel.class);
        RedissonClient redis = mock(RedissonClient.class);
        RRateLimiter user = mock(RRateLimiter.class);
        RRateLimiter global = mock(RRateLimiter.class);
        when(redis.getRateLimiter("limit:ai:route:user:7")).thenReturn(user);
        when(redis.getRateLimiter("limit:ai:route:global")).thenReturn(global);
        ModeRouter router = new ModeRouter(model, redis);
        when(user.tryAcquire()).thenReturn(false, true, true);
        when(global.tryAcquire()).thenReturn(false, true);
        when(model.classifyMode("复习")).thenReturn(new ModeClassification("LEARNING", "学习"));

        assertEquals(AnalysisMode.GENERAL, router.route("复习", 7L).mode());
        verifyNoInteractions(global, model);
        assertEquals(AnalysisMode.GENERAL, router.route("复习", 7L).mode());
        verifyNoInteractions(model);
        assertEquals(AnalysisMode.LEARNING, router.route("复习", 7L).mode());
        verify(model).classifyMode("复习");
        verify(user, times(3)).trySetRate(RateType.OVERALL, 10, Duration.ofMinutes(1));
        verify(global, times(2)).trySetRate(RateType.OVERALL, 60, Duration.ofMinutes(1));
    }
}
