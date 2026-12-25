package com.securepay.security;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import com.securepay.dto.response.ErrorResponse;

@Component
public class ApiErrorWriter {
    private final ObjectMapper json;
    public ApiErrorWriter(ObjectMapper json) { this.json = json; }
    public void write(HttpServletRequest request, HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setHeader("Cache-Control", "no-store");
        json.writeValue(response.getOutputStream(), new ErrorResponse(Instant.now(), status,
                HttpStatus.valueOf(status).getReasonPhrase(), message, request.getRequestURI(), Map.of()));
    }
}
