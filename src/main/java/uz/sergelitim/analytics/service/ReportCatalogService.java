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
        addReport("ZAK-00", "Zakovat Ligalari FULL — Katta (8-10) va Kichik (5-7) liga to'liq hisoboti",
                "ZAKOVAT", "Zakovat Ligalari (5-7 | 8-11)", "Ta’lim va ilm-fan vaziri",
                "Maktabning barcha 20 ta Zakovat jamoasi (Katta liga 13 jamoa + Kichik liga 7 jamoa): ochkolar, turlar, o'rinlar va to'liq tarkiblar.",
                List.of("Katta liga (8-10)", "Kichik liga (5-7)", "Jami jamoalar", "Ochkolar va o'rinlar"), "zakovat");

        addReport("ZAK-01", "Zakovat Kichik Ligasi (5, 6, 7-sinflar) turnir jadvali va sarhisobi",
                "ZAKOVAT", "Zakovat Ligalari (5-7 | 8-11)", "Ta’lim va ilm-fan vaziri",
                "5-6-7 sinf jamoalari o'rtasidagi Zakovat intellektual o'yini: o'tkazilgan turlar, to'g'ri javoblar soni, to'plangan ochkolar va Kichik liga chempioni.",
                List.of("Jamoa nomi (Sinf)", "Turlar soni", "To'g'ri javoblar", "Ochkolar", "Kichik liga o'rni"), "zakovat");

        addReport("ZAK-02", "Zakovat Katta Ligasi (8, 9, 10, 11-sinflar) chempionati yakuniy protokoli",
                "ZAKOVAT", "Zakovat Ligalari (5-7 | 8-11)", "Ta’lim va ilm-fan vaziri",
                "8-9-10-11 sinf jamoalari o'rtasidagi yuqori saviyali intellektual janglar sarhisobi, savollar murakkabligi, chempion jamoa va topshiriqlar protokoli.",
                List.of("Jamoa nomi (Sinf)", "Sardor F.I.SH.", "Jami ochkolar", "Reyting balli", "Katta liga chempioni"), "zakovat");

        addReport("ZAK-03", "Zakovat intellektual o'yinlari: Savollar statistikasi va eng yaxshi bilimdonlar",
                "ZAKOVAT", "Zakovat Ligalari (5-7 | 8-11)", "Fan va innovatsiyalar vaziri",
                "O'yinlarda eng ko'p to'g'ri javob topgan yakka bilimdonlar, intellektual tezkorlik va faxriy Zakovat kubogi sohiblari ro'yxati.",
                List.of("Eng yaxshi bilimdon", "Sinfi", "To'g'ri topilgan savollar soni", "Diplom va mukofotlar"), "zakovat");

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
        List<Certificate> certs = certificateService.getVerifiedCertificates();
        List<SchoolEvent> events = eventService.getAllEvents();
        List<SchoolClass> classes = classService.getAllClasses();

        Map<String, Object> stats = new LinkedHashMap<>();

        if ("SPORT".equalsIgnoreCase(category)) {
            List<SchoolEvent> sportEvents = events.stream()
                    .filter(e -> (e.getCategory() != null && e.getCategory().toLowerCase().contains("sport"))
                            || (e.getTitle() != null && (e.getTitle().toLowerCase().contains("sport") || e.getTitle().toLowerCase().contains("futbol") || e.getTitle().toLowerCase().contains("kubok"))))
                    .toList();
            stats.put("previewType", "SPORT");
            stats.put("totalSportEvents", sportEvents.size());
            stats.put("completedCount", sportEvents.stream().filter(e -> "OTKAZILGAN".equalsIgnoreCase(e.getStatus())).count());
            String champ = sportEvents.stream().filter(e -> e.isHasWinners() && e.getWinnerFirst() != null && !e.getWinnerFirst().isBlank())
                    .map(SchoolEvent::getWinnerFirst).findFirst().orElse("-");
            stats.put("championClass", champ);

            List<Map<String, Object>> rows = new ArrayList<>();
            for (SchoolEvent ev : sportEvents) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("title", ev.getTitle());
                row.put("eventDate", ev.getEventDate() != null ? ev.getEventDate() : "-");
                row.put("location", ev.getLocation() != null ? ev.getLocation() : "-");
                row.put("winnerFirst", ev.isHasWinners() && ev.getWinnerFirst() != null && !ev.getWinnerFirst().isBlank() ? ev.getWinnerFirst() : "-");
                row.put("winnerSecond", ev.isHasWinners() && ev.getWinnerSecond() != null && !ev.getWinnerSecond().isBlank() ? ev.getWinnerSecond() : "-");
                row.put("winnerThird", ev.isHasWinners() && ev.getWinnerThird() != null && !ev.getWinnerThird().isBlank() ? ev.getWinnerThird() : "-");
                row.put("status", ev.getStatus() != null ? ev.getStatus() : "-");
                rows.add(row);
            }
            preview.put("previewRows", rows);
        } else if ("TADBIR".equalsIgnoreCase(category)) {
            stats.put("previewType", "EVENTS_LIST");
            stats.put("totalEvents", events.size());
            stats.put("completedEvents", events.stream().filter(e -> "OTKAZILGAN".equalsIgnoreCase(e.getStatus())).count());
            stats.put("plannedEvents", events.stream().filter(e -> !"OTKAZILGAN".equalsIgnoreCase(e.getStatus())).count());
            stats.put("withWinners", events.stream().filter(SchoolEvent::isHasWinners).count());

            List<Map<String, Object>> rows = new ArrayList<>();
            for (SchoolEvent ev : events) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("title", ev.getTitle());
                row.put("category", ev.getCategory() != null ? ev.getCategory() : "-");
                row.put("eventDate", ev.getEventDate() != null ? ev.getEventDate() : "-");
                row.put("location", ev.getLocation() != null ? ev.getLocation() : "-");
                row.put("winnerFirst", ev.isHasWinners() && ev.getWinnerFirst() != null && !ev.getWinnerFirst().isBlank() ? ev.getWinnerFirst() : "-");
                row.put("status", ev.getStatus() != null ? ev.getStatus() : "-");
                rows.add(row);
            }
            preview.put("previewRows", rows);
        } else if ("ZAKOVAT".equalsIgnoreCase(category)) {
            List<ZakovatTeam> allTeams = zakovatService != null ? zakovatService.getAllTeams() : Collections.emptyList();
            String upperCode = code != null ? code.toUpperCase(Locale.ROOT) : "";
            List<ZakovatTeam> teams = allTeams.stream().filter(t -> {
                String cls = t.getClassCode() != null ? t.getClassCode().trim() : "";
                String name = t.getTeamName() != null ? t.getTeamName().toLowerCase(Locale.ROOT) : "";
                boolean isKichik = name.contains("kichik") || cls.startsWith("5-") || cls.startsWith("6-") || cls.startsWith("7-");
                if ("ZAK-01".equals(upperCode)) return isKichik;
                if ("ZAK-02".equals(upperCode)) return !isKichik;
                return true;
            }).toList();

            stats.put("previewType", "ZAKOVAT");
            stats.put("totalTeams", teams.size());
            stats.put("maxScore", teams.stream().mapToDouble(ZakovatTeam::getScore).max().orElse(0.0));
            stats.put("leaderTeam", !teams.isEmpty() ? teams.get(0).getTeamName() + " (" + teams.get(0).getClassCode() + ")" : "-");
            stats.put("totalRounds", teams.stream().mapToInt(ZakovatTeam::getRoundsPlayed).max().orElse(0));

            List<Map<String, Object>> rows = new ArrayList<>();
            int idx = 1;
            for (ZakovatTeam t : teams) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("rank", t.getRankPosition() > 0 ? t.getRankPosition() : idx);
                row.put("teamName", t.getTeamName());
                row.put("classCode", t.getClassCode() != null ? t.getClassCode() : "-");
                row.put("captainName", t.getCaptainName() != null ? t.getCaptainName() : "-");
                row.put("score", t.getScore());
                row.put("roundsPlayed", t.getRoundsPlayed());
                rows.add(row);
                idx++;
            }
            preview.put("previewRows", rows);
        } else if ("VAZIRLIK".equalsIgnoreCase(category)) {
            List<SystemUser> cabinet = roleService.getCabinetMembers();
            long activeCabinet = cabinet.stream().filter(SystemUser::isActive).count();
            stats.put("previewType", "CABINET");
            stats.put("totalMinisters", cabinet.size());
            stats.put("activeMinisters", activeCabinet);
            stats.put("totalClasses", classes.size());

            List<Map<String, Object>> rows = new ArrayList<>();
            for (SystemUser u : cabinet) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("fullName", u.getFullName());
                row.put("roleDisplayName", u.getRoleDisplayName() != null ? u.getRoleDisplayName() : u.getRoleName());
                row.put("classCode", u.getClassCode() != null && !u.getClassCode().isBlank() ? u.getClassCode() : "Maktab");
                row.put("phone", u.getPhone() != null ? u.getPhone() : "-");
                row.put("status", u.isActive() ? "Faol" : "Nofaol");
                rows.add(row);
            }
            preview.put("previewRows", rows);
        } else if ("SERTIFIKAT".equalsIgnoreCase(category)) {
            stats.put("previewType", "CERT");
            stats.put("totalCerts", certs.size());
            stats.put("ieltsCount", certs.stream().filter(c -> "IELTS".equalsIgnoreCase(c.getCategory())).count());
            stats.put("satCount", certs.stream().filter(c -> "SAT".equalsIgnoreCase(c.getCategory())).count());
            stats.put("cefrCount", certs.stream().filter(c -> "CEFR".equalsIgnoreCase(c.getCategory())).count());

            List<Map<String, Object>> rows = new ArrayList<>();
            for (int i = 0; i < Math.min(20, certs.size()); i++) {
                Certificate c = certs.get(i);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("studentName", c.getStudentName() != null ? c.getStudentName() : "-");
                row.put("classCode", c.getClassCode() != null ? c.getClassCode() : "-");
                row.put("category", c.getCategory() != null ? c.getCategory() : "-");
                row.put("title", c.getTitle() != null ? c.getTitle() : "-");
                row.put("score", c.getScore() != null ? c.getScore() : "-");
                row.put("issueDate", c.getIssueDate() != null ? c.getIssueDate() : "-");
                rows.add(row);
            }
            preview.put("previewRows", rows);
        } else {
            // CHSB / Academic
            List<BsbChsb> assessments = bsbChsbService.getAll();
            double avgFinal = assessments.stream().mapToDouble(BsbChsb::getFinalScore).filter(v -> v > 0).average().orElse(0.0);
            double avgChsb = assessments.stream().mapToDouble(BsbChsb::getChsbScore).filter(v -> v > 0).average().orElse(0.0);
            long honorsCount = assessments.stream().filter(b -> b.getFinalScore() >= 86).count();
            long atRiskCount = assessments.stream().filter(b -> b.getFinalScore() > 0 && b.getFinalScore() < 60).count();

            stats.put("previewType", "CHSB");
            stats.put("totalRecords", assessments.size());
            stats.put("avgChsb", Math.round(avgChsb * 10.0) / 10.0);
            stats.put("avgFinal", Math.round(avgFinal * 10.0) / 10.0);
            stats.put("honorsCount", honorsCount);
            stats.put("atRiskCount", atRiskCount);

            List<Map<String, Object>> rows = new ArrayList<>();
            for (int i = 0; i < Math.min(20, assessments.size()); i++) {
                BsbChsb b = assessments.get(i);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("studentName", b.getStudentName() != null ? b.getStudentName() : "-");
                row.put("classCode", b.getClassCode() != null ? b.getClassCode() : "-");
                row.put("subject", b.getSubject() != null ? b.getSubject() : "-");
                row.put("quarter", b.getQuarter() + "-chorak");
                row.put("chsbScore", b.getChsbScore());
                row.put("finalScore", b.getFinalScore());
                rows.add(row);
            }
            preview.put("previewRows", rows);
        }

        preview.put("stats", stats);
        return preview;
    }
}
