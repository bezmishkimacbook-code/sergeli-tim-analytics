package uz.sergelitim.analytics.service;

import org.springframework.stereotype.Service;
import uz.sergelitim.analytics.model.BsbChsb;
import uz.sergelitim.analytics.repository.DatabaseService;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;

@Service
public class BsbChsbService {

    private final DatabaseService db;

    public BsbChsbService(DatabaseService db) {
        this.db = db;
    }

    private BsbChsb mapRow(ResultSet rs) throws SQLException {
        BsbChsb b = new BsbChsb();
        b.setId(rs.getLong("id"));
        b.setStudentId(rs.getLong("student_id"));
        b.setStudentName(rs.getString("student_name"));
        b.setClassCode(rs.getString("class_code"));
        b.setSubject(rs.getString("subject"));
        b.setQuarter(rs.getInt("quarter"));
        b.setChsbScore(rs.getDouble("chsb_score"));
        b.setFinalScore(rs.getDouble("total_score"));
        b.setRecordedDate(rs.getString("recorded_date"));
        return b;
    }

    private String baseSql() {
        return """
            SELECT b.*, s.full_name as student_name, c.code as class_code
            FROM bsb_chsb b
            JOIN students s ON b.student_id = s.id
            JOIN classes c ON s.class_id = c.id
        """;
    }

    public List<BsbChsb> getAll() {
        List<BsbChsb> list = new ArrayList<>();
        String sql = baseSql() + " ORDER BY b.recorded_date DESC, b.id DESC";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) list.add(mapRow(rs));
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public List<BsbChsb> getByStudentId(Long studentId) {
        List<BsbChsb> list = new ArrayList<>();
        String sql = baseSql() + " WHERE b.student_id = ? ORDER BY b.quarter ASC, b.subject ASC";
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

    public List<BsbChsb> getByClassCode(String classCode) {
        List<BsbChsb> list = new ArrayList<>();
        String sql = baseSql() + " WHERE c.code = ? OR c.legacy_code = ? ORDER BY s.full_name ASC";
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

    public BsbChsb save(BsbChsb b) {
        double chsb = Math.min(40.0, Math.max(0.0, b.getChsbScore()));
        double finalScore = Math.min(100.0, Math.max(0.0, b.getFinalScore()));
        b.setChsbScore(chsb);
        b.setFinalScore(finalScore);

        if (b.getId() == null) {
            String sql = "INSERT INTO bsb_chsb (student_id, subject, quarter, chsb_score, total_score, recorded_date) VALUES (?, ?, ?, ?, ?, ?)";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, b.getStudentId());
                ps.setString(2, b.getSubject());
                ps.setInt(3, b.getQuarter());
                ps.setDouble(4, chsb);
                ps.setDouble(5, finalScore);
                ps.setString(6, b.getRecordedDate() != null ? b.getRecordedDate() : java.time.LocalDate.now().toString());
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (rs.next()) b.setId(rs.getLong(1));
                }
            } catch (SQLException e) {
                e.printStackTrace();
            }
        } else {
            String sql = "UPDATE bsb_chsb SET student_id=?, subject=?, quarter=?, chsb_score=?, total_score=?, recorded_date=? WHERE id=?";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, b.getStudentId());
                ps.setString(2, b.getSubject());
                ps.setInt(3, b.getQuarter());
                ps.setDouble(4, chsb);
                ps.setDouble(5, finalScore);
                ps.setString(6, b.getRecordedDate());
                ps.setLong(7, b.getId());
                ps.executeUpdate();
            } catch (SQLException e) {
                e.printStackTrace();
            }
        }
        return b;
    }

    public BsbChsb upsertByStudentSubjectQuarter(Long studentId, String subject, int quarter, double chsbScore, double finalScore, String recordedDate) {
        String findSql = "SELECT id FROM bsb_chsb WHERE student_id = ? AND subject = ? AND quarter = ? LIMIT 1";
        Long existingId = null;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(findSql)) {
            ps.setLong(1, studentId);
            ps.setString(2, subject);
            ps.setInt(3, quarter);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) existingId = rs.getLong("id");
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        BsbChsb b = new BsbChsb();
        b.setId(existingId);
        b.setStudentId(studentId);
        b.setSubject(subject);
        b.setQuarter(quarter);
        b.setChsbScore(chsbScore);
        b.setFinalScore(finalScore);
        b.setRecordedDate(recordedDate != null && !recordedDate.isBlank() ? recordedDate : java.time.LocalDate.now().toString());
        return save(b);
    }

    public boolean delete(Long id) {
        String sql = "DELETE FROM bsb_chsb WHERE id = ?";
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
