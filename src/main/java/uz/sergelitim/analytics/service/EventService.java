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
                SchoolEvent ev = new SchoolEvent();
                ev.setId(rs.getLong("id"));
                ev.setTitle(rs.getString("title"));
                ev.setCategory(rs.getString("category"));
                ev.setEventDate(rs.getString("event_date"));
                ev.setLocation(rs.getString("location"));
                ev.setDescription(rs.getString("description"));
                ev.setStatus(rs.getString("status"));
                ev.setParticipantCount(rs.getInt("part_count"));
                list.add(ev);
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
                    SchoolEvent ev = new SchoolEvent();
                    ev.setId(rs.getLong("id"));
                    ev.setTitle(rs.getString("title"));
                    ev.setCategory(rs.getString("category"));
                    ev.setEventDate(rs.getString("event_date"));
                    ev.setLocation(rs.getString("location"));
                    ev.setDescription(rs.getString("description"));
                    ev.setStatus(rs.getString("status"));
                    ev.setParticipantCount(rs.getInt("part_count"));
                    return ev;
                }
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return null;
    }

    public SchoolEvent saveEvent(SchoolEvent ev) {
        if (ev.getId() == null) {
            String sql = "INSERT INTO events (title, category, event_date, location, description, status) VALUES (?, ?, ?, ?, ?, ?)";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, ev.getTitle());
                ps.setString(2, ev.getCategory());
                ps.setString(3, ev.getEventDate());
                ps.setString(4, ev.getLocation());
                ps.setString(5, ev.getDescription());
                ps.setString(6, ev.getStatus() != null ? ev.getStatus() : "REJALASHTIRILGAN");
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (rs.next()) ev.setId(rs.getLong(1));
                }
            } catch (SQLException e) {
                e.printStackTrace();
            }
        } else {
            String sql = "UPDATE events SET title=?, category=?, event_date=?, location=?, description=?, status=? WHERE id=?";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, ev.getTitle());
                ps.setString(2, ev.getCategory());
                ps.setString(3, ev.getEventDate());
                ps.setString(4, ev.getLocation());
                ps.setString(5, ev.getDescription());
                ps.setString(6, ev.getStatus());
                ps.setLong(7, ev.getId());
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
            SELECT ep.*, s.full_name as student_name, c.code as class_code
            FROM event_participants ep
            JOIN students s ON ep.student_id = s.id
            JOIN classes c ON s.class_id = c.id
            WHERE ep.event_id = ?
            ORDER BY ep.attendance DESC, s.full_name ASC
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    EventParticipant ep = new EventParticipant();
                    ep.setId(rs.getLong("id"));
                    ep.setEventId(rs.getLong("event_id"));
                    ep.setStudentId(rs.getLong("student_id"));
                    ep.setStudentName(rs.getString("student_name"));
                    ep.setClassCode(rs.getString("class_code"));
                    ep.setAttendance(rs.getString("attendance"));
                    ep.setRoleOrResult(rs.getString("role_or_result"));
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
            String sql = "INSERT INTO event_participants (event_id, student_id, attendance, role_or_result) VALUES (?, ?, ?, ?)";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, ep.getEventId());
                ps.setLong(2, ep.getStudentId());
                ps.setString(3, ep.getAttendance() != null ? ep.getAttendance() : "QATNASHDI");
                ps.setString(4, ep.getRoleOrResult());
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (rs.next()) ep.setId(rs.getLong(1));
                }
            } catch (SQLException e) {
                e.printStackTrace();
            }
        } else {
            String sql = "UPDATE event_participants SET attendance=?, role_or_result=? WHERE id=?";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, ep.getAttendance());
                ps.setString(2, ep.getRoleOrResult());
                ps.setLong(3, ep.getId());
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
