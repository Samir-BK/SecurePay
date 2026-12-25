package com.securepay.security;

import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.core.annotation.Order;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** UUID only: never copy arbitrary request text, URLs, credentials or identity into logs. */
@Component @Order(Ordered.HIGHEST_PRECEDENCE+10)
public class CorrelationFilter extends OncePerRequestFilter {
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,
            FilterChain chain) throws ServletException,IOException {
        var previous=MDC.getCopyOfContextMap();
        String id=request.getHeader("X-Correlation-ID");
        if(id==null || !id.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) id=UUID.randomUUID().toString();
        else id=UUID.fromString(id).toString();
        try {
            MDC.put("request_id",id);MDC.put("correlation_id",id);
            response.setHeader("X-Correlation-ID",id);
            chain.doFilter(request,response);
        } finally {
            LoggerFactory.getLogger(CorrelationFilter.class).atInfo().addKeyValue("operation","http_request")
                .addKeyValue("status",response.getStatus()).log("HTTP request finished");
            if(previous==null) MDC.clear();else MDC.setContextMap(previous);
        }
    }
}
