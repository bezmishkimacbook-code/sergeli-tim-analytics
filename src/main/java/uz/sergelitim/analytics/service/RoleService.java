package uz.sergelitim.analytics.service;

import org.springframework.stereotype.Service;
import uz.sergelitim.analytics.model.SystemUser;
import uz.sergelitim.analytics.model.UserRole;
import uz.sergelitim.analytics.repository.DatabaseService;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
public class RoleService {

    private final DatabaseService db;
    // Current simulated active role ID for the UI session (defaults to Analitik = 1)
    private Long currentActiveRoleId = 1L;

    public RoleService(DatabaseService db) {
        this.db = db;
    }

    public List<UserRole> getAllRoles() {
        List<UserRole> list = new ArrayList<>();
        String sql = "SELECT * FROM roles ORDER BY id ASC";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                list.add(mapRole(rs));
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public UserRole getRoleById(Long id) {
        String sql = "SELECT * FROM roles WHERE id = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapRole(rs);
                }
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return null;
    }

    public UserRole getRoleByName(String name) {
        String sql = "SELECT * FROM roles WHERE name = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapRole(rs);
                }
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return null;
    }

    public boolean updateRolePermissions(Long id, UserRole role) {
        String sql = """
            UPDATE roles SET
                display_name = ?,
                description = ?,
                class_scope = ?,
                perm_students_view = ?,
                perm_students_edit = ?,
                perm_grades_view = ?,
                perm_grades_edit = ?,
                perm_certs_view = ?,
                perm_certs_edit = ?,
                perm_events_view = ?,
                perm_events_edit = ?,
                perm_reports_download = ?,
                perm_roles_manage = ?
            WHERE id = ?
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, role.getDisplayName());
            ps.setString(2, role.getDescription());
            ps.setString(3, role.getClassScope() != null ? role.getClassScope() : "ALL");
            ps.setInt(4, role.isPermStudentsView() ? 1 : 0);
            ps.setInt(5, role.isPermStudentsEdit() ? 1 : 0);
            ps.setInt(6, role.isPermGradesView() ? 1 : 0);
            ps.setInt(7, role.isPermGradesEdit() ? 1 : 0);
            ps.setInt(8, role.isPermCertsView() ? 1 : 0);
            ps.setInt(9, role.isPermCertsEdit() ? 1 : 0);
            ps.setInt(10, role.isPermEventsView() ? 1 : 0);
            ps.setInt(11, role.isPermEventsEdit() ? 1 : 0);
            ps.setInt(12, role.isPermReportsDownload() ? 1 : 0);
            ps.setInt(13, role.isPermRolesManage() ? 1 : 0);
            ps.setLong(14, id);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            e.printStackTrace();
            return false;
        }
    }

    public UserRole getCurrentActiveRole() {
        UserRole r = getRoleById(currentActiveRoleId);
        if (r == null) {
            List<UserRole> all = getAllRoles();
            if (!all.isEmpty()) {
                r = all.get(0);
                currentActiveRoleId = r.getId();
            }
        }
        return r;
    }

    public void setCurrentActiveRoleId(Long roleId) {
        this.currentActiveRoleId = roleId;
    }

    // ================= SYSTEM USERS =================
    public List<SystemUser> getCabinetMembers() {
        return getAllUsers();
    }

    public List<SystemUser> getAllUsers() {
        List<SystemUser> list = new ArrayList<>();
        String sql = """
            SELECT u.*, r.name as role_name, r.display_name as role_display_name
            FROM system_users u
            JOIN roles r ON u.role_id = r.id
            ORDER BY u.id ASC
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                list.add(mapUser(rs));
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public SystemUser getUserByUsername(String username) {
        if (username == null || username.isBlank()) return null;
        String sql = """
            SELECT u.*, r.name as role_name, r.display_name as role_display_name
            FROM system_users u
            JOIN roles r ON u.role_id = r.id
            WHERE LOWER(u.username) = LOWER(?)
            LIMIT 1
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username.trim());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return mapUser(rs);
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return null;
    }

    public SystemUser getUserById(Long id) {
        if (id == null) return null;
        String sql = """
            SELECT u.*, r.name as role_name, r.display_name as role_display_name
            FROM system_users u
            JOIN roles r ON u.role_id = r.id
            WHERE u.id = ?
            LIMIT 1
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return mapUser(rs);
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return null;
    }

    public SystemUser saveUser(SystemUser u) {
        if (u.getId() == null) {
            String sql = "INSERT INTO system_users (username, full_name, role_id, class_code, phone, telegram_contact, active, password) VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, u.getUsername());
                ps.setString(2, u.getFullName());
                ps.setLong(3, u.getRoleId());
                ps.setString(4, u.getClassCode());
                ps.setString(5, u.getPhone());
                ps.setString(6, u.getTelegramContact());
                ps.setInt(7, u.isActive() ? 1 : 0);
                ps.setString(8, u.getPassword() != null && !u.getPassword().isBlank() ? u.getPassword() : "sergeli2026!");
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (rs.next()) u.setId(rs.getLong(1));
                }
            } catch (SQLException e) {
                e.printStackTrace();
            }
        } else {
            String sql = u.getPassword() != null && !u.getPassword().isBlank()
                    ? "UPDATE system_users SET username=?, full_name=?, role_id=?, class_code=?, phone=?, telegram_contact=?, active=?, password=? WHERE id=?"
                    : "UPDATE system_users SET username=?, full_name=?, role_id=?, class_code=?, phone=?, telegram_contact=?, active=? WHERE id=?";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, u.getUsername());
                ps.setString(2, u.getFullName());
                ps.setLong(3, u.getRoleId());
                ps.setString(4, u.getClassCode());
                ps.setString(5, u.getPhone());
                ps.setString(6, u.getTelegramContact());
                ps.setInt(7, u.isActive() ? 1 : 0);
                if (u.getPassword() != null && !u.getPassword().isBlank()) {
                    ps.setString(8, u.getPassword());
                    ps.setLong(9, u.getId());
                } else {
                    ps.setLong(8, u.getId());
                }
                ps.executeUpdate();
            } catch (SQLException e) {
                e.printStackTrace();
            }
        }
        return u;
    }

    public boolean updatePassword(Long userId, String newPassword) {
        String sql = "UPDATE system_users SET password = ? WHERE id = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, newPassword);
            ps.setLong(2, userId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            e.printStackTrace();
            return false;
        }
    }

    public boolean toggleUserActive(Long userId) {
        String sql = "UPDATE system_users SET active = CASE WHEN active = 1 THEN 0 ELSE 1 END WHERE id = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            e.printStackTrace();
            return false;
        }
    }

    public boolean deleteUser(Long id) {
        String sql = "DELETE FROM system_users WHERE id = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            e.printStackTrace();
            return false;
        }
    }

    private UserRole mapRole(ResultSet rs) throws SQLException {
        UserRole r = new UserRole();
        r.setId(rs.getLong("id"));
        r.setName(rs.getString("name"));
        r.setDisplayName(rs.getString("display_name"));
        r.setDescription(rs.getString("description"));
        r.setClassScope(rs.getString("class_scope"));
        r.setPermStudentsView(rs.getInt("perm_students_view") == 1);
        r.setPermStudentsEdit(rs.getInt("perm_students_edit") == 1);
        r.setPermGradesView(rs.getInt("perm_grades_view") == 1);
        r.setPermGradesEdit(rs.getInt("perm_grades_edit") == 1);
        r.setPermCertsView(rs.getInt("perm_certs_view") == 1);
        r.setPermCertsEdit(rs.getInt("perm_certs_edit") == 1);
        r.setPermEventsView(rs.getInt("perm_events_view") == 1);
        r.setPermEventsEdit(rs.getInt("perm_events_edit") == 1);
        r.setPermReportsDownload(rs.getInt("perm_reports_download") == 1);
        r.setPermRolesManage(rs.getInt("perm_roles_manage") == 1);
        return r;
    }

    private SystemUser mapUser(ResultSet rs) throws SQLException {
        SystemUser u = new SystemUser();
        u.setId(rs.getLong("id"));
        u.setUsername(rs.getString("username"));
        u.setFullName(rs.getString("full_name"));
        u.setRoleId(rs.getLong("role_id"));
        u.setRoleName(rs.getString("role_name"));
        u.setRoleDisplayName(rs.getString("role_display_name"));
        u.setClassCode(rs.getString("class_code"));
        try {
            u.setPhone(rs.getString("phone"));
        } catch (SQLException ignored) {}
        try {
            u.setPassword(rs.getString("password"));
        } catch (SQLException ignored) {}
        u.setTelegramContact(rs.getString("telegram_contact"));
        u.setActive(rs.getInt("active") == 1);
        return u;
    }
}
