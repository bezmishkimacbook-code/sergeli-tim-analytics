package uz.sergelitim.analytics.service;

import org.springframework.stereotype.Service;
import uz.sergelitim.analytics.model.Student;
import uz.sergelitim.analytics.repository.DatabaseService;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;

@Service
public class StudentService {

    private final DatabaseService db;

    public StudentService(DatabaseService db) {
        this.db = db;
    }

    private Student mapRow(ResultSet rs) throws SQLException {
        Student s = new Student();
        s.setId(rs.getLong("id"));
        s.setClassId(rs.getLong("class_id"));
        s.setClassCode(rs.getString("class_code"));
        s.setLegacyCode(rs.getString("legacy_code"));
        s.setFullName(rs.getString("full_name"));
        s.setGender(rs.getString("gender"));
        s.setBirthDate(rs.getString("birth_date"));
        s.setPhone(rs.getString("phone"));
        s.setTelegramUsername(rs.getString("telegram_username"));
        s.setPhotoUrl(rs.getString("photo_url"));
        s.setNotes(rs.getString("notes"));
        s.setCertCount(rs.getInt("cert_count"));
        s.setAvgChsb(rs.getDouble("avg_chsb"));
        s.setAvgFinal(rs.getDouble("avg_final"));
        s.setVolunteerHours(rs.getInt("volunteer_hours"));
        s.setEventsCount(rs.getInt("events_count"));
        return s;
    }

    private String baseStudentSelect() {
        return """
            SELECT s.*, c.code as class_code, c.legacy_code,
                   (SELECT COUNT(*) FROM certificates cert WHERE cert.student_id = s.id AND cert.verified = 1) as cert_count,
                   (SELECT COALESCE(AVG(b.chsb_score), 0.0) FROM bsb_chsb b WHERE b.student_id = s.id) as avg_chsb,
                   (SELECT COALESCE(AVG(b.total_score), 0.0) FROM bsb_chsb b WHERE b.student_id = s.id) as avg_final,
                   (SELECT COALESCE(SUM(v.hours), 0) FROM volunteering v WHERE v.student_id = s.id) as volunteer_hours,
                   (SELECT COUNT(*) FROM event_participants ep WHERE ep.student_id = s.id AND ep.attendance = 'QATNASHDI') as events_count
            FROM students s
            JOIN classes c ON s.class_id = c.id
        """;
    }

    public List<Student> getAllStudents() {
        List<Student> list = new ArrayList<>();
        String sql = baseStudentSelect() + " ORDER BY c.grade ASC, c.code ASC, s.full_name ASC";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) list.add(mapRow(rs));
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public List<Student> getStudentsByClassId(Long classId) {
        List<Student> list = new ArrayList<>();
        String sql = baseStudentSelect() + " WHERE s.class_id = ? ORDER BY s.full_name ASC";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, classId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(mapRow(rs));
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public List<Student> getStudentsByGrade(int grade) {
        List<Student> list = new ArrayList<>();
        String sql = baseStudentSelect() + " WHERE c.grade = ? ORDER BY c.code ASC, s.full_name ASC";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, grade);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(mapRow(rs));
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public Student getStudentById(Long id) {
        String sql = baseStudentSelect() + " WHERE s.id = ?";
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

    public List<Student> getTopStudentsByCerts(int limit) {
        List<Student> list = new ArrayList<>();
        String sql = baseStudentSelect() + " ORDER BY cert_count DESC, avg_final DESC LIMIT ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(mapRow(rs));
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public Student saveStudent(Student s) {
        if (s.getId() == null) {
            String sql = "INSERT INTO students (class_id, full_name, gender, birth_date, phone, telegram_username, photo_url, notes) VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, s.getClassId());
                ps.setString(2, s.getFullName());
                ps.setString(3, s.getGender());
                ps.setString(4, s.getBirthDate());
                ps.setString(5, s.getPhone());
                ps.setString(6, s.getTelegramUsername());
                ps.setString(7, s.getPhotoUrl() != null ? s.getPhotoUrl() : "");
                ps.setString(8, s.getNotes());
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (rs.next()) s.setId(rs.getLong(1));
                }
            } catch (SQLException e) {
                e.printStackTrace();
            }
        } else {
            boolean hasPhoto = s.getPhotoUrl() != null && !s.getPhotoUrl().isBlank();
            String sql = hasPhoto
                    ? "UPDATE students SET class_id=?, full_name=?, gender=?, birth_date=?, phone=?, telegram_username=?, photo_url=?, notes=? WHERE id=?"
                    : "UPDATE students SET class_id=?, full_name=?, gender=?, birth_date=?, phone=?, telegram_username=?, notes=? WHERE id=?";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, s.getClassId());
                ps.setString(2, s.getFullName());
                ps.setString(3, s.getGender());
                ps.setString(4, s.getBirthDate());
                ps.setString(5, s.getPhone());
                ps.setString(6, s.getTelegramUsername());
                if (hasPhoto) {
                    ps.setString(7, s.getPhotoUrl());
                    ps.setString(8, s.getNotes());
                    ps.setLong(9, s.getId());
                } else {
                    ps.setString(7, s.getNotes());
                    ps.setLong(8, s.getId());
                }
                ps.executeUpdate();
            } catch (SQLException e) {
                e.printStackTrace();
            }
        }
        return getStudentById(s.getId());
    }

    public void updateStudentPhoto(Long studentId, String photoUrl) {
        String sql = "UPDATE students SET photo_url = ? WHERE id = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, photoUrl);
            ps.setLong(2, studentId);
            ps.executeUpdate();
        } catch (SQLException e) {
            e.printStackTrace();
        }
    }

    public boolean deleteStudent(Long id) {
        String sql = "DELETE FROM students WHERE id = ?";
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
