package uz.sergelitim.analytics.service;

import org.springframework.stereotype.Service;
import uz.sergelitim.analytics.model.EventParticipant;
import uz.sergelitim.analytics.model.SchoolEvent;
import uz.sergelitim.analytics.repository.DatabaseService;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;

@Service
public class EventService {

    private final DatabaseService db;

    public EventService(DatabaseService db) {
        this.db = db;
    }

    private SchoolEvent mapEvent(ResultSet rs) throws SQLException {
        SchoolEvent ev = new SchoolEvent();
        ev.setId(rs.getLong("id"));
        ev.setTitle(rs.getString("title"));
        ev.setCategory(rs.getString("category"));
        ev.setEventDate(rs.getString("event_date"));
        ev.setLocation(rs.getString("location"));
        ev.setDescription(rs.getString("description"));
        ev.setStatus(rs.getString("status"));
        try { ev.setParticipantCount(rs.getInt("part_count")); } catch (Exception ignored) {}
        try { ev.setParticipatingClasses(rs.getString("participating_classes")); } catch (Exception ignored) {}
        try { ev.setHasWinners(rs.getInt("has_winners") == 1); } catch (Exception ignored) {}
        try { ev.setWinnerFirst(rs.getString("winner_first")); } catch (Exception ignored) {}
        try { ev.setWinnerSecond(rs.getString("winner_second")); } catch (Exception ignored) {}
        try { ev.setWinnerThird(rs.getString("winner_third")); } catch (Exception ignored) {}
        return ev;
    }

