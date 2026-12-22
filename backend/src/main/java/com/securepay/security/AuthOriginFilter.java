package com.securepay.security;

import java.io.IOException;
import java.util.Collections;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import com.securepay.config.AuthSessionProperties;

/** Additional Origin defense for cookie-changing operations; explicit CSRF still required. */
public class AuthOriginFilter extends OncePerRequestFilter {

    // Match decoded paths like MVC, including encoded path segments, instead of comparing raw URI text.
    public static final RequestMatcher COOKIE_MUTATION = new OrRequestMatcher(
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/login"),
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/refresh"),
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/logout"));

    private final AuthSessionProperties properties;

    public AuthOriginFilter(AuthSessionProperties properties) {
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (COOKIE_MUTATION.matches(request)) {
            String origin = request.getHeader("Origin");
            if (Collections.list(request.getHeaders("Origin")).size() > 1
                    || Collections.list(request.getHeaders("X-CSRF-TOKEN")).size() > 1) {
                response.sendError(403, "Invalid authentication headers");
                return;
            }
            if ((origin != null && !properties.origins().contains(origin))
                    || (origin == null && "cross-site".equals(request.getHeader("Sec-Fetch-Site")))) {
                response.sendError(403, "Invalid authentication origin");
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
