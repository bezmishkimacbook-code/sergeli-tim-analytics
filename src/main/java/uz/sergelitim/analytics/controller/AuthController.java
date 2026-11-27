package uz.sergelitim.analytics.controller;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uz.sergelitim.analytics.service.AuthService;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    public record LoginRequest(String username, String password, Boolean rememberMe) {}
    public record ChangePasswordRequest(String oldPassword, String newPassword) {}

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody LoginRequest req, HttpServletRequest request, HttpServletResponse response) {
        try {
            String clientIp = getClientIp(request);
            boolean rem = req.rememberMe() != null && req.rememberMe();
            Map<String, Object> result = authService.login(req.username(), req.password(), rem, clientIp);
            String token = (String) result.get("token");

            Cookie cookie = new Cookie("SERGELI_AUTH_TOKEN", token);
            cookie.setPath("/");
            cookie.setHttpOnly(true);
            cookie.setMaxAge(rem ? (30 * 24 * 60 * 60) : (24 * 60 * 60));
            response.addCookie(cookie);

            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "token", token,
                    "isAdmin", result.get("isAdmin"),
                    "user", result.get("user")
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("success", false, "error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("success", false, "error", e.getMessage()));
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("success", false, "error", "Server xatosi"));
        }
    }

    @PostMapping("/logout")
    public ResponseEntity<?> logout(HttpServletRequest request, HttpServletResponse response) {
        String token = extractToken(request);
        if (token != null) {
            authService.logout(token);
        }
        Cookie cookie = new Cookie("SERGELI_AUTH_TOKEN", "");
        cookie.setPath("/");
        cookie.setHttpOnly(true);
        cookie.setMaxAge(0);
        response.addCookie(cookie);

        return ResponseEntity.ok(Map.of("success", true, "message", "Muvaffaqiyatli chiqildi"));
    }

    @GetMapping("/status")
    public ResponseEntity<?> checkStatus(HttpServletRequest request) {
        String token = extractToken(request);
        AuthService.SessionInfo s = authService.getSession(token);
        if (s != null) {
            return ResponseEntity.ok(Map.of(
                    "authenticated", true,
                    "isAdmin", s.isAdmin(),
                    "user", Map.of(
                            "id", s.userId(),
                            "username", s.username(),
                            "fullName", s.fullName(),
                            "roleId", s.roleId() != null ? s.roleId() : 0,
                            "roleName", s.roleName() != null ? s.roleName() : ""
                    )
            ));
        }
        return ResponseEntity.ok(Map.of("authenticated", false));
    }

    @PostMapping("/change-password")
    public ResponseEntity<?> changePassword(@RequestBody ChangePasswordRequest req, HttpServletRequest request) {
        try {
            String token = extractToken(request);
            AuthService.SessionInfo s = authService.getSession(token);
            if (s == null) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("success", false, "error", "Kirish talab qilinadi!"));
            }
            authService.changePassword(s.userId(), req.oldPassword(), req.newPassword(), getClientIp(request));
            return ResponseEntity.ok(Map.of("success", true, "message", "Parol muvaffaqiyatli o'zgartirildi!"));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", e.getMessage()));
        }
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

    private String getClientIp(HttpServletRequest request) {
        String xf = request.getHeader("X-Forwarded-For");
        if (xf != null && !xf.isBlank()) {
            return xf.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
