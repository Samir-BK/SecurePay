package com.securepay.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

import com.securepay.security.SecurePayJwtAuthenticationConverter;
import com.securepay.security.AuthOriginFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import java.util.List;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final SecurePayJwtAuthenticationConverter
            jwtAuthenticationConverter;

    public SecurityConfig(
            SecurePayJwtAuthenticationConverter
                    jwtAuthenticationConverter) {

        this.jwtAuthenticationConverter =
                jwtAuthenticationConverter;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,AuthSessionProperties properties) throws Exception {

        CookieCsrfTokenRepository csrf=new CookieCsrfTokenRepository();
        csrf.setCookieName("securepay_csrf");csrf.setHeaderName("X-CSRF-TOKEN");
        csrf.setCookieCustomizer(cookie -> cookie.path("/api/auth").httpOnly(true).secure(properties.secureCookie()).sameSite("Strict"));
        CorsConfiguration cors=new CorsConfiguration();
        cors.setAllowedOrigins(List.copyOf(properties.origins()));cors.setAllowCredentials(true);
        cors.setAllowedMethods(List.of("GET","POST","OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization","Content-Type","X-CSRF-TOKEN","X-Session-Id","Idempotency-Key"));
        cors.setExposedHeaders(List.of("Location","Idempotent-Replay"));
        UrlBasedCorsConfigurationSource corsSource=new UrlBasedCorsConfigurationSource();
        corsSource.registerCorsConfiguration("/api/**",cors);

        http
                .cors(config -> config.configurationSource(corsSource))
                .csrf(config -> config.csrfTokenRepository(csrf)
                    .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                    .requireCsrfProtectionMatcher(AuthOriginFilter.COOKIE_MUTATION))
                .addFilterBefore(new AuthOriginFilter(properties),CsrfFilter.class)

                .formLogin(AbstractHttpConfigurer::disable)

                .httpBasic(AbstractHttpConfigurer::disable)

                .sessionManagement(session ->
                        session.sessionCreationPolicy(
                                SessionCreationPolicy.STATELESS
                        )
                )

                .authorizeHttpRequests(auth -> auth

                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/auth/register",
                                "/api/auth/login", "/api/auth/refresh", "/api/auth/logout"
                        ).permitAll()

                        .requestMatchers(HttpMethod.GET,"/api/auth/csrf").permitAll()

                        .requestMatchers(
                                HttpMethod.GET,
                                "/actuator/health"
                        ).permitAll()

                        .requestMatchers(HttpMethod.GET,
                                "/actuator/health/**", "/actuator/info", "/actuator/metrics",
                                "/actuator/metrics/**", "/actuator/prometheus").hasRole("ADMIN")

                        .requestMatchers(
                                "/api/users/me"
                        ).authenticated()

                        .requestMatchers(
                                "/api/admin/**"
                        ).hasRole("ADMIN")

                        .requestMatchers(
                                "/api/accounts/**",
                                "/api/payments/**"
                        ).hasRole("CUSTOMER")

                        .anyRequest().denyAll()
                )

                .oauth2ResourceServer(oauth2 ->
                        oauth2.jwt(jwt ->
                                jwt.jwtAuthenticationConverter(
                                        jwtAuthenticationConverter
                                )
                        )
                );

        return http.build();
    }
}