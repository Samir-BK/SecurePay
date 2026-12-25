package com.securepay.config;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.web.filter.OncePerRequestFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;

/** Opt-in read-only machine credential: never accepted by a financial API. */
@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name="securepay.monitoring.enabled",havingValue="true")
public class MonitoringSecurityConfig {
    @Bean @Order(0)
    SecurityFilterChain monitoringChain(HttpSecurity http,
            @Value("${securepay.monitoring.token-file:}") String location) throws Exception {
        final byte[] expected;
        try {
            Path path=Path.of(location);
            if(location.isBlank() || Files.size(path)>128) throw new IllegalArgumentException();
            String token=Files.readString(path).strip();
            if(!token.matches("[A-Za-z0-9_-]{43,86}")) throw new IllegalArgumentException();
            expected=("Bearer "+token).getBytes(StandardCharsets.US_ASCII);
        } catch(Exception invalid) { throw new IllegalStateException("Monitoring credential file is invalid"); }
        return http.securityMatcher("/actuator/prometheus")
            .csrf(c -> c.disable()).requestCache(c -> c.disable())
            .sessionManagement(c -> c.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(c -> c.anyRequest().permitAll())
            .addFilterBefore(new OncePerRequestFilter() {
                @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,
                        FilterChain chain) throws IOException,ServletException {
                    response.setHeader("Cache-Control","no-store");
                    if(!request.getMethod().equals("GET")) { response.setStatus(405);return; }
                    String header=request.getHeader("Authorization");
                    if(header==null || header.length()>128 || !MessageDigest.isEqual(expected,header.getBytes(StandardCharsets.US_ASCII))) {
                        response.setStatus(401);response.setHeader("WWW-Authenticate","Bearer");return;
                    }
                    chain.doFilter(request,response);
                }
            },SecurityContextHolderFilter.class).build();
    }
}