    public List<SchoolEvent> getAllEvents() {
        List<SchoolEvent> list = new ArrayList<>();
        String sql = """
            SELECT e.*, (SELECT COUNT(*) FROM event_participants ep WHERE ep.event_id = e.id) as part_count
            FROM events e
            ORDER BY e.event_date DESC, e.id DESC
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                list.add(mapEvent(rs));
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public SchoolEvent getEventById(Long id) {
        String sql = """
            SELECT e.*, (SELECT COUNT(*) FROM event_participants ep WHERE ep.event_id = e.id) as part_count
            FROM events e WHERE e.id = ?
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapEvent(rs);
                }
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return null;
    }

    public SchoolEvent saveEvent(SchoolEvent ev) {
        if (ev.getId() == null) {
            String sql = "INSERT INTO events (title, category, event_date, location, description, status, participating_classes, has_winners, winner_first, winner_second, winner_third) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, ev.getTitle());
                ps.setString(2, ev.getCategory());
                ps.setString(3, ev.getEventDate());
                ps.setString(4, ev.getLocation());
                ps.setString(5, ev.getDescription());
                ps.setString(6, ev.getStatus() != null ? ev.getStatus() : "REJALASHTIRILGAN");
                ps.setString(7, ev.getParticipatingClasses() != null ? ev.getParticipatingClasses() : "");
                ps.setInt(8, ev.isHasWinners() ? 1 : 0);
                ps.setString(9, ev.getWinnerFirst() != null ? ev.getWinnerFirst() : "");
                ps.setString(10, ev.getWinnerSecond() != null ? ev.getWinnerSecond() : "");
                ps.setString(11, ev.getWinnerThird() != null ? ev.getWinnerThird() : "");
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (rs.next()) ev.setId(rs.getLong(1));
                }
            } catch (SQLException e) {
                e.printStackTrace();
            }
        } else {
            String sql = "UPDATE events SET title=?, category=?, event_date=?, location=?, description=?, status=?, participating_classes=?, has_winners=?, winner_first=?, winner_second=?, winner_third=? WHERE id=?";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, ev.getTitle());
                ps.setString(2, ev.getCategory());
                ps.setString(3, ev.getEventDate());
                ps.setString(4, ev.getLocation());
                ps.setString(5, ev.getDescription());
                ps.setString(6, ev.getStatus());
                ps.setString(7, ev.getParticipatingClasses() != null ? ev.getParticipatingClasses() : "");
                ps.setInt(8, ev.isHasWinners() ? 1 : 0);
                ps.setString(9, ev.getWinnerFirst() != null ? ev.getWinnerFirst() : "");
                ps.setString(10, ev.getWinnerSecond() != null ? ev.getWinnerSecond() : "");
                ps.setString(11, ev.getWinnerThird() != null ? ev.getWinnerThird() : "");
                ps.setLong(12, ev.getId());
                ps.executeUpdate();
            } catch (SQLException e) {
                e.printStackTrace();
            }
        }
        return ev;
    }

    public boolean deleteEvent(Long id) {
        String sql = "DELETE FROM events WHERE id = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            e.printStackTrace();
            return false;
        }
    }

    public List<EventParticipant> getParticipants(Long eventId) {
        List<EventParticipant> list = new ArrayList<>();
        String sql = """
            SELECT ep.*, COALESCE(ep.full_name, s.full_name) as st_name, COALESCE(ep.class_code, c.code) as c_code
            FROM event_participants ep
            LEFT JOIN students s ON ep.student_id = s.id
            LEFT JOIN classes c ON s.class_id = c.id
            WHERE ep.event_id = ?
            ORDER BY ep.attendance DESC, st_name ASC
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    EventParticipant ep = new EventParticipant();
                    ep.setId(rs.getLong("id"));
                    ep.setEventId(rs.getLong("event_id"));
                    long stId = rs.getLong("student_id");
                    if (!rs.wasNull()) ep.setStudentId(stId);
                    ep.setStudentName(rs.getString("st_name"));
                    ep.setClassCode(rs.getString("c_code"));
                    ep.setAttendance(rs.getString("attendance"));
                    ep.setRoleOrResult(rs.getString("role_or_result"));
                    try { ep.setMinister(rs.getInt("is_minister") == 1); } catch (Exception ignored) {}
                    list.add(ep);
                }
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public EventParticipant saveParticipant(EventParticipant ep) {
        if (ep.getId() == null) {
            // Avoid duplicate participant (same event + same studentId or same full_name)
            try (Connection conn = db.getConnection()) {
                if (ep.getStudentId() != null) {
                    try (PreparedStatement psDup = conn.prepareStatement(
                            "SELECT id FROM event_participants WHERE event_id = ? AND student_id = ? LIMIT 1")) {
                        psDup.setLong(1, ep.getEventId());
                        psDup.setLong(2, ep.getStudentId());
                        try (ResultSet rs = psDup.executeQuery()) {
                            if (rs.next()) {
                                ep.setId(rs.getLong("id"));
                                return saveParticipant(ep);
                            }
                        }
                    }
                } else if (ep.getStudentName() != null && !ep.getStudentName().isBlank()) {
                    try (PreparedStatement psDup = conn.prepareStatement(
                            "SELECT id FROM event_participants WHERE event_id = ? AND LOWER(TRIM(full_name)) = LOWER(TRIM(?)) LIMIT 1")) {
                        psDup.setLong(1, ep.getEventId());
                        psDup.setString(2, ep.getStudentName());
                        try (ResultSet rs = psDup.executeQuery()) {
                            if (rs.next()) {
                                ep.setId(rs.getLong("id"));
                                return saveParticipant(ep);
                            }
                        }
                    }
                }
            } catch (SQLException ignored) {}

            String sql = "INSERT INTO event_participants (event_id, student_id, full_name, class_code, attendance, role_or_result, is_minister) VALUES (?, ?, ?, ?, ?, ?, ?)";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, ep.getEventId());
                if (ep.getStudentId() != null) ps.setLong(2, ep.getStudentId()); else ps.setNull(2, Types.INTEGER);
                ps.setString(3, ep.getStudentName());
                ps.setString(4, ep.getClassCode());
                ps.setString(5, ep.getAttendance() != null ? ep.getAttendance() : "QATNASHDI");
                ps.setString(6, ep.getRoleOrResult());
                ps.setInt(7, ep.isMinister() ? 1 : 0);
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (rs.next()) ep.setId(rs.getLong(1));
                }
            } catch (SQLException e) {
                e.printStackTrace();
            }
        } else {
            // Preserve existing full_name, class_code, is_minister when doing partial updates (e.g. attendance/role change)
            String sql = """
                UPDATE event_participants
                SET full_name = COALESCE(?, full_name),
                    class_code = COALESCE(?, class_code),
                    attendance = COALESCE(?, attendance),
                    role_or_result = COALESCE(?, role_or_result),
                    is_minister = COALESCE(?, is_minister)
                WHERE id = ?
            """;
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                if (ep.getStudentName() != null && !ep.getStudentName().isBlank()) ps.setString(1, ep.getStudentName()); else ps.setNull(1, Types.VARCHAR);
                if (ep.getClassCode() != null && !ep.getClassCode().isBlank()) ps.setString(2, ep.getClassCode()); else ps.setNull(2, Types.VARCHAR);
                if (ep.getAttendance() != null && !ep.getAttendance().isBlank()) ps.setString(3, ep.getAttendance()); else ps.setNull(3, Types.VARCHAR);
                if (ep.getRoleOrResult() != null) ps.setString(4, ep.getRoleOrResult()); else ps.setNull(4, Types.VARCHAR);
                if (ep.getIsMinisterRaw() != null) ps.setInt(5, ep.isMinister() ? 1 : 0); else ps.setNull(5, Types.INTEGER);
                ps.setLong(6, ep.getId());
                ps.executeUpdate();
            } catch (SQLException e) {
                e.printStackTrace();
            }
        }
        return ep;
    }

    public boolean deleteParticipant(Long id) {
        String sql = "DELETE FROM event_participants WHERE id = ?";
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
