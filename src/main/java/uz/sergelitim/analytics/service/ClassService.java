package uz.sergelitim.analytics.service;

import org.springframework.stereotype.Service;
import uz.sergelitim.analytics.model.SchoolClass;
import uz.sergelitim.analytics.repository.DatabaseService;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;

@Service
public class ClassService {

    private final DatabaseService db;

    public ClassService(DatabaseService db) {
        this.db = db;
    }

    public List<SchoolClass> getAllClasses() {
        List<SchoolClass> list = new ArrayList<>();
        String sql = """
            SELECT c.id, c.code, c.legacy_code, c.grade, c.stream_type, c.starasta_contact,
                   (SELECT COUNT(*) FROM students s WHERE s.class_id = c.id) as student_count
            FROM classes c
            ORDER BY c.grade ASC, c.code ASC
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                SchoolClass sc = new SchoolClass();
                sc.setId(rs.getLong("id"));
                sc.setCode(rs.getString("code"));
                sc.setLegacyCode(rs.getString("legacy_code"));
                sc.setGrade(rs.getInt("grade"));
                sc.setStreamType(rs.getString("stream_type"));
                sc.setStarastaContact(rs.getString("starasta_contact"));
                sc.setStudentCount(rs.getInt("student_count"));
                list.add(sc);
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public SchoolClass getClassById(Long id) {
        String sql = """
            SELECT c.id, c.code, c.legacy_code, c.grade, c.stream_type, c.starasta_contact,
                   (SELECT COUNT(*) FROM students s WHERE s.class_id = c.id) as student_count
            FROM classes c WHERE c.id = ?
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    SchoolClass sc = new SchoolClass();
                    sc.setId(rs.getLong("id"));
                    sc.setCode(rs.getString("code"));
                    sc.setLegacyCode(rs.getString("legacy_code"));
                    sc.setGrade(rs.getInt("grade"));
                    sc.setStreamType(rs.getString("stream_type"));
                    sc.setStarastaContact(rs.getString("starasta_contact"));
                    sc.setStudentCount(rs.getInt("student_count"));
                    return sc;
                }
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return null;
    }

    public SchoolClass getClassByCode(String code) {
        String sql = "SELECT * FROM classes WHERE code = ? OR legacy_code = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, code);
            ps.setString(2, code);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    SchoolClass sc = new SchoolClass();
                    sc.setId(rs.getLong("id"));
                    sc.setCode(rs.getString("code"));
                    sc.setLegacyCode(rs.getString("legacy_code"));
                    sc.setGrade(rs.getInt("grade"));
                    sc.setStreamType(rs.getString("stream_type"));
                    sc.setStarastaContact(rs.getString("starasta_contact"));
                    return sc;
                }
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return null;
    }

    public SchoolClass saveClass(SchoolClass sc) {
        if (sc.getId() == null) {
            SchoolClass existing = getClassByCode(sc.getCode());
            if (existing != null) {
                sc.setId(existing.getId());
                return saveClass(sc);
            }
            String sql = "INSERT INTO classes (code, legacy_code, grade, stream_type, starasta_contact) VALUES (?, ?, ?, ?, ?)";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, sc.getCode());
                ps.setString(2, sc.getLegacyCode());
                ps.setInt(3, sc.getGrade());
                ps.setString(4, sc.getStreamType());
                ps.setString(5, sc.getStarastaContact());
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (rs.next()) sc.setId(rs.getLong(1));
                }
            } catch (SQLException e) {
                e.printStackTrace();
            }
        } else {
            String sql = "UPDATE classes SET code=?, legacy_code=?, grade=?, stream_type=?, starasta_contact=? WHERE id=?";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, sc.getCode());
                ps.setString(2, sc.getLegacyCode());
                ps.setInt(3, sc.getGrade());
                ps.setString(4, sc.getStreamType());
                ps.setString(5, sc.getStarastaContact());
                ps.setLong(6, sc.getId());
                ps.executeUpdate();
            } catch (SQLException e) {
                e.printStackTrace();
            }
        }
        return sc;
    }

    public boolean deleteClass(Long id) {
        String sql = "DELETE FROM classes WHERE id = ?";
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
