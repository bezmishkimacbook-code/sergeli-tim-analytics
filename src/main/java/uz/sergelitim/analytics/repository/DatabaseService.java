package uz.sergelitim.analytics.repository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import uz.sergelitim.analytics.model.*;

import jakarta.annotation.PostConstruct;
import java.io.File;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;

@Service
public class DatabaseService {

    @Value("${app.db.path:data/sergeli_tim.db}")
    private String dbPath;

    private String getUrl() {
        return "jdbc:sqlite:" + dbPath;
    }

    public Connection getConnection() throws SQLException {
        Connection conn = DriverManager.getConnection(getUrl());
        try (Statement s = conn.createStatement()) {
            s.execute("PRAGMA foreign_keys = ON;");
        } catch (SQLException ignored) {}
        return conn;
    }

    @PostConstruct
    public void init() {
        File dbFile = new File(dbPath);
        if (dbFile.getParentFile() != null && !dbFile.getParentFile().exists()) {
            dbFile.getParentFile().mkdirs();
        }

        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA journal_mode = WAL;");

            // Classes table
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS classes (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    code TEXT UNIQUE NOT NULL,
                    legacy_code TEXT NOT NULL,
                    grade INTEGER NOT NULL,
                    stream_type TEXT NOT NULL,
                    starasta_contact TEXT
                );
            """);

            // Students table
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS students (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    class_id INTEGER NOT NULL,
                    full_name TEXT NOT NULL,
                    gender TEXT,
                    birth_date TEXT,
                    phone TEXT,
                    telegram_username TEXT,
                    photo_url TEXT,
                    notes TEXT,
                    FOREIGN KEY(class_id) REFERENCES classes(id) ON DELETE CASCADE
                );
            """);

