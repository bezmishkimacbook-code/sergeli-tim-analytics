package uz.sergelitim.analytics.service;

import org.springframework.stereotype.Service;
import uz.sergelitim.analytics.model.*;

import java.util.*;
import java.util.stream.Collectors;

@Service
public class ReportCatalogService {

    private final StudentService studentService;
    private final CertificateService certificateService;
    private final BsbChsbService bsbChsbService;
    private final EventService eventService;
    private final ClassService classService;
    private final RoleService roleService;
    private final ZakovatService zakovatService;

    private final List<Map<String, Object>> catalog = new ArrayList<>();

    public ReportCatalogService(StudentService studentService,
                                CertificateService certificateService,
                                BsbChsbService bsbChsbService,
                                EventService eventService,
                                ClassService classService,
                                RoleService roleService,
                                ZakovatService zakovatService) {
        this.studentService = studentService;
        this.certificateService = certificateService;
        this.bsbChsbService = bsbChsbService;
        this.eventService = eventService;
        this.classService = classService;
        this.roleService = roleService;
        this.zakovatService = zakovatService;
        initCatalog();
    }

    private void addReport(String code, String title, String category, String categoryName,
                           String responsible, String description, List<String> indicators, String targetScope) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("code", code);
        r.put("title", title);
        r.put("category", category);
        r.put("categoryName", categoryName);
        r.put("responsible", responsible);
        r.put("description", description);
        r.put("indicators", indicators);
        r.put("targetScope", targetScope);
        r.put("formats", List.of("xlsx", "docx", "pdf", "csv", "json"));
        catalog.add(r);
    }

    private void initCatalog() {
        catalog.clear();

        // ====================================================
        // 1. TADBIR HISOBOTLARI (Tadbirlar va Davomat)
        // ====================================================
        addReport("EV-01", "Tadbirlar monitoringi, ishtirokchi sinflar va davomat pasporti",
                "TADBIR", "Tadbirlar va Davomat", "Ichki va tashqi ishlar vaziri",
                "Maktab tadbiri bo'yicha jami ro'yxatga olinganlar, haqiqatda qatnashganlar, ishtirok etgan barcha sinflar to'liq ro'yxati va davomat foizi.",
                List.of("Jami ro'yxatdagilar", "Qatnashganlar", "Davomat %", "Ishtirok etgan sinflar soni", "Qamrov ro'yxati"), "event");

        addReport("EV-02", "Sinflar kesimida tadbirlar davomati va faollik tahlili",
                "TADBIR", "Tadbirlar va Davomat", "Bosh vazir",
                "Har bir sinfning tadbirdagi jamoaviy ishtiroki, kelganlar va kelmaganlar nisbati bo'yicha sinflararo qiyosiy davomat matritsasi.",
                List.of("Sinf kodi", "Ro'yxatdagilar", "Qatnashganlar", "Qatnashmaganlar", "Sinf davomati %"), "event");

        addReport("EV-03", "Tadbirlarga sababsiz qatnashmagan o'quvchilar va intizomiy audit",
                "TADBIR", "Tadbirlar va Davomat", "Ichki va tashqi ishlar vaziri",
                "Tadbirlarga ro'yxatdan o'tib, kelmagan o'quvchilar ro'yxati, sabablar tahlili va sinf rahbarlari uchun profilaktik choralar.",
                List.of("O'quvchi F.I.SH.", "Sinfi", "Qatnashmaganlik holati", "Kechikishlar", "Tavsiyalar"), "event");

        // ====================================================
        // 2. CHSB VA AKADEMIK BAHOLASH (CHSB maks 40, Yakuniy maks 100)
        // ====================================================
        addReport("CHSB-01", "CHSB (maks 40) va Yakuniy ballar (maks 100) akademik balansi",
                "CHSB", "CHSB va Baholar", "Ta’lim va ilm-fan vaziri",
                "Maktab bo'yicha barcha sinflar kesimida CHSB (maks 40) va Yakuniy baholar (maks 100) taqsimoti, o'rtacha ballar va o'zlashtirish sifat ko'rsatkichi.",
                List.of("O'rtacha CHSB (maks 40)", "O'rtacha yakuniy ball (maks 100)", "A'lochilar ulushi %", "O'zlashtirish sifati"), "school");

        addReport("CHSB-02", "Fanlar kesimida chuqurlashtirilgan CHSB reytingi",
                "CHSB", "CHSB va Baholar", "Ta’lim va ilm-fan vaziri",
                "Ixtisoslashtirilgan fanlar (Matematika, Fizika, Ona tili, Ingliz tili, Informatika) bo'yicha CHSB topshirish dinamikasi va natijalar tahlili.",
                List.of("Fan nomi", "Topshirganlar", "O'rtacha CHSB", "Maksimal ball", "Sifat ko'rsatkichi"), "school");

        addReport("CHSB-03", "Akademik toifalar tahlili: A'lochilar (86-100) va Xavf guruhi (<60)",
                "CHSB", "CHSB va Baholar", "Ta’lim va ilm-fan vaziri",
                "O'quvchilarning yakuniy ko'rsatkichlari bo'yicha toifalarga taqsimoti: A'lochilar (86-100), Yaxshi (71-85), Qoniqarli (60-70) va Xavf guruhi (<60).",
                List.of("A'lochilar soni", "Yaxshi baho egalari", "Xavf ostidagilar (<60)", "Individual tavsiyalar"), "school");

        addReport("CHSB-04", "Sinflararo akademik bellashuv va parallel reytingi",
                "CHSB", "CHSB va Baholar", "Bosh analitik (J. To'xtayev)",
                "5-11 sinflar va parallellar kesimida o'rtacha ballar, o'rinlar solishtirmasi va eng ilg'or sinflar reytingi.",
                List.of("Sinf kodi", "O'quvchilar soni", "O'rtacha CHSB", "O'rtacha yakuniy", "Reyting o'rni"), "school");

        // ====================================================
        // 3. VAZIRLAR FAOLIYATI VA PREZIDENTLIK KENGASHI (KPI)
        // ====================================================
        addReport("CAB-01", "Maktab Parlamenti va Vazirlar Mahkamasi umumiy faoliyat hisoboti",
                "VAZIRLIK", "Vazirlar Faoliyati", "Maktab ma'muriyati",
                "Maktab parlamenti, Bosh vazir va barcha vazirliklarning umumiy faollik ko'rsatkichi, tashabbuslari va ijro intizomi reytingi.",
                List.of("Vazirlik nomi", "Vazir / Mas'ul (F.I.SH.)", "Telefon", "Sinf", "Holati"), "school");

        addReport("CAB-02", "Vazirliklar kesimida topshiriqlar ijrosi va choraklik rejalar auditi",
                "VAZIRLIK", "Vazirlar Faoliyati", "Bosh vazir",
                "Har bir vazirga yuklatilgan strategik yo'nalishlar (IT, Ta'lim, Sport, Ekologiya, Qizlar masalalari va h.k.) bo'yicha amalga oshirilgan ishlar reyestri.",
                List.of("Berilgan topshiriqlar", "Bajarilgan tashabbuslar", "Ijro foizi %", "Bosh vazir xulosasi"), "school");

        addReport("CAB-03", "Ichki va tashqi ishlar vazirligi: Maktab intizomi va davomat nazorati",
                "VAZIRLIK", "Vazirlar Faoliyati", "Ichki va tashqi ishlar vaziri",
                "Darslarga o'z vaqtida kelish, kechikishlar, forma kiyish intizomi va maktab ichki tartib-qoidalariga rioya etish monitoringi.",
                List.of("Kechikishlar statistikasi", "Namunali sinflar", "Qoidabuzarliklar", "Intizomiy xulosa"), "school");

        addReport("CAB-04", "Raqamli IT vazirligi: Axborot tizimi xavfsizligi, bot va ma'lumotlar bazasi",
                "VAZIRLIK", "Vazirlar Faoliyati", "Raqamli IT vaziri",
                "Sergeli TIM tahliliy portali faoliyati, Telegram bot orqali sertifikat yuklamalari, kiberxavfsizlik va server barqarorligi tahlili.",
                List.of("Bot so'rovlari", "Qabul qilingan sertifikatlar", "Tizim barqarorligi %", "Baza xavfsizligi"), "school");

        // ====================================================
        // 4. CHEMPIONATLAR (SPORT FULL)
        // ====================================================
        addReport("SPORT-01", "Maktab sport ligasi va Chempionatlar yakuniy sarhisobi (Sport Full)",
                "SPORT", "Chempionatlar (Sport Full)", "Sport vaziri",
                "Futbol, Voleybol, Basketbol, Shaxmat, Stol tennisi va Yengil atletika bo'yicha maktab spartakiadasi, sinflararo umumjamoa reytingi va medallar hisobi.",
                List.of("Musobaqalar soni", "Qatnashgan o'quvchilar", "Medallar jamg'armasi", "Chempion sinflar"), "event");

        addReport("SPORT-02", "Futbol va Voleybol chempionati: Sinflar jamoalari turnir jadvali",
                "SPORT", "Chempionatlar (Sport Full)", "Sport vaziri",
                "Sinflar jamoalari o'rtasidagi liga o'yinlari: o'tkazilgan o'yinlar, g'alaba, durang, mag'lubiyat, urilgan/o'tkazib yuborilgan to'plar va ochkolar jadvali.",
                List.of("Jamoa (Sinf)", "O'yinlar", "G'alaba", "Durang", "Mag'lubiyat", "To'plangan ochkolar"), "event");

        addReport("SPORT-03", "Shaxmat va Shoshka birinchiligi yakuniy protokoli",
                "SPORT", "Chempionatlar (Sport Full)", "Sport vaziri",
                "Maktab o'quvchilari o'rtasida aqliy sport turlari (Shaxmat/Shoshka) bo'yicha o'tkazilgan shaxsiy va jamoaviy birinchilik g'oliblari reyestri.",
                List.of("G'olib F.I.SH.", "Sinfi", "Turnir turi", "To'plangan ochkolar", "Egallagan o'rni (1, 2, 3)"), "event");

        addReport("SPORT-04", "Sport vazirligi: Jismoniy tayyorgarlik va sog'lomlashtirish normativlari",
                "SPORT", "Chempionatlar (Sport Full)", "Sport vaziri",
                "O'quvchilarning yugurish, turnikda tortilish, sakrash bo'yicha davlat sog'lomlashtirish normativlarini bajarganlik darajasi tahlili.",
                List.of("Normativ topshirganlar", "A'lo bajarganlar %", "Qoniqarli %", "Tavsiyalar"), "school");

        // ====================================================
        // 5. ZAKOVAT LIGALARI (5-6-7 | 8-9-10-11)
        // ====================================================
        addReport("ZAK-01", "Zakovat Kichik Ligasi (5, 6, 7-sinflar) turnir jadvali va sarhisobi",
                "ZAKOVAT", "Zakovat Ligalari (5-7 | 8-11)", "Ta’lim va ilm-fan vaziri",
                "5-6-7 sinf jamoalari o'rtasidagi Zakovat intellektual o'yini: o'tkazilgan turlar, to'g'ri javoblar soni, to'plangan ochkolar va Kichik liga chempioni.",
                List.of("Jamoa nomi (Sinf)", "Turlar soni", "To'g'ri javoblar", "Ochkolar", "Kichik liga o'rni"), "event");

        addReport("ZAK-02", "Zakovat Katta Ligasi (8, 9, 10, 11-sinflar) chempionati yakuniy protokoli",
                "ZAKOVAT", "Zakovat Ligalari (5-7 | 8-11)", "Ta’lim va ilm-fan vaziri",
                "8-9-10-11 sinf jamoalari o'rtasidagi yuqori saviyali intellektual janglar sarhisobi, savollar murakkabligi, chempion jamoa va topshiriqlar protokoli.",
                List.of("Jamoa nomi (Sinf)", "Sardor F.I.SH.", "Jami ochkolar", "Reyting balli", "Katta liga chempioni"), "event");

        addReport("ZAK-03", "Zakovat intellektual o'yinlari: Savollar statistikasi va eng yaxshi bilimdonlar",
                "ZAKOVAT", "Zakovat Ligalari (5-7 | 8-11)", "Fan va innovatsiyalar vaziri",
                "O'yinlarda eng ko'p to'g'ri javob topgan yakka bilimdonlar, intellektual tezkorlik va faxriy Zakovat kubogi sohiblari ro'yxati.",
                List.of("Eng yaxshi bilimdon", "Sinfi", "To'g'ri topilgan savollar soni", "Diplom va mukofotlar"), "school");

        // ====================================================
        // 6. XALQARO VA RESPUBLIKA SERTIFIKATLARI
        // ====================================================
        addReport("CERT-01", "Xalqaro va respublika sertifikatlari umumiy reyestri (IELTS, SAT, CEFR, IT)",
                "SERTIFIKAT", "Sertifikatlar Reyestri", "Raqamli IT vaziri",
                "Maktab bo'yicha barcha o'quvchilarning IELTS, SAT, CEFR, IT va fan olimpiadasi sertifikatlari to'liq reyestri va sinflar kesimi.",
                List.of("Jami sertifikatlar", "IELTS / SAT / CEFR", "IT sertifikatlari", "Sinflar qamrovi"), "school");

        addReport("CERT-02", "Sinflar kesimida sertifikat faolligi va yetakchi o'quvchilar reytingi",
                "SERTIFIKAT", "Sertifikatlar Reyestri", "Bosh analitik (J. To'xtayev)",
                "Har bir sinf va parallel kesimida sertifikatga ega o'quvchilar soni, eng faol sinflar va Top o'quvchilar ro'yxati.",
                List.of("Sinf kodi", "Sertifikatlar soni", "Top o'quvchilar", "Yo'nalishlar taqsimoti"), "school");
    }

    public List<Map<String, Object>> getAllReports() {
        return Collections.unmodifiableList(catalog);
    }

    public Map<String, Object> getReportByCode(String code) {
        if (code == null) return null;
        for (Map<String, Object> r : catalog) {
            if (code.equalsIgnoreCase((String) r.get("code"))) {
                return r;
            }
        }
        return null;
    }

    public Map<String, Object> getReportPreview(String code) {
        Map<String, Object> rep = getReportByCode(code);
        if (rep == null) return Collections.emptyMap();

        Map<String, Object> preview = new LinkedHashMap<>(rep);
        String category = (String) rep.get("category");
        String targetScope = (String) rep.get("targetScope");

        List<Student> students = studentService.getAllStudents();
        List<Certificate> certs = certificateService.getAllCertificates();
        List<SchoolEvent> events = eventService.getAllEvents();
        List<SchoolClass> classes = classService.getAllClasses();

        Map<String, Object> stats = new LinkedHashMap<>();

        if ("TADBIR".equalsIgnoreCase(category) || ("SPORT".equalsIgnoreCase(category) && "event".equalsIgnoreCase(targetScope))) {
            stats.put("isEvent", true);
            stats.put("totalEvents", events.size());

            SchoolEvent ev = "SPORT".equalsIgnoreCase(category)
                    ? events.stream().filter(e -> (e.getCategory() != null && e.getCategory().toLowerCase().contains("sport")) || (e.getTitle() != null && e.getTitle().toLowerCase().contains("sport"))).findFirst().orElse(!events.isEmpty() ? events.get(0) : null)
                    : (!events.isEmpty() ? events.get(0) : null);
            if (ev != null) {
                List<EventParticipant> parts = eventService.getParticipants(ev.getId());
                long attended = parts.stream().filter(p -> "QATNASHDI".equalsIgnoreCase(p.getAttendance())).count();
                long absent = parts.size() - attended;
                double rate = parts.isEmpty() ? 0.0 : Math.round((attended * 1000.0) / parts.size()) / 10.0;
                List<String> distinctClasses = new ArrayList<>();
                if (ev.getParticipatingClasses() != null && !ev.getParticipatingClasses().isBlank()) {
                    for (String cc : ev.getParticipatingClasses().split(",")) {
                        if (!cc.trim().isBlank()) distinctClasses.add(cc.trim());
                    }
                } else {
                    distinctClasses.addAll(parts.stream()
                            .map(EventParticipant::getClassCode)
                            .filter(c -> c != null && !c.isBlank())
                            .distinct()
                            .sorted()
                            .toList());
                }

                stats.put("selectedEventTitle", ev.getTitle());
                stats.put("eventDate", ev.getEventDate() != null ? ev.getEventDate() : "-");
                stats.put("eventLocation", ev.getLocation() != null ? ev.getLocation() : "Maktab");
                stats.put("totalRegistered", parts.size());
                stats.put("attendedCount", attended);
                stats.put("absentCount", absent);
                stats.put("attendanceRate", rate);
                stats.put("participatingClassesCount", distinctClasses.size());
                stats.put("participatingClasses", distinctClasses);
                stats.put("participatingClassesStr", distinctClasses.isEmpty() ? "Aniqlanmagan" : String.join(", ", distinctClasses));

                List<Map<String, Object>> rows = new ArrayList<>();
                for (int i = 0; i < Math.min(12, parts.size()); i++) {
                    EventParticipant ep = parts.get(i);
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", ep.getId());
                    row.put("fullName", ep.getStudentName());
                    row.put("classCode", ep.getClassCode());
                    row.put("roleOrResult", ep.getRoleOrResult() != null ? ep.getRoleOrResult() : "Ishtirokchi");
                    row.put("attendance", "QATNASHDI".equalsIgnoreCase(ep.getAttendance()) ? "Qatnashdi" : "Qatnashmadi");
                    rows.add(row);
                }
                preview.put("previewRows", rows);
            } else {
                stats.put("selectedEventTitle", "Hozircha tadbirlar kiritilmagan");
                preview.put("previewRows", Collections.emptyList());
            }
        } else if ("ZAKOVAT".equalsIgnoreCase(category)) {
            List<ZakovatTeam> teams = zakovatService != null ? zakovatService.getAllTeams() : Collections.emptyList();
            stats.put("isEvent", false);
            stats.put("isZakovat", true);
            stats.put("totalStudents", students.size());
            stats.put("totalCerts", certs.size());
            stats.put("totalTeams", teams.size());
            stats.put("totalClasses", classes.size());
            stats.put("avgChsb", Math.round(students.stream().mapToDouble(Student::getAvgChsb).filter(v -> v > 0).average().orElse(0.0) * 10.0) / 10.0);
            stats.put("avgFinal", Math.round(students.stream().mapToDouble(Student::getAvgFinal).filter(v -> v > 0).average().orElse(0.0) * 10.0) / 10.0);

            List<Map<String, Object>> rows = new ArrayList<>();
            for (ZakovatTeam t : teams) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", t.getId());
                row.put("fullName", t.getTeamName() + (t.getCaptainName() != null && !t.getCaptainName().isBlank() ? " (" + t.getCaptainName() + ")" : ""));
                row.put("classCode", t.getClassCode());
                row.put("certCount", t.getRoundsPlayed());
                row.put("avgChsb", t.getScore());
                row.put("avgFinal", t.getRankPosition());
                row.put("phone", "-");
                rows.add(row);
            }
            preview.put("previewRows", rows);
        } else if ("VAZIRLIK".equalsIgnoreCase(category)) {
            List<SystemUser> cabinet = roleService.getCabinetMembers();
            long activeCabinet = cabinet.stream().filter(SystemUser::isActive).count();
            stats.put("isEvent", false);
            stats.put("isCabinet", true);
            stats.put("totalMinisters", cabinet.size());
            stats.put("activeMinisters", activeCabinet);
            stats.put("totalClasses", classes.size());
            stats.put("totalStudents", students.size());
            stats.put("totalCerts", certs.size());
            stats.put("avgChsb", Math.round(students.stream().mapToDouble(Student::getAvgChsb).filter(v -> v > 0).average().orElse(0.0) * 10.0) / 10.0);
            stats.put("avgFinal", Math.round(students.stream().mapToDouble(Student::getAvgFinal).filter(v -> v > 0).average().orElse(0.0) * 10.0) / 10.0);

            List<Map<String, Object>> rows = new ArrayList<>();
            for (SystemUser u : cabinet) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", u.getId());
                row.put("fullName", u.getFullName() + " — " + (u.getRoleDisplayName() != null ? u.getRoleDisplayName() : u.getRoleName()));
                row.put("classCode", u.getClassCode() != null ? u.getClassCode() : "Maktab");
                row.put("certCount", u.isActive() ? 1 : 0);
                row.put("avgChsb", "-");
                row.put("avgFinal", u.isActive() ? "Faol" : "Nofaol");
                row.put("phone", u.getPhone() != null ? u.getPhone() : "-");
                rows.add(row);
            }
            preview.put("previewRows", rows);
        } else {
            // CHSB / SERTIFIKAT / Academic
            int totalStudents = students.size();
            int totalCerts = certs.size();
            int totalEvents = events.size();

            double avgFinal = students.stream().mapToDouble(Student::getAvgFinal).filter(v -> v > 0).average().orElse(0.0);
            double avgChsb = students.stream().mapToDouble(Student::getAvgChsb).filter(v -> v > 0).average().orElse(0.0);

            long atRiskCount = students.stream().filter(s -> s.getAvgFinal() > 0 && s.getAvgFinal() < 60).count();
            long honorsCount = students.stream().filter(s -> s.getAvgFinal() >= 86).count();

            stats.put("isEvent", false);
            stats.put("totalStudents", totalStudents);
            stats.put("totalCerts", totalCerts);
            stats.put("totalEvents", totalEvents);
            stats.put("totalClasses", classes.size());
            stats.put("avgFinal", Math.round(avgFinal * 10.0) / 10.0);
            stats.put("avgChsb", Math.round(avgChsb * 10.0) / 10.0);
            stats.put("atRiskCount", atRiskCount);
            stats.put("honorsCount", honorsCount);

            List<Map<String, Object>> rows = new ArrayList<>();
            for (int i = 0; i < Math.min(10, students.size()); i++) {
                Student s = students.get(i);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", s.getId());
                row.put("fullName", s.getFullName());
                row.put("classCode", s.getClassCode());
                row.put("certCount", s.getCertCount());
                row.put("avgChsb", s.getAvgChsb());
                row.put("avgFinal", s.getAvgFinal());
                row.put("phone", s.getPhone());
                rows.add(row);
            }
            preview.put("previewRows", rows);
        }

        preview.put("stats", stats);
        return preview;
    }
}
