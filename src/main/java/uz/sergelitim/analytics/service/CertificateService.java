package uz.sergelitim.analytics.service;

import org.springframework.stereotype.Service;
import uz.sergelitim.analytics.model.Certificate;
import uz.sergelitim.analytics.repository.DatabaseService;

import java.sql.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class CertificateService {

    private final DatabaseService db;
    private static final DateTimeFormatter REVIEW_FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

    public CertificateService(DatabaseService db) {
        this.db = db;
    }

    private Certificate mapRow(ResultSet rs) throws SQLException {
        Certificate c = new Certificate();
        c.setId(rs.getLong("id"));
        c.setStudentId(rs.getLong("student_id"));
        c.setStudentName(rs.getString("student_name"));
        c.setStudentPhone(rs.getString("student_phone"));
        c.setClassCode(rs.getString("class_code"));
        c.setCategory(rs.getString("category"));
        c.setTitle(rs.getString("title"));
        c.setScore(rs.getString("score"));
        c.setIssuer(rs.getString("issuer"));
        c.setIssueDate(rs.getString("issue_date"));
        c.setFileUrl(rs.getString("file_url"));
        boolean verified = rs.getInt("verified") == 1;
        c.setVerified(verified);
        String st = rs.getString("status");
        if (st == null || st.isBlank()) {
            st = verified ? "TASDIQLANGAN" : "KUTILMOQDA";
        }
        c.setStatus(st);
        c.setReviewNote(rs.getString("review_note"));
        c.setReviewedBy(rs.getString("reviewed_by"));
        c.setReviewedAt(rs.getString("reviewed_at"));
        long chatIdVal = rs.getLong("submitted_chat_id");
        c.setSubmittedChatId(rs.wasNull() ? null : chatIdVal);
        c.setQrContent(rs.getString("qr_content"));
        c.setQrDetected(rs.getInt("qr_detected") == 1);
        c.setFileSha256(rs.getString("file_sha256"));
        c.setImagePhash(rs.getString("image_phash"));
        int ts = rs.getInt("trust_score");
        c.setTrustScore(rs.wasNull() ? -1 : ts);
        c.setForensicVerdict(rs.getString("forensic_verdict"));
        c.setForensicSummary(rs.getString("forensic_summary"));
        c.setForensicDetails(rs.getString("forensic_details"));
        c.setSubmittedBy(rs.getString("submitted_by"));
        c.setCreatedAt(rs.getString("created_at"));
        return c;
    }

    private String baseSql() {
        return """
            SELECT cert.*, s.full_name as student_name, s.phone as student_phone, c.code as class_code
            FROM certificates cert
            JOIN students s ON cert.student_id = s.id
            JOIN classes c ON s.class_id = c.id
        """;
    }

    public List<Certificate> getAllCertificates() {
        List<Certificate> list = new ArrayList<>();
        String sql = baseSql() + " ORDER BY cert.id DESC";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) list.add(mapRow(rs));
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public List<Certificate> getVerifiedCertificates() {
        List<Certificate> list = new ArrayList<>();
        String sql = baseSql() + " WHERE cert.verified = 1 ORDER BY cert.id DESC";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) list.add(mapRow(rs));
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public List<Certificate> getPendingCertificates() {
        List<Certificate> list = new ArrayList<>();
        String sql = baseSql() + " WHERE cert.status = 'KUTILMOQDA' OR (cert.verified = 0 AND (cert.status IS NULL OR cert.status = '')) ORDER BY cert.id DESC";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) list.add(mapRow(rs));
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public Certificate getCertificateById(Long id) {
        String sql = baseSql() + " WHERE cert.id = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return mapRow(rs);
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return null;
    }

    public List<Certificate> getCertificatesByStudent(Long studentId) {
        List<Certificate> list = new ArrayList<>();
        String sql = baseSql() + " WHERE cert.student_id = ? ORDER BY cert.issue_date DESC";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, studentId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(mapRow(rs));
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public List<Certificate> getCertificatesByClass(String classCode) {
        List<Certificate> list = new ArrayList<>();
        String sql = baseSql() + " WHERE c.code = ? OR c.legacy_code = ? ORDER BY cert.id DESC";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, classCode);
            ps.setString(2, classCode);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(mapRow(rs));
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public List<Certificate> getCertificatesByChatId(long chatId) {
        List<Certificate> list = new ArrayList<>();
        String sql = baseSql() + " WHERE cert.submitted_chat_id = ? ORDER BY cert.id DESC LIMIT 40";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, chatId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(mapRow(rs));
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public Map<String, Integer> getCategoryStats() {
        Map<String, Integer> map = new HashMap<>();
        String sql = "SELECT category, COUNT(*) as cnt FROM certificates WHERE verified = 1 GROUP BY category";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                map.put(rs.getString("category"), rs.getInt("cnt"));
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return map;
    }

    public Certificate saveCertificate(Certificate c) {
        String normalizedStatus = c.getStatus();
        if (normalizedStatus == null || normalizedStatus.isBlank()) {
            normalizedStatus = c.isVerified() ? "TASDIQLANGAN" : "KUTILMOQDA";
        } else {
            normalizedStatus = normalizedStatus.trim().toUpperCase();
        }
        boolean isVerified = "TASDIQLANGAN".equals(normalizedStatus);
        c.setStatus(normalizedStatus);
        c.setVerified(isVerified);

        if (c.getId() == null) {
            String sql = """
                INSERT INTO certificates
                (student_id, category, title, score, issuer, issue_date, file_url, verified, status, review_note, reviewed_by, reviewed_at, submitted_chat_id, qr_content, qr_detected, file_sha256, image_phash, trust_score, forensic_verdict, forensic_summary, forensic_details, submitted_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, c.getStudentId());
                ps.setString(2, c.getCategory());
                ps.setString(3, c.getTitle());
                ps.setString(4, c.getScore());
                ps.setString(5, c.getIssuer());
                ps.setString(6, c.getIssueDate());
                ps.setString(7, c.getFileUrl() != null ? c.getFileUrl() : "");
                ps.setInt(8, isVerified ? 1 : 0);
                ps.setString(9, normalizedStatus);
                ps.setString(10, c.getReviewNote() != null ? c.getReviewNote() : "");
                ps.setString(11, c.getReviewedBy() != null ? c.getReviewedBy() : "");
                ps.setString(12, c.getReviewedAt() != null ? c.getReviewedAt() : "");
                if (c.getSubmittedChatId() != null) {
                    ps.setLong(13, c.getSubmittedChatId());
                } else {
                    ps.setNull(13, Types.INTEGER);
                }
                ps.setString(14, c.getQrContent() != null ? c.getQrContent() : "");
                ps.setInt(15, c.isQrDetected() ? 1 : 0);
                ps.setString(16, c.getFileSha256() != null ? c.getFileSha256() : "");
                ps.setString(17, c.getImagePhash() != null ? c.getImagePhash() : "");
                ps.setInt(18, c.getTrustScore());
                ps.setString(19, c.getForensicVerdict() != null ? c.getForensicVerdict() : "");
                ps.setString(20, c.getForensicSummary() != null ? c.getForensicSummary() : "");
                ps.setString(21, c.getForensicDetails() != null ? c.getForensicDetails() : "[]");
                ps.setString(22, c.getSubmittedBy() != null ? c.getSubmittedBy() : "Admin");
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (rs.next()) c.setId(rs.getLong(1));
                }
            } catch (SQLException e) {
                e.printStackTrace();
            }
        } else {
            String sql = """
                UPDATE certificates
                SET student_id=?, category=?, title=?, score=?, issuer=?, issue_date=?, file_url=?, verified=?, status=?, review_note=?, reviewed_by=?, reviewed_at=?, qr_content=?, qr_detected=?, file_sha256=?, image_phash=?, trust_score=?, forensic_verdict=?, forensic_summary=?, forensic_details=?
                WHERE id=?
            """;
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, c.getStudentId());
                ps.setString(2, c.getCategory());
                ps.setString(3, c.getTitle());
                ps.setString(4, c.getScore());
                ps.setString(5, c.getIssuer());
                ps.setString(6, c.getIssueDate());
                ps.setString(7, c.getFileUrl() != null ? c.getFileUrl() : "");
                ps.setInt(8, isVerified ? 1 : 0);
                ps.setString(9, normalizedStatus);
                ps.setString(10, c.getReviewNote() != null ? c.getReviewNote() : "");
                ps.setString(11, c.getReviewedBy() != null ? c.getReviewedBy() : "");
                ps.setString(12, c.getReviewedAt() != null ? c.getReviewedAt() : "");
                ps.setString(13, c.getQrContent() != null ? c.getQrContent() : "");
                ps.setInt(14, c.isQrDetected() ? 1 : 0);
                ps.setString(15, c.getFileSha256() != null ? c.getFileSha256() : "");
                ps.setString(16, c.getImagePhash() != null ? c.getImagePhash() : "");
                ps.setInt(17, c.getTrustScore());
                ps.setString(18, c.getForensicVerdict() != null ? c.getForensicVerdict() : "");
                ps.setString(19, c.getForensicSummary() != null ? c.getForensicSummary() : "");
                ps.setString(20, c.getForensicDetails() != null ? c.getForensicDetails() : "[]");
                ps.setLong(21, c.getId());
                ps.executeUpdate();
            } catch (SQLException e) {
                e.printStackTrace();
            }
        }
        return c;
    }

    public Certificate reviewCertificate(Long id, String status, String reviewNote, String reviewedBy) {
        String st = status != null ? status.trim().toUpperCase() : "TASDIQLANGAN";
        if (!"TASDIQLANGAN".equals(st) && !"RAD_ETILGAN".equals(st) && !"KUTILMOQDA".equals(st)) {
            st = "KUTILMOQDA";
        }
        boolean verified = "TASDIQLANGAN".equals(st);
        String nowStr = "KUTILMOQDA".equals(st) ? "" : LocalDateTime.now().format(REVIEW_FMT);
        String note = reviewNote != null ? reviewNote.trim() : "";
        String reviewer = reviewedBy != null && !reviewedBy.isBlank() ? reviewedBy.trim() : "Admin";

        String sql = "UPDATE certificates SET verified=?, status=?, review_note=?, reviewed_by=?, reviewed_at=? WHERE id=?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, verified ? 1 : 0);
            ps.setString(2, st);
            ps.setString(3, note);
            ps.setString(4, "KUTILMOQDA".equals(st) ? "" : reviewer);
            ps.setString(5, nowStr);
            ps.setLong(6, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return getCertificateById(id);
    }

    public List<Certificate> approveAllPending(String reviewedBy) {
        List<Certificate> pending = getPendingCertificates();
        List<Certificate> approved = new ArrayList<>();
        for (Certificate c : pending) {
            // Zero-Trust guard: never bulk-approve suspicious or high-forgery-risk certificates!
            if (c.getTrustScore() < 75) {
                continue;
            }
            Certificate updated = reviewCertificate(c.getId(), "TASDIQLANGAN", "", reviewedBy);
            if (updated != null) approved.add(updated);
        }
        return approved;
    }

    public Certificate updateQrInfo(Long id, boolean detected, String content) {
        String sql = "UPDATE certificates SET qr_detected=?, qr_content=? WHERE id=?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, detected ? 1 : 0);
            ps.setString(2, content != null ? content : "");
            ps.setLong(3, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return getCertificateById(id);
    }

    public Certificate updateForensics(Long id, Certificate c) {
        String sql = """
            UPDATE certificates
            SET qr_detected=?, qr_content=?, file_sha256=?, image_phash=?, trust_score=?, forensic_verdict=?, forensic_summary=?, forensic_details=?
            WHERE id=?
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, c.isQrDetected() ? 1 : 0);
            ps.setString(2, c.getQrContent() != null ? c.getQrContent() : "");
            ps.setString(3, c.getFileSha256() != null ? c.getFileSha256() : "");
            ps.setString(4, c.getImagePhash() != null ? c.getImagePhash() : "");
            ps.setInt(5, c.getTrustScore());
            ps.setString(6, c.getForensicVerdict() != null ? c.getForensicVerdict() : "");
            ps.setString(7, c.getForensicSummary() != null ? c.getForensicSummary() : "");
            ps.setString(8, c.getForensicDetails() != null ? c.getForensicDetails() : "[]");
            ps.setLong(9, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return getCertificateById(id);
    }

    public boolean deleteCertificate(Long id) {
        String sql = "DELETE FROM certificates WHERE id = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            e.printStackTrace();
            return false;
        }
    }
}
