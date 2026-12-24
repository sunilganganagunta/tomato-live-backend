package com.tomatolive.common.ratelimit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.config.TomatoLiveProperties;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitFilterTest {

    @Test
    void evaluationProvisioningIsLimitedPerRemoteAddressDespiteSpoofedForwardedHeaders() throws Exception {
        TomatoLiveProperties properties = new TomatoLiveProperties();
        properties.getRateLimit().setEnabled(true);
        RateLimitFilter filter = new RateLimitFilter(properties, new ObjectMapper().findAndRegisterModules(), "");
        FilterChain chain = (request, response) -> {};

        for (int i = 0; i < 10; i++) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/eval/actors");
            request.setRemoteAddr("203.0.113.8");
            request.addHeader("X-Forwarded-For", "198.51.100." + (i + 1));
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(request, response, chain);
            assertThat(response.getStatus()).isEqualTo(200);
        }

        MockHttpServletRequest limitedRequest = new MockHttpServletRequest("POST", "/api/eval/actors");
        limitedRequest.setRemoteAddr("203.0.113.8");
        limitedRequest.addHeader("X-Forwarded-For", "192.0.2.55");
        MockHttpServletResponse limitedResponse = new MockHttpServletResponse();
        filter.doFilter(limitedRequest, limitedResponse, chain);

        assertThat(limitedResponse.getStatus()).isEqualTo(429);
    }
}