            // Certificates table
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS certificates (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    student_id INTEGER NOT NULL,
                    category TEXT NOT NULL,
                    title TEXT NOT NULL,
                    score TEXT,
                    issuer TEXT,
                    issue_date TEXT,
                    file_url TEXT,
                    verified INTEGER DEFAULT 1,
                    status TEXT DEFAULT 'TASDIQLANGAN',
                    review_note TEXT,
                    reviewed_by TEXT,
                    reviewed_at TEXT,
                    submitted_chat_id INTEGER,
                    qr_content TEXT,
                    qr_detected INTEGER DEFAULT 0,
                    submitted_by TEXT,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    FOREIGN KEY(student_id) REFERENCES students(id) ON DELETE CASCADE
                );
            """);

            migrateCertificatesTable(conn);

            // BSB and CHSB table (BSB: 25, CHSB: 40, Formativ: 10, Jami: 75)
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS bsb_chsb (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    student_id INTEGER NOT NULL,
                    subject TEXT NOT NULL,
                    quarter INTEGER NOT NULL,
                    bsb_score REAL DEFAULT 0.0,
                    chsb_score REAL DEFAULT 0.0,
                    formativ_score REAL DEFAULT 0.0,
                    total_score REAL DEFAULT 0.0,
                    recorded_date TEXT,
                    FOREIGN KEY(student_id) REFERENCES students(id) ON DELETE CASCADE
                );
            """);

            // Volunteering table
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS volunteering (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    student_id INTEGER NOT NULL,
                    title TEXT NOT NULL,
                    role TEXT,
                    hours INTEGER DEFAULT 0,
                    date TEXT,
                    notes TEXT,
                    FOREIGN KEY(student_id) REFERENCES students(id) ON DELETE CASCADE
                );
            """);

            // Events table
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS events (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    title TEXT NOT NULL,
                    category TEXT NOT NULL,
                    event_date TEXT NOT NULL,
                    location TEXT,
                    description TEXT,
                    status TEXT DEFAULT 'REJALASHTIRILGAN'
                );
            """);

            // Event participants table (student_id nullable so Parliament/Ministers can also be tracked)
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS event_participants (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    event_id INTEGER NOT NULL,
                    student_id INTEGER,
                    full_name TEXT,
                    class_code TEXT,
                    attendance TEXT DEFAULT 'QATNASHDI',
                    role_or_result TEXT,
                    is_minister INTEGER DEFAULT 0,
                    FOREIGN KEY(event_id) REFERENCES events(id) ON DELETE CASCADE,
                    FOREIGN KEY(student_id) REFERENCES students(id) ON DELETE CASCADE
                );
            """);

            migrateEventParticipantsTable(conn);

            // Roles table
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS roles (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT UNIQUE NOT NULL,
                    display_name TEXT NOT NULL,
                    description TEXT,
                    class_scope TEXT DEFAULT 'ALL',
                    perm_students_view INTEGER DEFAULT 1,
                    perm_students_edit INTEGER DEFAULT 0,
                    perm_grades_view INTEGER DEFAULT 1,
                    perm_grades_edit INTEGER DEFAULT 0,
                    perm_certs_view INTEGER DEFAULT 1,
                    perm_certs_edit INTEGER DEFAULT 0,
                    perm_events_view INTEGER DEFAULT 1,
                    perm_events_edit INTEGER DEFAULT 0,
                    perm_reports_download INTEGER DEFAULT 1,
                    perm_roles_manage INTEGER DEFAULT 0
                );
            """);

            // System users table
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS system_users (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    username TEXT UNIQUE NOT NULL,
                    full_name TEXT NOT NULL,
                    role_id INTEGER NOT NULL,
                    class_code TEXT,
                    telegram_contact TEXT,
                    active INTEGER DEFAULT 1,
                    FOREIGN KEY(role_id) REFERENCES roles(id) ON DELETE RESTRICT
                );
            """);

            // Persistent auth sessions table (survives app restarts)
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS auth_sessions (
                    token TEXT PRIMARY KEY,
                    user_id INTEGER NOT NULL,
                    username TEXT NOT NULL,
                    full_name TEXT NOT NULL,
                    role_id INTEGER,
                    role_name TEXT,
                    is_admin INTEGER DEFAULT 0,
                    expiry INTEGER NOT NULL
                );
            """);

            // Persistent bot user class binding (starasta class memory)
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS bot_user_classes (
                    chat_id INTEGER PRIMARY KEY,
                    class_code TEXT NOT NULL,
                    telegram_username TEXT,
                    updated_at TEXT
                );
            """);

            // Key-value app settings (e.g. optional Gemini Vision API key for AI certificate inspection)
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS app_settings (
                    setting_key TEXT PRIMARY KEY,
                    setting_value TEXT
                );
            """);

            seedInitialData(conn);
            seedRolesAndUsers(conn);
        } catch (SQLException e) {
            e.printStackTrace();
        }
    }

    private void seedInitialData(Connection conn) throws SQLException {
        // Check if classes exist
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM classes")) {
            if (rs.next() && rs.getInt(1) > 0) {
                return; // Already seeded
            }
        }

        // Seed 23 classes from the list
        String[][] classesData = {
            // 5-sinflar
            {"5-01-A", "5-A", "5", "ANIQ", "+998 92 182 86 36"},
            {"5-02-E", "5-B", "5", "TABIY", "+998 99 215 75 73"},
            // 6-sinflar
            {"6-01-A", "6-A", "6", "ANIQ", "+998 99 987 87 93"},
            {"6-02-E", "6-B", "6", "TABIY", "+998 94 385 38 50"},
            // 7-sinflar
            {"7-01-A", "7-A", "7", "ANIQ", "@Sprinterholic"},
            {"7-02-A", "7-B", "7", "ANIQ", "+998 94 857 20 50"},
            {"7-03-E", "7-V", "7", "TABIY", "+998 88 184 51 57"},
            // 8-sinflar
            {"8-01-A", "8-A", "8", "ANIQ", "+998 90 050 44 78"},
            {"8-02-A", "8-B", "8", "ANIQ", "@Spring_800"},
            {"8-03-E", "8-V", "8", "TABIY", "+998 77 555 36 57"},
            // 9-sinflar
            {"9-01-A", "9-A", "9", "ANIQ", "+998 90 123 45 67"},
            {"9-02-A", "9-B", "9", "ANIQ", "@moxi121"},
            {"9-03-A", "9-V", "9", "ANIQ", "+998 77 100 91 84"},
            {"9-04-A", "9-G", "9", "ANIQ", "@Ramziddin18"},
            {"9-05-A", "9-D", "9", "ANIQ", "@xodjayeva_03"},
            {"9-06-E", "9-E", "9", "TABIY", "@R_shkr"},
            // 10-sinflar
            {"10-01-A", "10-A", "10", "ANIQ", "+998 90 822 21 38"},
            {"10-02-A", "10-B", "10", "ANIQ", "@AkmalKushmuradov"},
            {"10-03-A", "10-V", "10", "ANIQ", "+998 94 680 09 49"},
            {"10-04-E", "10-G", "10", "TABIY", "@sly_smirk"},
            // 11-sinflar
            {"11-01-A", "11-A", "11", "ANIQ", "+998 90 016 67 71"},
            {"11-02-A", "11-B", "11", "ANIQ", "+998 50 055 18 36"},
            {"11-03-A", "11-V", "11", "ANIQ", "+998 33 371 57 15"},
            {"11-04-E", "11-G", "11", "TABIY", "@ibodullayeva18"}
        };

        String insertClassSql = "INSERT INTO classes (code, legacy_code, grade, stream_type, starasta_contact) VALUES (?, ?, ?, ?, ?)";
        try (PreparedStatement ps = conn.prepareStatement(insertClassSql)) {
            for (String[] cd : classesData) {
                ps.setString(1, cd[0]);
                ps.setString(2, cd[1]);
                ps.setInt(3, Integer.parseInt(cd[2]));
                ps.setString(4, cd[3]);
                ps.setString(5, cd[4]);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void seedRolesAndUsers(Connection conn) throws SQLException {
        // Ensure phone and password columns exist in system_users
        try (Statement s = conn.createStatement()) {
            s.execute("ALTER TABLE system_users ADD COLUMN phone TEXT");
        } catch (Exception ignored) {}
        try (Statement s = conn.createStatement()) {
            s.execute("ALTER TABLE system_users ADD COLUMN password TEXT");
        } catch (Exception ignored) {}
        try (Statement s = conn.createStatement()) {
            s.execute("ALTER TABLE events ADD COLUMN participating_classes TEXT");
        } catch (Exception ignored) {}
        try (Statement s = conn.createStatement()) {
            s.execute("ALTER TABLE events ADD COLUMN has_winners INTEGER DEFAULT 0");
        } catch (Exception ignored) {}
        try (Statement s = conn.createStatement()) {
            s.execute("ALTER TABLE events ADD COLUMN winner_first TEXT");
        } catch (Exception ignored) {}
        try (Statement s = conn.createStatement()) {
            s.execute("ALTER TABLE events ADD COLUMN winner_second TEXT");
        } catch (Exception ignored) {}
        try (Statement s = conn.createStatement()) {
            s.execute("ALTER TABLE events ADD COLUMN winner_third TEXT");
        } catch (Exception ignored) {}
        try (Statement s = conn.createStatement()) {
            s.execute("""
                CREATE TABLE IF NOT EXISTS zakovat_teams (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    team_name TEXT NOT NULL,
                    class_code TEXT NOT NULL,
                    captain_name TEXT,
                    score REAL DEFAULT 0,
                    rounds_played INTEGER DEFAULT 0,
                    rank_position INTEGER DEFAULT 0
                )
            """);
        } catch (Exception ignored) {}
        try (Statement s = conn.createStatement()) {
            // Only set default password if password is NULL or blank so user password changes persist across restarts
            s.execute("UPDATE system_users SET username = 'Mr_Life' WHERE id = 1 AND username = 'jonizz_dev'");
            s.execute("UPDATE system_users SET password = 'MrLife2026!' WHERE (id = 1 OR username = 'Mr_Life') AND (password IS NULL OR TRIM(password) = '')");
        } catch (Exception ignored) {}

        // Ensure all Presidential & Administrative roles exist
        String checkRoleSql = "SELECT id FROM roles WHERE name = ?";
        String insertRoleSql = """
            INSERT INTO roles (name, display_name, description, class_scope,
                perm_students_view, perm_students_edit, perm_grades_view, perm_grades_edit,
                perm_certs_view, perm_certs_edit, perm_events_view, perm_events_edit,
                perm_reports_download, perm_roles_manage)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """;

        Object[][] roleDefinitions = new Object[][] {
            // name, display_name, description, class_scope, s_v, s_e, g_v, g_e, c_v, c_e, e_v, e_e, rep_d, rol_m
            {"PREZIDENT", "Maktab prezidenti", "Maktab parlamenti va kengashi rahbari. Strategik qarorlar, farmoyishlar va yakuniy hisobotlarni tasdiqlash.", "ALL", 1, 1, 1, 1, 1, 1, 1, 1, 1, 1},
            {"BOSH_VAZIR", "Bosh vazir", "Vazirliklar faoliyatini muvofiqlashtirish, hukumat majlislari va umumiy vazirliklar KPI monitoringi.", "ALL", 1, 1, 1, 1, 1, 1, 1, 1, 1, 1},
            {"VAZIR_TALIM", "Ta’lim va ilm-fan vaziri", "CHSB baholari, akademik o'zlashtirish, fan to'garaklari va olimpiada natijalari nazorati.", "ALL", 1, 1, 1, 1, 1, 1, 1, 1, 1, 0},
            {"VAZIR_IT", "Raqamli texnologiyalar va IT vaziri", "Maktab tahliliy platformasi, IT sertifikatlari, Telegram bot, kiberxavfsizlik va axborot tizimi.", "ALL", 1, 1, 1, 1, 1, 1, 1, 1, 1, 1},
            {"VAZIR_SPORT", "Sport vaziri", "Sport musobaqalari, spartakiadalar, jismoniy tayyorgarlik normativlari va sog'lomlashtirish normativlari.", "ALL", 1, 0, 1, 0, 1, 0, 1, 1, 1, 0},
            {"VAZIR_EKOLOGIYA", "Ekologiya vaziri", "'Yashil Maktab' loyihasi, obodonlashtirish, eko-reydlar, chiqindilarni saralash va ijtimoiy volontyorlik.", "ALL", 1, 0, 1, 0, 1, 0, 1, 1, 1, 0},
            {"VAZIR_ICHKI_TASHQI", "Ichki va tashqi ishlar vaziri", "Maktab ichki tartib-intizomi, davomat nazorati, formalar va tashqi mehmonlar protokoli.", "ALL", 1, 1, 1, 0, 1, 0, 1, 1, 1, 0},
            {"VAZIR_QIZLAR", "Qizlar masalalari vaziri", "'Lobar qizlar' klubi, yetakchilik, hunarmandchilik va iqtidorli qizlar monitoringi.", "ALL", 1, 1, 1, 0, 1, 1, 1, 1, 1, 0},
            {"MASLAXATCHI_STRATEGIYA", "Strategik rivojlanish va maslahatlar maslahatchisi", "Maktab rivojlanish strategiyasi, reyting prognozlari, SWOT-tahlil va tahliliy tavsiyalar.", "ALL", 1, 1, 1, 1, 1, 1, 1, 1, 1, 1},
            {"VAZIR_INNOVATSIYA", "Fan va innovatsiyalar vaziri", "STEM loyihalari, robototexnika, ixtirolar va ilmiy startaplar boshqaruvi.", "ALL", 1, 0, 1, 1, 1, 1, 1, 1, 1, 0},
            {"ANALITIK", "Bosh analitik (Maktab tahlilchisi)", "Maktab bo'yicha to'liq ma'muriy, tahliliy va boshqaruv huquqlari.", "ALL", 1, 1, 1, 1, 1, 1, 1, 1, 1, 1},
            {"SARDOR", "Sinf sardori (Klasskom)", "O'z sinfi o'quvchilari ma'lumotlarini kiritish va sertifikatlarini yuborish.", "CLASS_ONLY", 1, 1, 1, 0, 1, 1, 1, 0, 1, 0},
            {"USTOZ", "Ustoz / Kuzatuvchi", "O'quvchilar va sinflar ko'rsatkichlarini faqat ko'rish va hisobotlarni yuklab olish.", "ALL", 1, 0, 1, 0, 1, 0, 1, 0, 1, 0}
        };

        for (Object[] rDef : roleDefinitions) {
            String rName = (String) rDef[0];
            try (PreparedStatement psCheck = conn.prepareStatement(checkRoleSql)) {
                psCheck.setString(1, rName);
                try (ResultSet rs = psCheck.executeQuery()) {
                    if (!rs.next()) {
                        try (PreparedStatement psIns = conn.prepareStatement(insertRoleSql)) {
                            psIns.setString(1, (String) rDef[0]);
                            psIns.setString(2, (String) rDef[1]);
                            psIns.setString(3, (String) rDef[2]);
                            psIns.setString(4, (String) rDef[3]);
                            psIns.setInt(5, (Integer) rDef[4]);
                            psIns.setInt(6, (Integer) rDef[5]);
                            psIns.setInt(7, (Integer) rDef[6]);
                            psIns.setInt(8, (Integer) rDef[7]);
                            psIns.setInt(9, (Integer) rDef[8]);
                            psIns.setInt(10, (Integer) rDef[9]);
                            psIns.setInt(11, (Integer) rDef[10]);
                            psIns.setInt(12, (Integer) rDef[11]);
                            psIns.setInt(13, (Integer) rDef[12]);
                            psIns.setInt(14, (Integer) rDef[13]);
                            psIns.executeUpdate();
                        }
                    }
                }
            }
        }

        // Official Chief Analyst & IT Minister (User account)
        // username, full_name, role_name, class_code, phone, telegram_contact
        Object[][] cabinetMembers = new Object[][] {
            {"Mr_Life", "To'xtayev Jahongir O'ktam o'g'li", "VAZIR_IT", "9-02-A", "+998 90 322 67 64", "@jonizz_devvvv"}
        };

        String checkUserSql = "SELECT id FROM system_users WHERE username = ?";
        String insertUserSql = "INSERT INTO system_users (username, full_name, role_id, class_code, phone, telegram_contact, active, password) VALUES (?, ?, ?, ?, ?, ?, 1, 'MrLife2026!')";

        for (Object[] mem : cabinetMembers) {
            String uName = (String) mem[0];
            String fName = (String) mem[1];
            String rName = (String) mem[2];
            String cCode = (String) mem[3];
            String phone = (String) mem[4];
            String tg = (String) mem[5];

            // find role id
            Long roleId = null;
            try (PreparedStatement psR = conn.prepareStatement("SELECT id FROM roles WHERE name = ?")) {
                psR.setString(1, rName);
                try (ResultSet rs = psR.executeQuery()) {
                    if (rs.next()) roleId = rs.getLong("id");
                }
            }
            if (roleId == null) continue;

            try (PreparedStatement psCheck = conn.prepareStatement(checkUserSql)) {
                psCheck.setString(1, uName);
                try (ResultSet rs = psCheck.executeQuery()) {
                    if (!rs.next()) {
                        // insert only if not present so admin edits persist
                        try (PreparedStatement psIn = conn.prepareStatement(insertUserSql)) {
                            psIn.setString(1, uName);
                            psIn.setString(2, fName);
                            psIn.setLong(3, roleId);
                            psIn.setString(4, cCode);
                            psIn.setString(5, phone);
                            psIn.setString(6, tg);
                            psIn.executeUpdate();
                        }
                    }
                }
            }
        }
    }

    private void migrateEventParticipantsTable(Connection conn) {
        boolean needsRebuild = false;
        boolean hasFullName = false;
        boolean hasClassCode = false;
        boolean hasIsMinister = false;

        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery("PRAGMA table_info(event_participants)")) {
            while (rs.next()) {
                String col = rs.getString("name");
                int notNull = rs.getInt("notnull");
                if ("student_id".equalsIgnoreCase(col) && notNull == 1) {
                    needsRebuild = true;
                }
                if ("full_name".equalsIgnoreCase(col)) hasFullName = true;
                if ("class_code".equalsIgnoreCase(col)) hasClassCode = true;
                if ("is_minister".equalsIgnoreCase(col)) hasIsMinister = true;
            }
        } catch (SQLException e) {
            e.printStackTrace();
            return;
        }

        if (needsRebuild) {
            try (Statement s = conn.createStatement()) {
                s.execute("PRAGMA foreign_keys = OFF;");
                s.execute("DROP TABLE IF EXISTS event_participants_new;");
                s.execute("""
                    CREATE TABLE event_participants_new (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        event_id INTEGER NOT NULL,
                        student_id INTEGER,
                        full_name TEXT,
                        class_code TEXT,
                        attendance TEXT DEFAULT 'QATNASHDI',
                        role_or_result TEXT,
                        is_minister INTEGER DEFAULT 0,
                        FOREIGN KEY(event_id) REFERENCES events(id) ON DELETE CASCADE,
                        FOREIGN KEY(student_id) REFERENCES students(id) ON DELETE CASCADE
                    );
                """);
                String fnExpr = hasFullName ? "full_name" : "NULL";
                String ccExpr = hasClassCode ? "class_code" : "NULL";
                String imExpr = hasIsMinister ? "is_minister" : "0";
                s.execute("INSERT INTO event_participants_new (id, event_id, student_id, full_name, class_code, attendance, role_or_result, is_minister) "
                        + "SELECT id, event_id, student_id, " + fnExpr + ", " + ccExpr + ", attendance, role_or_result, " + imExpr + " FROM event_participants;");
                s.execute("DROP TABLE event_participants;");
                s.execute("ALTER TABLE event_participants_new RENAME TO event_participants;");
                s.execute("PRAGMA foreign_keys = ON;");
                System.out.println("Migrated event_participants table successfully (nullable student_id + minister columns).");
            } catch (SQLException e) {
                e.printStackTrace();
            }
        } else {
            if (!hasFullName) {
                try (Statement s = conn.createStatement()) { s.execute("ALTER TABLE event_participants ADD COLUMN full_name TEXT"); } catch (Exception ignored) {}
            }
            if (!hasClassCode) {
                try (Statement s = conn.createStatement()) { s.execute("ALTER TABLE event_participants ADD COLUMN class_code TEXT"); } catch (Exception ignored) {}
            }
            if (!hasIsMinister) {
                try (Statement s = conn.createStatement()) { s.execute("ALTER TABLE event_participants ADD COLUMN is_minister INTEGER DEFAULT 0"); } catch (Exception ignored) {}
            }
        }
    }

    private void migrateCertificatesTable(Connection conn) {
        java.util.Set<String> cols = new java.util.HashSet<>();
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery("PRAGMA table_info(certificates)")) {
            while (rs.next()) {
                cols.add(rs.getString("name").toLowerCase());
            }
        } catch (SQLException e) {
            e.printStackTrace();
            return;
        }
        String[][] migrations = new String[][] {
            {"status", "ALTER TABLE certificates ADD COLUMN status TEXT DEFAULT 'TASDIQLANGAN'"},
            {"review_note", "ALTER TABLE certificates ADD COLUMN review_note TEXT"},
            {"reviewed_by", "ALTER TABLE certificates ADD COLUMN reviewed_by TEXT"},
            {"reviewed_at", "ALTER TABLE certificates ADD COLUMN reviewed_at TEXT"},
            {"submitted_chat_id", "ALTER TABLE certificates ADD COLUMN submitted_chat_id INTEGER"},
            {"qr_content", "ALTER TABLE certificates ADD COLUMN qr_content TEXT"},
            {"qr_detected", "ALTER TABLE certificates ADD COLUMN qr_detected INTEGER DEFAULT 0"},
            {"file_sha256", "ALTER TABLE certificates ADD COLUMN file_sha256 TEXT"},
            {"image_phash", "ALTER TABLE certificates ADD COLUMN image_phash TEXT"},
            {"trust_score", "ALTER TABLE certificates ADD COLUMN trust_score INTEGER DEFAULT -1"},
            {"forensic_verdict", "ALTER TABLE certificates ADD COLUMN forensic_verdict TEXT"},
            {"forensic_summary", "ALTER TABLE certificates ADD COLUMN forensic_summary TEXT"},
            {"forensic_details", "ALTER TABLE certificates ADD COLUMN forensic_details TEXT"}
        };
        for (String[] m : migrations) {
            if (!cols.contains(m[0])) {
                try (Statement s = conn.createStatement()) {
                    s.execute(m[1]);
                } catch (Exception ignored) {}
            }
        }
        try (Statement s = conn.createStatement()) {
            s.execute("UPDATE certificates SET status = CASE WHEN verified = 1 THEN 'TASDIQLANGAN' ELSE 'KUTILMOQDA' END WHERE status IS NULL OR TRIM(status) = ''");
        } catch (Exception ignored) {}
    }

    public String getSetting(String key) {
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT setting_value FROM app_settings WHERE setting_key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return rs.getString("setting_value");
            }
        } catch (Exception ignored) {}
        return "";
    }

    public void setSetting(String key, String value) {
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("INSERT OR REPLACE INTO app_settings (setting_key, setting_value) VALUES (?, ?)")) {
            ps.setString(1, key);
            ps.setString(2, value != null ? value.trim() : "");
            ps.executeUpdate();
        } catch (Exception ignored) {}
    }
}
