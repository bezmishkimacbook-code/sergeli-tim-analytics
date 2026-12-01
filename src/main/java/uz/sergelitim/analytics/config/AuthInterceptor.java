package uz.sergelitim.analytics.config;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import uz.sergelitim.analytics.service.AuthService;

@Component
public class AuthInterceptor implements HandlerInterceptor {

    private final AuthService authService;

    public AuthInterceptor(AuthService authService) {
        this.authService = authService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String uri = request.getRequestURI();

        // Allow authentication, health check, error, and logo
        if (uri.startsWith("/api/auth/") || uri.equals("/api/health") || uri.equals("/error") || uri.startsWith("/logo.webp")) {
            return true;
        }

        // For /api/admin/ endpoints, require Admin privilege
        if (uri.startsWith("/api/admin/")) {
            String token = extractToken(request);
            if (token != null && authService.isAdmin(token)) {
                return true;
            }
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"error\":\"Kirish taqiqlangan! Faqat Bosh analitik (Jahongir To'xtayev) uchun ruxsat berilgan.\",\"forbidden\":true}");
            return false;
        }

        // For all other /api/ endpoints, require valid auth token
        if (uri.startsWith("/api/")) {
            String token = extractToken(request);
            if (token != null && authService.validateToken(token)) {
                return true;
            }

            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"error\":\"Kirish taqiqlangan! Iltimos, tizimga kiring.\",\"unauthorized\":true}");
            return false;
        }

        return true;
    }

    private String extractToken(HttpServletRequest request) {
        String authHeader = request.getHeader("Authorization");
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            return authHeader.substring(7).trim();
        }
        if (request.getCookies() != null) {
            for (Cookie c : request.getCookies()) {
                if ("SERGELI_AUTH_TOKEN".equals(c.getName())) {
                    return c.getValue();
                }
            }
        }
        return null;
    }
}
