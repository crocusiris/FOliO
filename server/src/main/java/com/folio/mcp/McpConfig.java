package com.folio.mcp;

import com.folio.service.AiService;
import com.folio.service.AnalysisDispatchService;
import com.folio.service.FollowUpService;
import com.folio.service.MediaService;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 只有设置 MCP_ENABLED=true 时才注册 MCP 工具和鉴权过滤器。 */
@Configuration
@ConditionalOnProperty(prefix = "spring.ai.mcp.server", name = "enabled", havingValue = "true")
public class McpConfig {

    @Bean
    public FolioMcpTools folioMcpTools(MediaService mediaService,
                                         AiService aiService,
                                         FollowUpService followUpService,
                                         AnalysisDispatchService dispatchService,
                                         @Value("${mcp.user-id:#{null}}") Long userId) {
        return new FolioMcpTools(mediaService, aiService, followUpService, dispatchService, userId);
    }

    @Bean
    public ToolCallbackProvider folioToolCallbacks(FolioMcpTools tools) {
        return MethodToolCallbackProvider.builder().toolObjects(tools).build();
    }

    @Bean
    public FilterRegistrationBean<McpAuthFilter> mcpAuthFilter(
            @Value("${mcp.api-key:}") String apiKey,
            @Value("${spring.ai.mcp.server.streamable-http.mcp-endpoint:/mcp}") String endpoint) {
        FilterRegistrationBean<McpAuthFilter> registration = new FilterRegistrationBean<>(new McpAuthFilter(apiKey));
        registration.addUrlPatterns(endpoint, endpoint + "/*");
        registration.setOrder(0);
        return registration;
    }
}
