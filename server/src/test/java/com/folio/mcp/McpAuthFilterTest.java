package com.folio.mcp;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class McpAuthFilterTest {

    private static final String KEY = "folio-mcp-key-0123456789abcdef";

    @Test
    void passesRequestsWithTheConfiguredKey() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
        request.addHeader("Authorization", "Bearer " + KEY);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        new McpAuthFilter(KEY).doFilter(request, response, chain);

        assertThat(chain.getRequest()).isSameAs(request);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void rejectsMissingOrWrongKeys() throws Exception {
        for (String header : new String[] { null, "Bearer wrong", KEY }) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
            if (header != null) request.addHeader("Authorization", header);
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            new McpAuthFilter(KEY).doFilter(request, response, chain);

            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(chain.getRequest()).isNull();
        }
    }

    @Test
    void refusesToStartWithAWeakKey() {
        assertThatThrownBy(() -> new McpAuthFilter("short")).isInstanceOf(IllegalStateException.class);
    }
}
