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
import com.securepay.security.ApiErrorWriter;
import com.securepay.security.ApiSecurityFilter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;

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
            HttpSecurity http,AuthSessionProperties properties, ApiSecurityProperties limits, ApiErrorWriter errors) throws Exception {

        CookieCsrfTokenRepository csrf=new CookieCsrfTokenRepository();
        csrf.setCookieName("securepay_csrf");csrf.setHeaderName("X-CSRF-TOKEN");
        csrf.setCookieCustomizer(cookie -> cookie.path("/api/auth").httpOnly(true).secure(properties.secureCookie()).sameSite("Strict"));
        CorsConfiguration cors=new CorsConfiguration();
        cors.setAllowedOrigins(List.copyOf(properties.origins()));cors.setAllowCredentials(true);
        cors.setAllowedMethods(List.of("GET","POST","OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization","Content-Type","X-CSRF-TOKEN","X-Session-Id","Idempotency-Key","X-Correlation-ID"));
        cors.setExposedHeaders(List.of("Location","Idempotent-Replay","Retry-After","X-Correlation-ID"));
        UrlBasedCorsConfigurationSource corsSource=new UrlBasedCorsConfigurationSource();
        corsSource.registerCorsConfiguration("/api/**",cors);

        http
                .cors(config -> config.configurationSource(corsSource))
                .csrf(config -> config.csrfTokenRepository(csrf)
                    .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                    .requireCsrfProtectionMatcher(AuthOriginFilter.COOKIE_MUTATION))
                .addFilterBefore(new AuthOriginFilter(properties, errors),CsrfFilter.class)
                .addFilterBefore(new ApiSecurityFilter(limits, errors, false), BearerTokenAuthenticationFilter.class)
                .addFilterAfter(new ApiSecurityFilter(limits, errors, true), BearerTokenAuthenticationFilter.class)
                .headers(headers -> headers
                    .contentSecurityPolicy(csp -> csp.policyDirectives("default-src 'none'; frame-ancestors 'none'; base-uri 'none'"))
                    .referrerPolicy(policy -> policy.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
                    .addHeaderWriter(new StaticHeadersWriter("Permissions-Policy", "camera=(), microphone=(), geolocation=()")))
                .exceptionHandling(exceptions -> exceptions
                    .authenticationEntryPoint((req,res,ex) -> { res.setHeader("WWW-Authenticate", "Bearer"); errors.write(req,res,401,"Authentication required"); })
                    .accessDeniedHandler((req,res,ex) -> errors.write(req,res,403,"Access denied")))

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

                .oauth2ResourceServer(oauth2 -> oauth2
                        .authenticationEntryPoint((req,res,ex) -> { res.setHeader("WWW-Authenticate", "Bearer"); errors.write(req,res,401,"Authentication required"); })
                        .accessDeniedHandler((req,res,ex) -> errors.write(req,res,403,"Access denied"))
                        .jwt(jwt ->
                                jwt.jwtAuthenticationConverter(
                                        jwtAuthenticationConverter
                                )
                        )
                );

        return http.build();
    }
}