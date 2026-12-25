package com.securepay.config;

import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class AuthSessionProperties {

    private final Duration absoluteTtl;
    private final Duration idleTtl;
    private final boolean secureCookie;
    private final Set<String> origins;

    public AuthSessionProperties(@Value("${securepay.sessions.absolute-ttl:P7D}") Duration absoluteTtl,
            @Value("${securepay.sessions.idle-ttl:PT24H}") Duration idleTtl,
            @Value("${securepay.sessions.secure-cookie:true}") boolean secureCookie,
            @Value("${securepay.sessions.origins:http://localhost:5173,http://127.0.0.1:5173}") String origins) {
        if (absoluteTtl.toSeconds() < 1 || absoluteTtl.compareTo(Duration.ofDays(30)) > 0
                || idleTtl.toSeconds() < 1 || idleTtl.compareTo(absoluteTtl) > 0) {
            throw new IllegalArgumentException("Invalid session lifetime");
        }
        this.origins = Arrays.stream(origins.split(",")).map(String::strip).collect(Collectors.toUnmodifiableSet());
        if (this.origins.isEmpty()) {
            throw new IllegalArgumentException("Explicit auth origins required");
        }
        for (String value : this.origins) {
            URI uri = URI.create(value);
            boolean local = Set.of("localhost", "127.0.0.1", "[::1]").contains(String.valueOf(uri.getHost()));
            if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || (uri.getRawPath() != null && !uri.getRawPath().isEmpty())
                    || !(uri.getScheme().equals("https") || (uri.getScheme().equals("http") && local))
                    || (!secureCookie && !local)) {
                throw new IllegalArgumentException("Invalid auth origin/cookie policy");
            }
        }
        this.absoluteTtl = absoluteTtl;
        this.idleTtl = idleTtl;
        this.secureCookie = secureCookie;
    }

    public Duration absoluteTtl() { return absoluteTtl; }
    public Duration idleTtl() { return idleTtl; }
    public boolean secureCookie() { return secureCookie; }
    public Set<String> origins() { return origins; }
}
