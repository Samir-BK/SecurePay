package com.securepay.integration;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.junit.jupiter.api.Assertions.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.http.MediaType;
import java.util.concurrent.*;

@AutoConfigureMockMvc
class ApiHardeningIntegrationTest extends AbstractIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired tools.jackson.databind.ObjectMapper json;
    private String registration(String email) {return "{\"firstName\":\"Api\",\"lastName\":\"Test\",\"email\":\""+email+"\",\"password\":\"Isolated-test-password!\"}";}
    @Test void authenticationFailuresAndHeadersAreConsistentAndSanitized() throws Exception {
        for(String bearer:new String[]{"","Bearer invalid-token"}) {
            mvc.perform(get("/api/accounts").header("Authorization",bearer).secure(true))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Authentication required"))
                .andExpect(header().string("WWW-Authenticate","Bearer"))
                .andExpect(header().string("Referrer-Policy","no-referrer"))
                .andExpect(header().exists("Strict-Transport-Security"))
                .andExpect(header().exists("Content-Security-Policy"));
        }
        mvc.perform(post("/api/auth/refresh")).andExpect(status().isForbidden()).andExpect(jsonPath("$.status").value(403));
    }
    @Test void corsAllowsOnlyExplicitCredentialedOrigins() throws Exception {
        mvc.perform(options("/api/auth/refresh").header("Origin","http://localhost:5173").header("Access-Control-Request-Method","POST")
            .header("Access-Control-Request-Headers","X-CSRF-TOKEN"))
            .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin","http://localhost:5173"))
            .andExpect(header().string("Access-Control-Allow-Credentials","true"));
        mvc.perform(options("/api/auth/refresh").header("Origin","https://untrusted.example").header("Access-Control-Request-Method","POST"))
            .andExpect(status().isForbidden());
    }
    @Test void strictJsonRejectsRoleInjectionDuplicateKeysAndOversizedBodies() throws Exception {
        String normal=registration(UUID.randomUUID()+"@example.test");
        for(String body:new String[]{normal.substring(0,normal.length()-1)+",\"role\":\"ADMIN\"}",normal.replace("\"firstName\":\"Api\"","\"firstName\":\"Api\",\"firstName\":\"Other\"")}) {
            mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content("x".repeat(65537))).andExpect(status().isPayloadTooLarge());
    }
    @Test void concurrentDuplicateRegistrationHasStableConflictResponse() throws Exception {
        String body=registration(UUID.randomUUID()+"@example.test");
        try(var pool=Executors.newFixedThreadPool(2)) {
            var start=new CountDownLatch(1);
            Callable<Integer> request=()->{start.await();return mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse().getStatus();};
            var a=pool.submit(request);var b=pool.submit(request);start.countDown();
            var statuses=java.util.stream.Stream.of(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS)).sorted().toList();
            assertEquals(java.util.List.of(201,409),statuses);
        }
    }
    @Test void activeJsonParserRejectsExcessiveDepthStringsAndNumberWork() {
        assertThrows(tools.jackson.core.JacksonException.class,()->json.readTree("[".repeat(33)+"0"+"]".repeat(33)));
        assertThrows(tools.jackson.core.JacksonException.class,()->json.readTree("1".repeat(129)));
        assertThrows(tools.jackson.core.JacksonException.class,()->json.readTree("\""+"x".repeat(8193)+"\""));
        assertDoesNotThrow(()->json.readTree("[".repeat(10)+"1"+"]".repeat(10)));
    }

}
