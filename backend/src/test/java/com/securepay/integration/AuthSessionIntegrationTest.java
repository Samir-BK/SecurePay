package com.securepay.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.time.Instant;
import java.util.UUID;
import java.util.List;
import java.util.concurrent.*;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockCookie;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import com.jayway.jsonpath.JsonPath;
import com.securepay.entity.User;
import com.securepay.repository.UserRepository;

@AutoConfigureMockMvc
class AuthSessionIntegrationTest extends AbstractIntegrationTest {
    private static final String ORIGIN="http://localhost:5173";
    private static final String PASSWORD="Session-test-password-9!";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder encoder;
    @Autowired JwtDecoder decoder;
    User user;
    record Browser(String access,Cookie refresh,Cookie csrf,String nonce,UUID sid) {}
    @BeforeEach void fixture(){
        user=users.saveAndFlush(new User("Session","Test",UUID.randomUUID()+"@example.test",encoder.encode(PASSWORD)));
    }
    private String body(){return "{\"email\":\""+user.getEmail()+"\",\"password\":\""+PASSWORD+"\"}";}
    private Cookie cookie(MockHttpServletResponse response,String name){
        String header=response.getHeaders("Set-Cookie").stream().filter(s->s.startsWith(name+"=")).findFirst().orElseThrow();
        var parsed=MockCookie.parse(header);return new Cookie(parsed.getName(),parsed.getValue());
    }
    private MockHttpServletRequestBuilder auth(String path,Browser b){
        return post("/api/auth/"+path).header("Origin",ORIGIN).header("X-CSRF-TOKEN",b.nonce())
            .cookie(b.csrf(),b.refresh());
    }
    private Browser login(Cookie previous) throws Exception {
        var bootstrap=mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk()).andReturn().getResponse();
        Cookie csrf=cookie(bootstrap,"securepay_csrf");String nonce=JsonPath.read(bootstrap.getContentAsString(),"$.token");
        var request=post("/api/auth/login").header("Origin",ORIGIN).header("X-CSRF-TOKEN",nonce)
            .cookie(csrf).contentType(MediaType.APPLICATION_JSON).content(body());
        if(previous!=null) request.cookie(previous);
        var response=mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse();
        String access=JsonPath.read(response.getContentAsString(),"$.accessToken");
        assertThat(response.getContentAsString()).doesNotContain("refreshToken","token_hash");
        return new Browser(access,cookie(response,"securepay_refresh"),csrf,nonce,UUID.fromString(decoder.decode(access).getClaimAsString("sid")));
    }
    private void profile(String token,int code) throws Exception {
        mvc.perform(get("/api/users/me").header("Authorization","Bearer "+token)).andExpect(status().is(code));
    }
    @Test void migrationStoresOnlyHashesAndSecureCookiesAndPersistedSession() throws Exception {
        Browser b=login(null);profile(b.access(),200);
        assertThat(jdbc.queryForObject("SELECT version::int FROM flyway_schema_history WHERE success AND version='11'",Integer.class)).isEqualTo(11);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_sessions WHERE id=? AND user_id=?",Integer.class,b.sid(),user.getId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT octet_length(token_hash) FROM auth_refresh_tokens WHERE session_id=?",Integer.class,b.sid())).isEqualTo(32);
        assertThat(jdbc.queryForObject("SELECT encode(token_hash,'hex') FROM auth_refresh_tokens WHERE session_id=?",String.class,b.sid())).doesNotContain(b.refresh().getValue());
        var response=mvc.perform(auth("refresh",b)).andExpect(status().isOk()).andReturn().getResponse();
        assertThat(response.getHeaders("Set-Cookie").stream().filter(s->s.startsWith("securepay_refresh=")).findFirst().orElseThrow())
            .contains("Secure","HttpOnly","SameSite=Strict","Path=/api/auth");
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
    }
    @Test void rotationPreservesSessionAndReuseDurablyRevokesAllItsAccessTokens() throws Exception {
        Browser b=login(null);
        var rotated=mvc.perform(auth("refresh",b).header("X-Session-Id",b.sid())).andExpect(status().isOk()).andReturn().getResponse();
        String next=JsonPath.read(rotated.getContentAsString(),"$.accessToken");
        assertThat(cookie(rotated,"securepay_refresh").getValue()).isNotEqualTo(b.refresh().getValue());
        assertThat(decoder.decode(next).getClaimAsString("sid")).isEqualTo(b.sid().toString());
        profile(b.access(),200);profile(next,200);
        mvc.perform(auth("refresh",b)).andExpect(status().isUnauthorized()).andExpect(header().doesNotExist("Set-Cookie"));
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM auth_sessions WHERE id=?",Boolean.class,b.sid())).isTrue();
        profile(b.access(),401);profile(next,401);
    }
    @Test void logoutRevokesImmediatelyClearsCookieAndIsIdempotent() throws Exception {
        Browser b=login(null);
        for(int i=0;i<2;i++) mvc.perform(auth("logout",b).header("X-Session-Id",b.sid())).andExpect(status().isNoContent())
            .andExpect(header().string("Set-Cookie",org.hamcrest.Matchers.containsString("Max-Age=0")));
        profile(b.access(),401);mvc.perform(auth("refresh",b)).andExpect(status().isUnauthorized());
    }
    @Test void cookieAloneCannotAuthorizeFinancialEndpoints() throws Exception {
        Browser b=login(null);
        mvc.perform(post("/api/accounts").cookie(b.refresh())).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/fraud-reviews").cookie(b.refresh())).andExpect(status().isUnauthorized());
    }
    @Test void cookieActionsRequireCsrfAndOriginCannotBeSpoofedByAnotherSite() throws Exception {
        Browser b=login(null);
        for(String path:List.of("refresh","logout")) {
            mvc.perform(post("/api/auth/"+path).cookie(b.refresh())).andExpect(status().isForbidden());
            mvc.perform(auth(path,b).header("X-CSRF-TOKEN","wrong")).andExpect(status().isForbidden());
            mvc.perform(auth(path,b).header("Origin","https://untrusted.example")).andExpect(status().isForbidden());
        }
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body())).andExpect(status().isForbidden());
        profile(b.access(),200);
    }
    @Test void simultaneousRefreshHasOneWinnerAndDetectedReuseCannotLeaveUsableCredentials() throws Exception {
        Browser b=login(null);var pool=Executors.newFixedThreadPool(2);
        try {
            var gate=new CountDownLatch(1);
            Callable<MockHttpServletResponse> task=()->{gate.await();return mvc.perform(auth("refresh",b)).andReturn().getResponse();};
            var a=pool.submit(task);var c=pool.submit(task);gate.countDown();
            var responses=List.of(a.get(15,TimeUnit.SECONDS),c.get(15,TimeUnit.SECONDS));
            assertThat(responses.stream().map(MockHttpServletResponse::getStatus).sorted()).containsExactly(200,401);
            for(var response:responses) if(response.getStatus()==200) profile(JsonPath.read(response.getContentAsString(),"$.accessToken"),401);
            profile(b.access(),401);
        } finally {pool.shutdownNow();}
    }
    @Test void loginReplacesOnlyPresentedBrowserSessionAndOldReplayCannotClearNewCookie() throws Exception {
        Browser a=login(null),otherDevice=login(null),b=login(a.refresh());
        profile(a.access(),401);profile(b.access(),200);profile(otherDevice.access(),200);
        mvc.perform(auth("refresh",a)).andExpect(status().isUnauthorized()).andExpect(header().doesNotExist("Set-Cookie"));
        profile(b.access(),200);
    }
    @Test void mismatchedExpectedSessionCannotRotateOrLogoutAnotherSession() throws Exception {
        Browser a=login(null),b=login(null);
        for(String action:List.of("refresh","logout")) mvc.perform(auth(action,b).header("X-Session-Id",a.sid()))
            .andExpect(status().isUnauthorized()).andExpect(header().doesNotExist("Set-Cookie"));
        profile(a.access(),200);profile(b.access(),200);
    }
    @ParameterizedTest @ValueSource(strings={"idle","absolute"})
    void expiredSessionCannotUseStillSignedAccessOrRefresh(String expiry) throws Exception {
        Browser b=login(null);
        jdbc.update("UPDATE auth_sessions SET created_at=clock_timestamp()-interval '10 days', idle_expires_at=clock_timestamp()-interval '2 seconds', absolute_expires_at=clock_timestamp()+interval '1 day' WHERE id=?",b.sid());
        if(expiry.equals("absolute")) jdbc.update("UPDATE auth_sessions SET absolute_expires_at=clock_timestamp()-interval '1 second' WHERE id=?",b.sid());
        profile(b.access(),401);mvc.perform(auth("refresh",b)).andExpect(status().isUnauthorized());
    }
    @ParameterizedTest @ValueSource(strings={"SUSPENDED","DISABLED","ADMIN"})
    void eligibilityAndRoleChangesRequireFreshAuthentication(String change) throws Exception {
        Browser b=login(null);
        if(change.equals("ADMIN")) jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?",user.getId());
        else jdbc.update("UPDATE users SET status=? WHERE id=?",change,user.getId());
        profile(b.access(),401);mvc.perform(auth("refresh",b)).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM auth_sessions WHERE id=?",Boolean.class,b.sid())).isTrue();
    }
    @Test void logoutRacingRefreshNeverResurrectsASession() throws Exception {
        Browser b=login(null);var pool=Executors.newFixedThreadPool(2);
        try {
            var gate=new CountDownLatch(1);
            var a=pool.submit(()->{gate.await();return mvc.perform(auth("refresh",b)).andReturn().getResponse();});
            var c=pool.submit(()->{gate.await();return mvc.perform(auth("logout",b)).andReturn().getResponse();});gate.countDown();
            var refreshed=a.get(15,TimeUnit.SECONDS);assertThat(c.get(15,TimeUnit.SECONDS).getStatus()).isEqualTo(204);
            assertThat(refreshed.getStatus()).isIn(200,401);
            if(refreshed.getStatus()==200) profile(JsonPath.read(refreshed.getContentAsString(),"$.accessToken"),401);
            profile(b.access(),401);
        } finally {pool.shutdownNow();}
    }
    @Test void databaseFailureRollsBackConsumptionAndLeavesOriginalRefreshRecoverable() throws Exception {
        Browser b=login(null);
        jdbc.execute("CREATE FUNCTION reject_auth_rotation() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test-only unavailable'; END $$");
        jdbc.execute("CREATE TRIGGER reject_auth_rotation BEFORE INSERT ON auth_refresh_tokens FOR EACH ROW EXECUTE FUNCTION reject_auth_rotation()");
        try {
            mvc.perform(auth("refresh",b)).andExpect(status().isServiceUnavailable());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_refresh_tokens WHERE session_id=? AND consumed_at IS NULL",Integer.class,b.sid())).isEqualTo(1);
            profile(b.access(),200);
        } finally {
            jdbc.execute("DROP TRIGGER reject_auth_rotation ON auth_refresh_tokens");
            jdbc.execute("DROP FUNCTION reject_auth_rotation()");
        }
        mvc.perform(auth("refresh",b)).andExpect(status().isOk());
    }

    @Test void upgradesExistingV10IdentityAndZeroBalanceAccountWithoutRewritingFinancialData() {
        String schema="auth_upgrade_"+UUID.randomUUID().toString().replace("-", "");
        var baseline=org.flywaydb.core.Flyway.configure().dataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword())
            .schemas(schema).defaultSchema(schema).locations("classpath:db/migration").target("10").load();
        try {
            baseline.migrate();
            var dataSource=new org.springframework.jdbc.datasource.DriverManagerDataSource(postgres.getJdbcUrl()+"&currentSchema="+schema,postgres.getUsername(),postgres.getPassword());
            var upgrade=new JdbcTemplate(dataSource);
            UUID owner=UUID.randomUUID(),account=UUID.randomUUID();
            upgrade.update("INSERT INTO users(id,first_name,last_name,email,password_hash) VALUES (?,'Upgrade','Test',?,'unused-test-fixture')",owner,owner+"@example.test");
            upgrade.update("INSERT INTO bank_accounts(id,user_id,account_number) VALUES (?,?,'12345678901234567890')",account,owner);
            upgrade.update("INSERT INTO ledger_accounts(code,bank_account_id,kind) VALUES (?,?,'CUSTOMER_LIABILITY')","CUSTOMER_"+account,account);
            var migrated=org.flywaydb.core.Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).target("11").load();
            assertThat(migrated.migrate().migrationsExecuted).isEqualTo(1);
            migrated.validate();
            assertThat(upgrade.queryForObject("SELECT user_id FROM bank_accounts WHERE id=?",UUID.class,account)).isEqualTo(owner);
            assertThat(upgrade.queryForObject("SELECT balance FROM bank_accounts WHERE id=?",java.math.BigDecimal.class,account)).isEqualByComparingTo("0.00");
            assertThat(upgrade.queryForObject("SELECT count(*) FROM ledger_accounts",Integer.class)).isEqualTo(2);
            assertThat(upgrade.queryForObject("SELECT count(*) FROM auth_sessions",Integer.class)).isZero();
            assertThat(upgrade.queryForObject("SELECT count(*) FROM payments",Integer.class)).isZero();
        } finally {jdbc.execute("DROP SCHEMA IF EXISTS "+schema+" CASCADE");}
    }

    @Test void encodedCookieMutationPathsCannotBypassCsrfProtection() throws Exception {
        Browser b=login(null);
        for (String path : List.of("/api/auth/%72efresh", "/api/auth/%6cogout")) {
            mvc.perform(post(java.net.URI.create(path)).cookie(b.refresh()))
                .andExpect(status().isForbidden());
        }
        profile(b.access(),200);
    }

    @Test void invalidSingleCsrfTokenIsRejectedWithoutRelyingOnDuplicateHeaderChecks() throws Exception {
        Browser b=login(null);
        mvc.perform(post("/api/auth/refresh").cookie(b.csrf(),b.refresh())
                .header("Origin",ORIGIN).header("X-CSRF-TOKEN","incorrect"))
            .andExpect(status().isForbidden());
        profile(b.access(),200);
    }

}
