package uz.sergelitim.analytics.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class AuthService {

    @Value("${app.admin.password:jonizz2026!}")
    private String adminPassword;

    private static class FailedAttempt {
        int count;
        long lastAttemptTime;
        long blockedUntil;
    }

    private final Map<String, Long> activeSessions = new ConcurrentHashMap<>();
    private final Map<String, FailedAttempt> ipAttempts = new ConcurrentHashMap<>();
    private final SecureRandom secureRandom = new SecureRandom();

    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final long BLOCK_DURATION_MS = 15 * 60 * 1000L; // 15 mins
    private static final long SESSION_DURATION_MS = 30L * 24 * 60 * 60 * 1000L; // 30 days

    @PostConstruct
    public void init() {
        String envPass = System.getenv("ADMIN_PASSWORD");
        if (envPass != null && !envPass.isBlank()) {
            this.adminPassword = envPass.trim();
        }
    }

    public synchronized String login(String username, String password, boolean rememberMe, String clientIp) {
        cleanExpiredSessions();
        checkIpBlocked(clientIp);

        String u = username != null ? username.trim().toLowerCase() : "";
        boolean isUserValid = u.equals("jonizz_dev") || u.equals("admin") || u.equals("jahongir") || u.equals("bosh_analitik");
        boolean isPassValid = password != null && password.equals(adminPassword);

        if (!isUserValid || !isPassValid) {
            registerFailedAttempt(clientIp);
            throw new IllegalArgumentException("Foydalanuvchi nomi yoki maxfiy parol noto'g'ri!");
        }

        // Reset failed attempts on success
        ipAttempts.remove(clientIp);

        // Generate strong secure token
        byte[] randomBytes = new byte[32];
        secureRandom.nextBytes(randomBytes);
        String token = "STIM_" + Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);

        long duration = rememberMe ? SESSION_DURATION_MS : (24 * 60 * 60 * 1000L);
        activeSessions.put(token, System.currentTimeMillis() + duration);

        return token;
    }

    public boolean validateToken(String token) {
        if (token == null || token.isBlank()) return false;
        Long expiry = activeSessions.get(token);
        if (expiry == null) return false;
        if (System.currentTimeMillis() > expiry) {
            activeSessions.remove(token);
            return false;
        }
        return true;
    }

    public void logout(String token) {
        if (token != null) {
            activeSessions.remove(token);
        }
    }

    public synchronized void changePassword(String oldPass, String newPass, String clientIp) {
        if (!this.adminPassword.equals(oldPass)) {
            registerFailedAttempt(clientIp);
            throw new IllegalArgumentException("Amaldagi parol noto'g'ri!");
        }
        if (newPass == null || newPass.trim().length() < 6) {
            throw new IllegalArgumentException("Yangi parol kamida 6 ta belgidan iborat bo'lishi kerak!");
        }
        this.adminPassword = newPass.trim();
        // Invalidate other sessions
        activeSessions.clear();
    }

    private void checkIpBlocked(String clientIp) {
        if (clientIp == null) return;
        FailedAttempt fa = ipAttempts.get(clientIp);
        if (fa != null && fa.blockedUntil > System.currentTimeMillis()) {
            long remainingSec = (fa.blockedUntil - System.currentTimeMillis()) / 1000;
            throw new IllegalStateException("Ko'p marta xato urinishlar! Xavfsizlik tufayli kirish " + remainingSec + " soniyaga bloklandi.");
        }
    }

    private void registerFailedAttempt(String clientIp) {
        if (clientIp == null) return;
        FailedAttempt fa = ipAttempts.computeIfAbsent(clientIp, k -> new FailedAttempt());
        long now = System.currentTimeMillis();
        if (now - fa.lastAttemptTime > 10 * 60 * 1000L) {
            fa.count = 0;
        }
        fa.count++;
        fa.lastAttemptTime = now;
        if (fa.count >= MAX_FAILED_ATTEMPTS) {
            fa.blockedUntil = now + BLOCK_DURATION_MS;
        }
    }

    private void cleanExpiredSessions() {
        long now = System.currentTimeMillis();
        activeSessions.entrySet().removeIf(e -> e.getValue() < now);
    }
}
