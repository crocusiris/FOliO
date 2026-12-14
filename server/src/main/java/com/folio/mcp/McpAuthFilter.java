package com.folio.mcp;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * MCP 端点的鉴权：MCP 客户端（Cursor、Claude Desktop 等）以 {@code Authorization: Bearer <MCP_API_KEY>} 访问。
 * 与网页登录态分开，避免把用户会话令牌长期写进第三方客户端配置。
 */
public class McpAuthFilter extends OncePerRequestFilter {

    private final byte[] expected;

    public McpAuthFilter(String apiKey) {
        if (apiKey == null || apiKey.length() < 24) {
            throw new IllegalStateException("启用 MCP 时必须配置至少 24 位的 MCP_API_KEY");
        }
        this.expected = apiKey.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        String token = header != null && header.startsWith("Bearer ") ? header.substring(7).trim() : "";
        if (!MessageDigest.isEqual(expected, token.getBytes(StandardCharsets.UTF_8))) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write("{\"error\":\"invalid MCP api key\"}");
            return;
        }
        chain.doFilter(request, response);
    }
}
