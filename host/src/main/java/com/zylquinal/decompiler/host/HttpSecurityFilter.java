package com.zylquinal.decompiler.host;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

public final class HttpSecurityFilter implements Filter {
    private final String token;
    private final Set<String> allowedOrigins;

    public HttpSecurityFilter(String token) {
        this.token = token;
        this.allowedOrigins = Arrays.stream(System.getenv().getOrDefault("DECOMPILER_HTTP_ORIGINS", "").split(","))
                .map(String::trim)
                .filter(origin -> !origin.isBlank())
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest httpRequest = (HttpServletRequest) request;
        HttpServletResponse httpResponse = (HttpServletResponse) response;
        httpResponse.setHeader("X-Content-Type-Options", "nosniff");
        httpResponse.setHeader("Cache-Control", "no-store");

        String origin = httpRequest.getHeader("Origin");
        if (origin != null && !origin.isBlank() && !allowedOrigins.contains(origin)) {
            httpResponse.sendError(HttpServletResponse.SC_FORBIDDEN, "Origin is not allowed");
            return;
        }
        if (origin != null && !origin.isBlank()) {
            httpResponse.setHeader("Access-Control-Allow-Origin", origin);
            httpResponse.setHeader("Access-Control-Allow-Credentials", "true");
            httpResponse.setHeader("Access-Control-Allow-Headers",
                    "Authorization, Content-Type, Accept, Mcp-Session-Id, Last-Event-Id");
            httpResponse.setHeader("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
            httpResponse.setHeader("Vary", "Origin");
        }
        if ("OPTIONS".equalsIgnoreCase(httpRequest.getMethod())) {
            httpResponse.setStatus(HttpServletResponse.SC_NO_CONTENT);
            return;
        }
        if (token != null && !token.isBlank()) {
            String authorization = httpRequest.getHeader("Authorization");
            String expected = "Bearer " + token;
            if (!expected.equals(authorization)) {
                httpResponse.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Bearer authentication is required");
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
