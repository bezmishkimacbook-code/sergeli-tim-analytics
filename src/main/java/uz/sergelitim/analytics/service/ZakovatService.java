package uz.sergelitim.analytics.service;

import org.springframework.stereotype.Service;
import uz.sergelitim.analytics.model.ZakovatTeam;
import uz.sergelitim.analytics.repository.DatabaseService;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;

@Service
public class ZakovatService {

    private final DatabaseService db;

    public ZakovatService(DatabaseService db) {
        this.db = db;
    }

    public List<ZakovatTeam> getAllTeams() {
        List<ZakovatTeam> list = new ArrayList<>();
        String sql = "SELECT * FROM zakovat_teams ORDER BY score DESC, rank_position ASC";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                ZakovatTeam t = new ZakovatTeam();
                t.setId(rs.getLong("id"));
                t.setTeamName(rs.getString("team_name"));
                t.setClassCode(rs.getString("class_code"));
                t.setCaptainName(rs.getString("captain_name"));
                t.setScore(rs.getDouble("score"));
                t.setRoundsPlayed(rs.getInt("rounds_played"));
                t.setRankPosition(rs.getInt("rank_position"));
                list.add(t);
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return list;
    }

    public ZakovatTeam saveTeam(ZakovatTeam t) {
        if (t.getId() == null) {
            String sql = "INSERT INTO zakovat_teams (team_name, class_code, captain_name, score, rounds_played, rank_position) VALUES (?, ?, ?, ?, ?, ?)";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, t.getTeamName());
                ps.setString(2, t.getClassCode());
                ps.setString(3, t.getCaptainName() != null ? t.getCaptainName() : "");
                ps.setDouble(4, t.getScore());
                ps.setInt(5, t.getRoundsPlayed());
                ps.setInt(6, t.getRankPosition());
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (rs.next()) t.setId(rs.getLong(1));
                }
            } catch (SQLException e) {
                e.printStackTrace();
            }
        } else {
            String sql = "UPDATE zakovat_teams SET team_name=?, class_code=?, captain_name=?, score=?, rounds_played=?, rank_position=? WHERE id=?";
            try (Connection conn = db.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, t.getTeamName());
                ps.setString(2, t.getClassCode());
                ps.setString(3, t.getCaptainName() != null ? t.getCaptainName() : "");
                ps.setDouble(4, t.getScore());
                ps.setInt(5, t.getRoundsPlayed());
                ps.setInt(6, t.getRankPosition());
                ps.setLong(7, t.getId());
                ps.executeUpdate();
            } catch (SQLException e) {
                e.printStackTrace();
            }
        }
        return t;
    }

    public boolean deleteTeam(Long id) {
        String sql = "DELETE FROM zakovat_teams WHERE id = ?";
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
