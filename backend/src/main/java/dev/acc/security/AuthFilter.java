package dev.acc.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;

/** Bearer-token auth for /api/**. `access_token` query param is accepted only for the SSE stream (EventSource cannot set headers). */
@Component
public class AuthFilter extends OncePerRequestFilter {
    private final TokenService tokens;
    private final ObjectMapper om;

    public AuthFilter(TokenService tokens, ObjectMapper om) {
        this.tokens = tokens;
        this.om = om;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        String p = req.getRequestURI();
        return !p.startsWith("/api/") || p.equals("/api/v1/health");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String token = null;
        String h = req.getHeader("Authorization");
        if (h != null && h.regionMatches(true, 0, "Bearer ", 0, 7)) token = h.substring(7).trim();
        if (token == null && req.getRequestURI().equals("/api/v1/stream")) token = req.getParameter("access_token");
        Optional<Principal> p = tokens.authenticate(token);
        if (p.isEmpty()) {
            res.setStatus(401);
            res.setContentType("application/json");
            om.writeValue(res.getOutputStream(), Map.of("error", Map.of("code", "UNAUTHORIZED", "message", "Missing or invalid token")));
            return;
        }
        Auth.set(p.get());
        try {
            chain.doFilter(req, res);
        } finally {
            Auth.clear();
        }
    }
}
