package com.securepay.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import com.securepay.security.ApiRateLimiter;

@Component
public class ApiSecurityProperties {
    public final int authLimit, apiLimit, sensitiveLimit, bodyBytes;
    public final ApiRateLimiter limiter;
    public ApiSecurityProperties(@Value("${securepay.api.auth-per-minute:20}") int auth,
            @Value("${securepay.api.requests-per-minute:300}") int api,
            @Value("${securepay.api.sensitive-per-minute:60}") int sensitive,
            @Value("${securepay.api.max-body-bytes:65536}") int body,
            @Value("${securepay.api.max-rate-keys:10000}") int keys) {
        if (auth < 1 || api < 1 || sensitive < 1 || body < 1024 || body > 1048576 || keys < 10 || keys > 100000)
            throw new IllegalArgumentException("Invalid API security limits");
        authLimit = auth; apiLimit = api; sensitiveLimit = sensitive; bodyBytes = body;
        limiter = new ApiRateLimiter(keys, 60000, () -> System.nanoTime() / 1000000);
    }
}
