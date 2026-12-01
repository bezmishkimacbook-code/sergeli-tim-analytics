package uz.sergelitim.analytics.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uz.sergelitim.analytics.model.SystemUser;
import uz.sergelitim.analytics.repository.DatabaseService;
import uz.sergelitim.analytics.service.AuthService;
import uz.sergelitim.analytics.service.RoleService;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final RoleService roleService;
    private final AuthService authService;
    private final DatabaseService db;

    public AdminController(RoleService roleService, AuthService authService, DatabaseService db) {
        this.roleService = roleService;
        this.authService = authService;
        this.db = db;
    }

    private void checkAdmin(HttpServletRequest request) {
        String token = extractToken(request);
        if (!authService.isAdmin(token)) {
            throw new SecurityException("Kirish taqiqlangan! Ushbu amal faqat Bosh analitik (Jahongir To'xtayev) uchun ruxsat etilgan.");
        }
    }

    @GetMapping("/users")
    public ResponseEntity<?> listUsers(HttpServletRequest request) {
        try {
            checkAdmin(request);
            List<SystemUser> users = roleService.getAllUsers();
            // Mask passwords for security
            for (SystemUser u : users) {
                u.setPassword(u.getPassword() != null && !u.getPassword().isBlank() ? "••••••••" : "");
            }
            return ResponseEntity.ok(users);
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/users")
    public ResponseEntity<?> createOrUpdateUser(@RequestBody SystemUser u, HttpServletRequest request) {
        try {
            checkAdmin(request);
            if (u.getUsername() == null || u.getUsername().trim().isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("error", "Foydalanuvchi nomi (Login) bo'sh bo'lishi mumkin emas!"));
            }
            if (u.getFullName() == null || u.getFullName().trim().isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("error", "F.I.SH. kiritilishi shart!"));
            }
            if (u.getId() == null) {
                SystemUser existing = roleService.getUserByUsername(u.getUsername().trim());
                if (existing != null) {
                    return ResponseEntity.badRequest().body(Map.of("error", "Bu login ('" + u.getUsername().trim() + "') allaqachon band! Boshqa login kiriting."));
                }
            }
            if (u.getRoleId() == null) {
                var sardor = roleService.getRoleByName("SARDOR");
                u.setRoleId(sardor != null ? sardor.getId() : 1L);
            }
            SystemUser saved = roleService.saveUser(u);
            if (saved.getId() == null) {
                return ResponseEntity.badRequest().body(Map.of("error", "Akkountni saqlashda xatolik! Login noyob ekanligini tekshiring."));
            }
            saved.setPassword("••••••••");
            return ResponseEntity.ok(Map.of("success", true, "user", saved));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        }
    }

    @DeleteMapping("/users/{id}")
    public ResponseEntity<?> deleteUser(@PathVariable Long id, HttpServletRequest request) {
        try {
            checkAdmin(request);
            if (id == 1L) {
                return ResponseEntity.badRequest().body(Map.of("error", "Bosh analitik (Asosiy administrator) akkountini o'chirib bo'lmaydi!"));
            }
            boolean ok = roleService.deleteUser(id);
            return ResponseEntity.ok(Map.of("success", ok));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        }
    }

    public record AdminResetPasswordRequest(String newPassword) {}
    public record AiSettingsRequest(String geminiApiKey) {}

    @GetMapping("/settings/ai")
    public ResponseEntity<?> getAiSettings(HttpServletRequest request) {
        try {
            checkAdmin(request);
            String key = db.getSetting("gemini_api_key");
            if (key == null || key.isBlank()) {
                key = System.getenv("GEMINI_API_KEY");
            }
            boolean configured = key != null && !key.isBlank();
            String masked = configured && key.length() > 8
                    ? key.substring(0, 4) + "••••••••" + key.substring(key.length() - 4)
                    : (configured ? "••••••••" : "");
            return ResponseEntity.ok(Map.of("configured", configured, "maskedKey", masked));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/settings/ai")
    public ResponseEntity<?> saveAiSettings(@RequestBody AiSettingsRequest req, HttpServletRequest request) {
        try {
            checkAdmin(request);
            String key = req != null && req.geminiApiKey() != null ? req.geminiApiKey().trim() : "";
            db.setSetting("gemini_api_key", key);
            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "configured", !key.isBlank(),
                    "message", key.isBlank() ? "Gemini Vision AI o'chirildi" : "Gemini Vision AI muvaffaqiyatli ulandi!"
            ));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/users/{id}/password")
    public ResponseEntity<?> resetUserPassword(@PathVariable Long id, @RequestBody AdminResetPasswordRequest req, HttpServletRequest request) {
        try {
            checkAdmin(request);
            if (req.newPassword() == null || req.newPassword().trim().length() < 6) {
                return ResponseEntity.badRequest().body(Map.of("error", "Parol kamida 6 ta belgidan iborat bo'lishi kerak!"));
            }
            boolean ok = roleService.updatePassword(id, req.newPassword().trim());
            return ResponseEntity.ok(Map.of("success", ok, "message", "Akkount paroli yangilandi!"));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/users/{id}/toggle")
    public ResponseEntity<?> toggleUser(@PathVariable Long id, HttpServletRequest request) {
        try {
            checkAdmin(request);
            if (id == 1L) {
                return ResponseEntity.badRequest().body(Map.of("error", "Bosh analitik akkountini bloklab bo'lmaydi!"));
            }
            boolean ok = roleService.toggleUserActive(id);
            return ResponseEntity.ok(Map.of("success", ok));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
        }
    }

    private String extractToken(HttpServletRequest request) {
        String authHeader = request.getHeader("Authorization");
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            return authHeader.substring(7).trim();
        }
        if (request.getCookies() != null) {
            for (jakarta.servlet.http.Cookie c : request.getCookies()) {
                if ("SERGELI_AUTH_TOKEN".equals(c.getName())) {
                    return c.getValue();
                }
            }
        }
        return null;
    }
}
