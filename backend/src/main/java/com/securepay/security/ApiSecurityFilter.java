package com.securepay.security;

import java.io.ByteArrayInputStream;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.http.server.PathContainer;
import com.securepay.config.ApiSecurityProperties;

public class ApiSecurityFilter extends OncePerRequestFilter {
    private final ApiSecurityProperties properties;
    private final ApiErrorWriter errors;
    private final boolean actorStage;
    public ApiSecurityFilter(ApiSecurityProperties properties, ApiErrorWriter errors, boolean actorStage) {
        this.properties = properties; this.errors = errors; this.actorStage = actorStage;
    }
    @Override protected String getAlreadyFilteredAttributeName() { return getClass().getName() + actorStage; }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication().elements().stream()
                .map(element -> element instanceof PathContainer.PathSegment segment ? segment.valueToMatch() : element.value())
                .collect(java.util.stream.Collectors.joining());
        if (!path.startsWith("/api/") || request.getMethod().equals("OPTIONS")) { chain.doFilter(request, response); return; }
        String key; int limit;
        if (actorStage) {
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            boolean sensitive = path.startsWith("/api/admin/") || request.getMethod().equals("POST");
            if (!(authentication instanceof JwtAuthenticationToken jwt) || !sensitive) { chain.doFilter(request, response); return; }
            key = "actor:" + jwt.getName(); limit = properties.sensitiveLimit;
        } else {
            key = "ip:" + request.getRemoteAddr(); limit = properties.apiLimit;
            if (path.startsWith("/api/auth/") && request.getMethod().equals("POST")) {
                long authWait = properties.limiter.acquire("auth:" + request.getRemoteAddr(), properties.authLimit);
                if (authWait > 0) { reject(request, response, authWait); return; }
            }
        }
        long wait = properties.limiter.acquire(key, limit);
        if (wait > 0) { reject(request, response, wait); return; }
        if (!actorStage && !request.getMethod().equals("GET") && !request.getMethod().equals("HEAD")) {
            if (request.getContentLengthLong() > properties.bodyBytes) { errors.write(request, response, 413, "Request body too large"); return; }
            byte[] body = request.getInputStream().readNBytes(properties.bodyBytes + 1);
            if (body.length > properties.bodyBytes) { errors.write(request, response, 413, "Request body too large"); return; }
            request = new BodyRequest(request, body);
        }
        chain.doFilter(request, response);
    }
    private void reject(HttpServletRequest request, HttpServletResponse response, long seconds) throws IOException {
        response.setHeader("Retry-After", Long.toString(seconds));
        errors.write(request, response, 429, "Request limit reached; wait before trying again");
    }
    private static class BodyRequest extends HttpServletRequestWrapper {
        private final byte[] body;
        BodyRequest(HttpServletRequest request, byte[] body) { super(request); this.body = body; }
        @Override public ServletInputStream getInputStream() {
            var stream = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                public int read() { return stream.read(); }
                public int read(byte[] bytes, int offset, int length) { return stream.read(bytes, offset, length); }
                public boolean isFinished() { return stream.available() == 0; }
                public boolean isReady() { return true; }
                public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException("Synchronous JSON requests only"); }
            };
        }
        @Override public BufferedReader getReader() { return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8)); }
    }
}
