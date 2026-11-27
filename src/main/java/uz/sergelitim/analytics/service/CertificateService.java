package uz.sergelitim.analytics.service;

import org.springframework.stereotype.Service;
import uz.sergelitim.analytics.model.Certificate;
import uz.sergelitim.analytics.repository.DatabaseService;

import java.sql.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class CertificateService {

    private final DatabaseService db;

    public CertificateService(DatabaseService db) {
        this.db = db;
    }

    private Certificate mapRow(ResultSet rs) throws SQLException {
        Certificate c = new Certificate();
        c.setId(rs.getLong("id"));
        c.setStudentId(rs.getLong("student_id"));
        c.setStudentName(rs.getString("student_name"));
        c.setClassCode(rs.getString("class_code"));
        c.setCategory(rs.getString("category"));
        c.setTitle(rs.getString("title"));
        c.setScore(rs.getString("score"));
        c.setIssuer(rs.getString("issuer"));
        c.setIssueDate(rs.getString("issue_date"));
        c.setFileUrl(rs.getString("file_url"));
        c.setVerified(rs.getInt("verified") == 1);
        c.setSubmittedBy(rs.getString("submitted_by"));
        c.setCreatedAt(rs.getString("created_at"));
        return c;
    }

    private String baseSql() {
        return """
            SELECT cert.*, s.full_name as student_name, c.code as class_code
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
        if (c.getId() == null) {
            String sql = "INSERT INTO certificates (student_id, category, title, score, issuer, issue_date, file_url, verified, submitted_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, c.getStudentId());
                ps.setString(2, c.getCategory());
                ps.setString(3, c.getTitle());
                ps.setString(4, c.getScore());
                ps.setString(5, c.getIssuer());
                ps.setString(6, c.getIssueDate());
                ps.setString(7, c.getFileUrl() != null ? c.getFileUrl() : "");
                ps.setInt(8, c.isVerified() ? 1 : 0);
                ps.setString(9, c.getSubmittedBy() != null ? c.getSubmittedBy() : "Admin");
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (rs.next()) c.setId(rs.getLong(1));
                }
            } catch (SQLException e) {
                e.printStackTrace();
            }
        } else {
            String sql = "UPDATE certificates SET student_id=?, category=?, title=?, score=?, issuer=?, issue_date=?, file_url=?, verified=? WHERE id=?";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, c.getStudentId());
                ps.setString(2, c.getCategory());
                ps.setString(3, c.getTitle());
                ps.setString(4, c.getScore());
                ps.setString(5, c.getIssuer());
                ps.setString(6, c.getIssueDate());
                ps.setString(7, c.getFileUrl() != null ? c.getFileUrl() : "");
                ps.setInt(8, c.isVerified() ? 1 : 0);
                ps.setLong(9, c.getId());
                ps.executeUpdate();
            } catch (SQLException e) {
                e.printStackTrace();
            }
        }
        return c;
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
