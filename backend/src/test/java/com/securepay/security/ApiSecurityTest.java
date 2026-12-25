package com.securepay.security;

import static org.junit.jupiter.api.Assertions.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import tools.jackson.databind.json.JsonMapper;
import com.securepay.config.ApiSecurityProperties;

class ApiSecurityTest {
    @Test void boundedWindowsRecoverWithoutEvictingLiveBudgets() {
        var now = new AtomicLong(-1000);
        var limiter = new ApiRateLimiter(2,60000,now::get);
        assertEquals(0,limiter.acquire("a",1)); assertTrue(limiter.acquire("a",1)>0);
        assertEquals(0,limiter.acquire("b",1)); assertTrue(limiter.acquire("c",1)>0);
        now.addAndGet(60000);
        assertEquals(0,limiter.acquire("c",1)); assertEquals(0,limiter.acquire("a",1));
    }
    @Test void concurrentRequestsCannotExceedTheWindow() throws Exception {
        var limiter = new ApiRateLimiter(10,60000,() -> 0);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var results = pool.invokeAll(java.util.stream.IntStream.range(0,50)
                .mapToObj(i -> (java.util.concurrent.Callable<Boolean>) () -> limiter.acquire("actor",5)==0).toList());
            int accepted=0; for(var result:results) if(result.get(2,TimeUnit.SECONDS)) accepted++;
            assertEquals(5,accepted);
        }
    }
    private ApiSecurityProperties properties() { return new ApiSecurityProperties(2,10,1,1024,10); }
    private ApiSecurityFilter filter(ApiSecurityProperties limits, boolean actor) {
        return new ApiSecurityFilter(limits,new ApiErrorWriter(JsonMapper.builder().build()),actor);
    }
    @Test void authThrottlingReturnsSafeJsonAndIgnoresSpoofedForwardedIdentity() throws Exception {
        var filter=filter(properties(),false);
        for(int i=0;i<3;i++) {
            var req=new MockHttpServletRequest("POST","/api/auth/login");req.setRemoteAddr("127.0.0.1");
            req.addHeader("X-Forwarded-For","attacker-"+i);
            var res=new MockHttpServletResponse();filter.doFilter(req,res,new MockFilterChain());
            if(i==2) { assertEquals(429,res.getStatus());assertNotNull(res.getHeader("Retry-After"));
                assertFalse(res.getContentAsString().contains("attacker")); assertEquals("no-store",res.getHeader("Cache-Control")); }
            else assertEquals(200,res.getStatus());
        }
    }
    @Test void rateLimitsSensitiveOperationsByAuthenticatedActorAcrossAddresses() throws Exception {
        var filter=filter(properties(),true);
        var jwt=Jwt.withTokenValue("test-only").header("alg","HS256").subject("actor").build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
        try {
            for(int i=0;i<2;i++) {
                var req=new MockHttpServletRequest("POST","/api/payments/transfers");req.setRemoteAddr("different-"+i);
                var res=new MockHttpServletResponse();filter.doFilter(req,res,new MockFilterChain());
                assertEquals(i==0?200:429,res.getStatus());
            }
        } finally {SecurityContextHolder.clearContext();}
    }
    @Test void boundsUnknownLengthBodiesBeforeControllersAndPreservesAcceptedJson() throws Exception {
        var filter=filter(properties(),false);
        var req=new MockHttpServletRequest("POST","/api/auth/register") { @Override public long getContentLengthLong() {return -1;} };req.setContent(new byte[1025]);
        var res=new MockHttpServletResponse();filter.doFilter(req,res,new MockFilterChain());assertEquals(413,res.getStatus());
        var ok=new MockHttpServletRequest("POST","/api/accounts");ok.setContent("{}".getBytes());
        var chain=new MockFilterChain();filter.doFilter(ok,new MockHttpServletResponse(),chain);
        assertEquals("{}",new String(chain.getRequest().getInputStream().readAllBytes()));
    }
    @Test void invalidLimitsCannotDisableProtection() {
        assertThrows(IllegalArgumentException.class,()->new ApiSecurityProperties(0,10,10,1024,10));
    }
    @Test void encodedMvcPathsCannotBypassAuthenticationRateBudgets() throws Exception {
        var filter=filter(properties(),false);
        for(int i=0;i<3;i++) {
            var req=new MockHttpServletRequest("POST",i==1?"/%61pi/%61uth/login":"/api/auth/login");
            var response=new MockHttpServletResponse();filter.doFilter(req,response,new MockFilterChain());
            assertEquals(i<2?200:429,response.getStatus());
        }
    }

}
