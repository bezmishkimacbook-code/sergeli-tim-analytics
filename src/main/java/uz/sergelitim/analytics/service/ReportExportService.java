package uz.sergelitim.analytics.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

// Explicit OpenPDF imports
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.FontFactory;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;

// Apache Commons CSV
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;

// Apache POI SS (Excel)
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

// Apache POI XWPF (Word)
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

import org.springframework.stereotype.Service;
import uz.sergelitim.analytics.model.*;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class ReportExportService {

    private final ClassService classService;
    private final StudentService studentService;
    private final CertificateService certificateService;
    private final BsbChsbService bsbChsbService;
    private final EventService eventService;
    private final RoleService roleService;
    private final ZakovatService zakovatService;
    private final ObjectMapper objectMapper;

    public static class ClassParticipationStat {
        private String classCode;
        private int registered;
        private int attended;
        private int absent;
        private double rate;

        public ClassParticipationStat(String classCode, int registered, int attended, int absent, double rate) {
            this.classCode = classCode;
            this.registered = registered;
            this.attended = attended;
            this.absent = absent;
            this.rate = rate;
        }

        public String getClassCode() { return classCode; }
        public int getRegistered() { return registered; }
        public int getAttended() { return attended; }
        public int getAbsent() { return absent; }
        public double getRate() { return rate; }
    }

    public ReportExportService(ClassService classService,
                               StudentService studentService,
                               CertificateService certificateService,
                               BsbChsbService bsbChsbService,
                               EventService eventService,
                               RoleService roleService,
                               ZakovatService zakovatService) {
        this.classService = classService;
        this.studentService = studentService;
        this.certificateService = certificateService;
        this.bsbChsbService = bsbChsbService;
        this.eventService = eventService;
        this.roleService = roleService;
        this.zakovatService = zakovatService;
        this.objectMapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    }

    public byte[] generateReport(ReportRequest req) throws Exception {
        String fmt = req.getFormat() != null ? req.getFormat().toLowerCase().trim() : "xlsx";
        return switch (fmt) {
            case "xlsx", "excel" -> generateExcel(req);
            case "docx", "word" -> generateWord(req);
            case "pdf" -> generatePdf(req);
            case "csv" -> generateCsv(req);
            case "json" -> generateJson(req);
            default -> generateExcel(req);
        };
    }

    public boolean isEventRequest(ReportRequest req) {
        String code = req.getReportCode() != null ? req.getReportCode().toUpperCase().trim() : "";
        if (code.startsWith("SPORT") || code.startsWith("ZAK") || code.startsWith("CAB") || code.startsWith("VAZ") || code.startsWith("CHSB") || code.startsWith("CERT")) {
            return false;
        }
        if ("event".equalsIgnoreCase(req.getScope())) return true;
        if (code.startsWith("EV-")
                || code.startsWith("REP-31") || code.startsWith("REP-32") || code.startsWith("REP-33")
                || code.startsWith("REP-34") || code.startsWith("REP-35") || code.startsWith("REP-36")
                || code.startsWith("REP-37") || code.startsWith("REP-38") || code.startsWith("REP-39")
                || code.startsWith("REP-40")) {
            return true;
        }
        return false;
    }

    private List<ZakovatTeam> filterZakovatTeamsByCode(String code) {
        List<ZakovatTeam> all = zakovatService != null ? zakovatService.getAllTeams() : Collections.emptyList();
        String upper = code != null ? code.toUpperCase(Locale.ROOT).trim() : "";
        return all.stream().filter(t -> {
            String cls = t.getClassCode() != null ? t.getClassCode().trim() : "";
            String name = t.getTeamName() != null ? t.getTeamName().toLowerCase(Locale.ROOT) : "";
            boolean isKichik = name.contains("kichik") || cls.startsWith("5-") || cls.startsWith("6-") || cls.startsWith("7-");
            if ("ZAK-01".equals(upper)) return isKichik;
            if ("ZAK-02".equals(upper)) return !isKichik;
            return true;
        }).collect(Collectors.toList());
    }

    private List<SchoolEvent> filterSportEvents() {
        return eventService.getAllEvents().stream()
                .filter(e -> (e.getCategory() != null && e.getCategory().toLowerCase().contains("sport"))
                        || (e.getTitle() != null && e.getTitle().toLowerCase()
                        .matches(".*(sport|futbol|kubok|taekvondo|quvnoq|shaxmat|voleybol|basketbol|chempionat).*")))
                .collect(Collectors.toList());
    }

    private List<Certificate> filterCertificates(ReportRequest req, List<Student> scopedStudents) {
        List<Certificate> all = certificateService.getVerifiedCertificates();
        String scope = req.getScope();
        if (scope == null || scope.isBlank() || "school".equalsIgnoreCase(scope) || "catalog".equalsIgnoreCase(scope)) {
            return all;
        }
        Set<Long> ids = scopedStudents.stream().map(Student::getId).collect(Collectors.toSet());
        return all.stream().filter(c -> ids.contains(c.getStudentId())).collect(Collectors.toList());
    }

    private List<BsbChsb> filterAssessments(ReportRequest req, List<Student> scopedStudents) {
        List<BsbChsb> all = bsbChsbService.getAll();
        String scope = req.getScope();
        if (scope == null || scope.isBlank() || "school".equalsIgnoreCase(scope) || "catalog".equalsIgnoreCase(scope)) {
            return all;
        }
        Set<Long> ids = scopedStudents.stream().map(Student::getId).collect(Collectors.toSet());
        return all.stream().filter(b -> ids.contains(b.getStudentId())).collect(Collectors.toList());
    }

    public String[] getResponsibleMinisterForEvent(SchoolEvent ev) {
        List<SystemUser> ministers = roleService != null ? roleService.getCabinetMembers() : Collections.emptyList();
        if (ev != null) {
            String cat = (ev.getCategory() != null ? ev.getCategory() : "").toLowerCase();
            String title = (ev.getTitle() != null ? ev.getTitle() : "").toLowerCase();

            for (SystemUser m : ministers) {
                String role = (m.getRoleName() != null ? m.getRoleName() : "").toLowerCase();
                String roleDisp = (m.getRoleDisplayName() != null ? m.getRoleDisplayName() : "").toLowerCase();
                if ((cat.contains("sport") || title.contains("sport") || title.contains("futbol")) && (role.contains("sport") || roleDisp.contains("sport"))) {
                    return new String[]{m.getRoleDisplayName() != null ? m.getRoleDisplayName() : "Sport vaziri", m.getFullName(), m.getPhone() != null ? m.getPhone() : "-"};
                }
                if ((cat.contains("it") || title.contains("it") || title.contains("dastur")) && (role.contains("it") || roleDisp.contains("it") || role.contains("analitik"))) {
                    return new String[]{m.getRoleDisplayName() != null ? m.getRoleDisplayName() : "Raqamli texnologiyalar va IT vaziri", m.getFullName(), m.getPhone() != null ? m.getPhone() : "-"};
                }
                if ((cat.contains("zakovat") || cat.contains("debat") || cat.contains("ilm") || cat.contains("fan")) && (role.contains("talim") || role.contains("fan") || roleDisp.contains("ta’lim") || roleDisp.contains("fan"))) {
                    return new String[]{m.getRoleDisplayName() != null ? m.getRoleDisplayName() : "Ta’lim va ilm-fan vaziri", m.getFullName(), m.getPhone() != null ? m.getPhone() : "-"};
                }
                if ((cat.contains("eko")) && (role.contains("ekologiya") || roleDisp.contains("ekologiya"))) {
                    return new String[]{m.getRoleDisplayName() != null ? m.getRoleDisplayName() : "Ekologiya vaziri", m.getFullName(), m.getPhone() != null ? m.getPhone() : "-"};
                }
            }
        }
        if (!ministers.isEmpty()) {
            SystemUser leader = ministers.get(0);
            return new String[]{leader.getRoleDisplayName() != null ? leader.getRoleDisplayName() : "Mas'ul tashkilotchi", leader.getFullName(), leader.getPhone() != null ? leader.getPhone() : "-"};
        }
        return new String[]{"Maktab ma'muriyati", "Mas'ul tashkilotchi", "+998 90 322 67 64"};
    }

    public List<ClassParticipationStat> calculateClassStats(List<EventParticipant> parts) {
        Map<String, List<EventParticipant>> byClass = parts.stream()
                .filter(p -> p.getClassCode() != null && !p.getClassCode().isBlank())
                .collect(Collectors.groupingBy(EventParticipant::getClassCode, TreeMap::new, Collectors.toList()));

        List<ClassParticipationStat> list = new ArrayList<>();
        for (Map.Entry<String, List<EventParticipant>> entry : byClass.entrySet()) {
            String cls = entry.getKey();
            List<EventParticipant> listForCls = entry.getValue();
            int reg = listForCls.size();
            int att = (int) listForCls.stream().filter(p -> "QATNASHDI".equalsIgnoreCase(p.getAttendance())).count();
            int abs = reg - att;
            double rate = reg > 0 ? (att * 100.0 / reg) : 0.0;
            list.add(new ClassParticipationStat(cls, reg, att, abs, rate));
        }
        return list;
    }

    private List<Student> filterStudents(ReportRequest req) {
        List<Student> all = studentService.getAllStudents();
        String scope = req.getScope();
        String target = req.getTargetId();

        if ("class".equalsIgnoreCase(scope) && target != null && !target.isBlank()) {
            return all.stream()
                    .filter(s -> (s.getClassCode() != null && s.getClassCode().equalsIgnoreCase(target)) || (s.getLegacyCode() != null && s.getLegacyCode().equalsIgnoreCase(target)))
                    .collect(Collectors.toList());
        } else if ("parallel".equalsIgnoreCase(scope) && target != null && !target.isBlank()) {
            try {
                int grade = Integer.parseInt(target);
                return studentService.getStudentsByGrade(grade);
            } catch (NumberFormatException ignored) {}
        } else if ("student".equalsIgnoreCase(scope) && target != null && !target.isBlank()) {
            try {
                Long sid = Long.parseLong(target);
                Student s = studentService.getStudentById(sid);
                return s != null ? List.of(s) : Collections.emptyList();
            } catch (NumberFormatException ignored) {}
        }
        return all;
    }

    private String getScopeTitle(ReportRequest req) {
        if (req.getReportTitle() != null && !req.getReportTitle().isBlank()) {
            String codePrefix = (req.getReportCode() != null && !req.getReportCode().isBlank()) ? "[" + req.getReportCode() + "] " : "";
            return codePrefix + req.getReportTitle();
        }
        String scope = req.getScope();
        String target = req.getTargetId();
        if ("class".equalsIgnoreCase(scope)) return "Sinf: " + target;
        if ("parallel".equalsIgnoreCase(scope)) return target + "-sinflar paralleli";
        if ("event".equalsIgnoreCase(scope) || isEventRequest(req)) {
            if (target != null && !target.isBlank()) {
                try {
                    SchoolEvent ev = eventService.getEventById(Long.parseLong(target));
                    if (ev != null) return "Tadbir monitoringi: " + ev.getTitle();
                } catch (Exception ignored) {}
            }
            return "Maktab tadbirlari va davomat monitoringi";
        }
        if ("student".equalsIgnoreCase(scope)) {
            if (target != null && !target.isBlank()) {
                try {
                    Student s = studentService.getStudentById(Long.parseLong(target));
                    if (s != null) return "O'quvchi: " + s.getFullName() + " (" + s.getClassCode() + ")";
                } catch (Exception ignored) {}
            }
            return "O'quvchining shaxsiy tahliliy kartasi";
        }
        return "Sergeli TIM — Maktab bo'yicha umumiy tahliliy hisobot";
    }

    // ==========================================
    // 1. EXCEL (.XLSX) GENERATION (APACHE POI)
    // ==========================================
    public byte[] generateExcel(ReportRequest req) throws IOException {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            // Style setup
            org.apache.poi.ss.usermodel.Font headerFont = wb.createFont();
            headerFont.setBold(true);
            headerFont.setColor(IndexedColors.WHITE.getIndex());

            CellStyle headerStyle = wb.createCellStyle();
            headerStyle.setFont(headerFont);
            headerStyle.setFillForegroundColor(IndexedColors.ROYAL_BLUE.getIndex());
            headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            headerStyle.setAlignment(HorizontalAlignment.CENTER);
            headerStyle.setBorderBottom(BorderStyle.THIN);

            CellStyle titleStyle = wb.createCellStyle();
            org.apache.poi.ss.usermodel.Font titleFont = wb.createFont();
            titleFont.setBold(true);
            titleFont.setFontHeightInPoints((short) 14);
            titleStyle.setFont(titleFont);

            CellStyle subHeaderStyle = wb.createCellStyle();
            org.apache.poi.ss.usermodel.Font subFont = wb.createFont();
            subFont.setBold(true);
            subFont.setColor(IndexedColors.DARK_BLUE.getIndex());
            subHeaderStyle.setFont(subFont);

            CellStyle dataStyle = wb.createCellStyle();
            dataStyle.setBorderBottom(BorderStyle.THIN);
            dataStyle.setBorderTop(BorderStyle.THIN);
            dataStyle.setBorderLeft(BorderStyle.THIN);
            dataStyle.setBorderRight(BorderStyle.THIN);

            // DEDICATED EVENT EXCEL REPORT
            if (isEventRequest(req)) {
                String target = req.getTargetId();
                SchoolEvent ev = null;
                if (target != null && !target.isBlank()) {
                    try {
                        ev = eventService.getEventById(Long.parseLong(target));
                    } catch (Exception ignored) {}
                }

                if (ev != null) {
                    List<EventParticipant> parts = eventService.getParticipants(ev.getId());
                    long attended = parts.stream().filter(p -> "QATNASHDI".equalsIgnoreCase(p.getAttendance())).count();
                    long absent = parts.size() - attended;
                    double rate = parts.isEmpty() ? 0.0 : (attended * 100.0 / parts.size());
                    List<ClassParticipationStat> classStats = calculateClassStats(parts);
                    List<String> distinctClasses = classStats.stream().map(ClassParticipationStat::getClassCode).toList();
                    String[] minister = getResponsibleMinisterForEvent(ev);

                    // Sheet 1: Tadbir va Sinflar tahlili
                    Sheet sheet1 = wb.createSheet("Tadbir va Sinflar");
                    int rIdx = 0;

                    Row titleRow = sheet1.createRow(rIdx++);
                    titleRow.createCell(0).setCellValue("SERGELI TIM — TADBIR BO'YICHA RASMIY TAHLILIY HISOBOT");
                    titleRow.getCell(0).setCellStyle(titleStyle);

                    sheet1.createRow(rIdx++).createCell(0).setCellValue("Tadbir nomi: " + ev.getTitle());
                    sheet1.createRow(rIdx++).createCell(0).setCellValue("Yo'nalishi / Turi: " + (ev.getCategory() != null ? ev.getCategory() : "Umumiy") + " | Holati: " + ev.getStatus());
                    sheet1.createRow(rIdx++).createCell(0).setCellValue("O'tkazilgan sana: " + (ev.getEventDate() != null ? ev.getEventDate() : "-") + " | Joylashuv: " + (ev.getLocation() != null ? ev.getLocation() : "Maktab"));
                    sheet1.createRow(rIdx++).createCell(0).setCellValue("Mas'ul tashkilotchi: " + minister[0] + " — " + minister[1] + " (tel: " + minister[2] + ")");
                    if (ev.getDescription() != null && !ev.getDescription().isBlank()) {
                        sheet1.createRow(rIdx++).createCell(0).setCellValue("Tavsif: " + ev.getDescription());
                    }
                    rIdx++; // blank

                    if (ev.isHasWinners()) {
                        sheet1.createRow(rIdx++).createCell(0).setCellValue(String.format("🏆 TADBIR G'OLIBLARI (SINFLAR): 1-o'rin: %s | 2-o'rin: %s | 3-o'rin: %s",
                                (ev.getWinnerFirst() != null && !ev.getWinnerFirst().isBlank() ? ev.getWinnerFirst() : "-"),
                                (ev.getWinnerSecond() != null && !ev.getWinnerSecond().isBlank() ? ev.getWinnerSecond() : "-"),
                                (ev.getWinnerThird() != null && !ev.getWinnerThird().isBlank() ? ev.getWinnerThird() : "-")));
                    }
                    sheet1.createRow(rIdx++).createCell(0).setCellValue("ISHTIROK ETGAN SINFLAR: " + (ev.getParticipatingClasses() != null && !ev.getParticipatingClasses().isBlank() ? ev.getParticipatingClasses() : (distinctClasses.isEmpty() ? "Barcha sinflar" : String.join(", ", distinctClasses))));
                    rIdx++; // blank

                    Row shRow = sheet1.createRow(rIdx++);
                    shRow.createCell(0).setCellValue("ISHTIROK ETGAN SINFLAR VA NATIJALARI");
                    shRow.getCell(0).setCellStyle(subHeaderStyle);

                    String[] classHeaders = {"№", "Sinf kodi", "Ishtirok holati", "Natijasi / O'rni"};
                    Row hRow = sheet1.createRow(rIdx++);
                    for (int i = 0; i < classHeaders.length; i++) {
                        Cell c = hRow.createCell(i);
                        c.setCellValue(classHeaders[i]);
                        c.setCellStyle(headerStyle);
                    }

                    int cNum = 1;
                    List<String> partClassesList = new ArrayList<>();
                    if (ev.getParticipatingClasses() != null && !ev.getParticipatingClasses().isBlank()) {
                        for (String c : ev.getParticipatingClasses().split(",")) if (!c.trim().isBlank()) partClassesList.add(c.trim());
                    } else {
                        partClassesList.addAll(distinctClasses);
                    }

                    for (String clsCode : partClassesList) {
                        Row row = sheet1.createRow(rIdx++);
                        row.createCell(0).setCellValue(cNum++);
                        row.createCell(1).setCellValue(clsCode);
                        row.createCell(2).setCellValue("Qatnashdi");

                        String rank = "Ishtirokchi";
                        if (clsCode.equalsIgnoreCase(ev.getWinnerFirst())) rank = "🥇 1-o'rin";
                        else if (clsCode.equalsIgnoreCase(ev.getWinnerSecond())) rank = "🥈 2-o'rin";
                        else if (clsCode.equalsIgnoreCase(ev.getWinnerThird())) rank = "🥉 3-o'rin";
                        row.createCell(3).setCellValue(rank);
                        for (int i = 0; i < 4; i++) row.getCell(i).setCellStyle(dataStyle);
                    }

                    for (int i = 0; i < classHeaders.length; i++) sheet1.autoSizeColumn(i);

                    // Sheet 2: Parlament va mas'ullar reyestri
                    Sheet sheet2 = wb.createSheet("Parlament va Mas'ullar");
                    int rIdx2 = 0;

                    Row t2 = sheet2.createRow(rIdx2++);
                    t2.createCell(0).setCellValue("SERGELI TIM — ISHTIROKCHILARNING TO'LIQ REYESTRI (" + ev.getTitle() + ")");
                    t2.getCell(0).setCellStyle(titleStyle);
                    rIdx2++;

                    String[] partHeaders = {"№", "O'quvchi (F.I.SH.)", "Sinf", "Roli / Natijasi", "Davomat holati"};
                    Row hRow2 = sheet2.createRow(rIdx2++);
                    for (int i = 0; i < partHeaders.length; i++) {
                        Cell c = hRow2.createCell(i);
                        c.setCellValue(partHeaders[i]);
                        c.setCellStyle(headerStyle);
                    }

                    int pNum = 1;
                    for (EventParticipant ep : parts) {
                        Row row = sheet2.createRow(rIdx2++);
                        row.createCell(0).setCellValue(pNum++);
                        row.createCell(1).setCellValue(ep.getStudentName() != null ? ep.getStudentName() : "-");
                        row.createCell(2).setCellValue(ep.getClassCode() != null ? ep.getClassCode() : "-");
                        row.createCell(3).setCellValue(ep.getRoleOrResult() != null ? ep.getRoleOrResult() : "Ishtirokchi");
                        row.createCell(4).setCellValue("QATNASHDI".equalsIgnoreCase(ep.getAttendance()) ? "Qatnashdi" : "Qatnashmadi");
                        for (int i = 0; i < 5; i++) row.getCell(i).setCellStyle(dataStyle);
                    }

                    for (int i = 0; i < partHeaders.length; i++) sheet2.autoSizeColumn(i);

                } else {
                    List<SchoolEvent> events = eventService.getAllEvents();
                    Sheet sheet = wb.createSheet("Tadbirlar ro'yxati");
                    int rIdx = 0;

                    Row titleRow = sheet.createRow(rIdx++);
                    titleRow.createCell(0).setCellValue("SERGELI TIM — MAKTAB TADBIRLARI VA DAVOMAT REYESTRI");
                    titleRow.getCell(0).setCellStyle(titleStyle);

                    int totalPart = events.stream().mapToInt(SchoolEvent::getParticipantCount).sum();
                    sheet.createRow(rIdx++).createCell(0).setCellValue(String.format("Jami tadbirlar soni: %d ta | Barcha tadbirlar bo'yicha jami ishtirokchilar: %d nafar", events.size(), totalPart));
                    rIdx++; // blank

                    String[] headers = {"№", "Tadbir nomi", "Yo'nalish", "Sana", "Joylashuv", "Holat", "Qatnashuvchilar soni"};
                    Row hRow = sheet.createRow(rIdx++);
                    for (int i = 0; i < headers.length; i++) {
                        Cell c = hRow.createCell(i);
                        c.setCellValue(headers[i]);
                        c.setCellStyle(headerStyle);
                    }

                    int idx = 1;
                    for (SchoolEvent e : events) {
                        Row row = sheet.createRow(rIdx++);
                        row.createCell(0).setCellValue(idx++);
                        row.createCell(1).setCellValue(e.getTitle());
                        row.createCell(2).setCellValue(e.getCategory() != null ? e.getCategory() : "-");
                        row.createCell(3).setCellValue(e.getEventDate() != null ? e.getEventDate() : "-");
                        row.createCell(4).setCellValue(e.getLocation() != null ? e.getLocation() : "-");
                        row.createCell(5).setCellValue(e.getStatus() != null ? e.getStatus() : "-");
                        row.createCell(6).setCellValue(e.getParticipantCount());
                        for (int c = 0; c < 7; c++) row.getCell(c).setCellStyle(dataStyle);
                    }
                    for (int i = 0; i < headers.length; i++) sheet.autoSizeColumn(i);
                }

                if (wb.getNumberOfSheets() == 0) {
                Sheet fb = wb.createSheet("Tahliliy hisobot");
                Row r0 = fb.createRow(0);
                r0.createCell(0).setCellValue("SERGELI TIM — " + getScopeTitle(req));
            }

            wb.write(out);
                return out.toByteArray();
            }

            // STANDARD SCHOOL / CLASS / STUDENT EXCEL REPORT
            List<Student> students = filterStudents(req);
            List<Certificate> certs = filterCertificates(req, students);
            List<BsbChsb> bsbList = filterAssessments(req, students);
            List<SchoolEvent> events = eventService.getAllEvents();
            String code = req.getReportCode() != null ? req.getReportCode().toUpperCase().trim() : "";

            // SPECIFIC CATALOG CATEGORY SHEET 1:
            if (code.startsWith("CHSB")) {
                Sheet chsbSheet = wb.createSheet("CHSB Tahlili");
                int r = 0;
                Row tRow = chsbSheet.createRow(r++);
                tRow.createCell(0).setCellValue("SERGELI TIM — CHSB VA AKADEMIK O'ZLASHTIRISH HISOBOTI (" + code + ")");
                tRow.getCell(0).setCellStyle(titleStyle);

                Row dRow = chsbSheet.createRow(r++);
                dRow.createCell(0).setCellValue("Mas'ul: Ta'lim monitoringi va Bosh analitik | Sana: " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")));
                r++;

                String[] headers = {"№", "O'quvchi (F.I.SH.)", "Sinf", "Fan", "Chorak", "CHSB (maks 40)", "Yakuniy ball (maks 100)", "Daraja"};
                Row h = chsbSheet.createRow(r++);
                for (int i = 0; i < headers.length; i++) {
                    Cell c = h.createCell(i);
                    c.setCellValue(headers[i]);
                    c.setCellStyle(headerStyle);
                }

                int num = 1;
                for (BsbChsb b : bsbList) {
                    Row row = chsbSheet.createRow(r++);
                    row.createCell(0).setCellValue(num++);
                    row.createCell(1).setCellValue(b.getStudentName());
                    row.createCell(2).setCellValue(b.getClassCode());
                    row.createCell(3).setCellValue(b.getSubject());
                    row.createCell(4).setCellValue(b.getQuarter());
                    row.createCell(5).setCellValue(b.getChsbScore());
                    row.createCell(6).setCellValue(b.getFinalScore());
                    String grade = b.getFinalScore() >= 86 ? "A'lo (5)" : (b.getFinalScore() >= 71 ? "Yaxshi (4)" : (b.getFinalScore() >= 55 ? "Qoniqarli (3)" : "Qoniqarsiz (2)"));
                    row.createCell(7).setCellValue(grade);
                    for (int j = 0; j < 8; j++) row.getCell(j).setCellStyle(dataStyle);
                }

                r++;
                Row signRow = chsbSheet.createRow(r++);
                signRow.createCell(1).setCellValue("Tasdiqlayman: Maktab ma'muriyati va Ta'lim monitoringi (imzo: ___________)");
                for (int i = 0; i < headers.length; i++) chsbSheet.autoSizeColumn(i);
                wb.write(out);
                return out.toByteArray();
            } else if (code.startsWith("VAZ") || code.startsWith("CAB")) {
                Sheet vazSheet = wb.createSheet("Vazirlar faoliyati");
                int r = 0;
                Row tRow = vazSheet.createRow(r++);
                tRow.createCell(0).setCellValue("SERGELI TIM — MAKTAB PARLAMENTI VA VAZIRLAR MAHKAMASI FAOLIYATI");
                tRow.getCell(0).setCellStyle(titleStyle);
                r++;

                String[] headers = {"№", "Vazirlik portfeli", "Vazir / Mas'ul (F.I.SH.)", "Telefon", "Sinf", "KPI ko'rsatkichi", "Holati"};
                Row h = vazSheet.createRow(r++);
                for (int i = 0; i < headers.length; i++) {
                    Cell c = h.createCell(i);
                    c.setCellValue(headers[i]);
                    c.setCellStyle(headerStyle);
                }

                List<SystemUser> cabinet = roleService != null ? roleService.getCabinetMembers() : Collections.emptyList();
                int num = 1;
                for (SystemUser m : cabinet) {
                    Row row = vazSheet.createRow(r++);
                    row.createCell(0).setCellValue(num++);
                    row.createCell(1).setCellValue(m.getRoleDisplayName() != null ? m.getRoleDisplayName() : m.getRoleName());
                    row.createCell(2).setCellValue(m.getFullName());
                    row.createCell(3).setCellValue(m.getPhone() != null ? m.getPhone() : "-");
                    row.createCell(4).setCellValue(m.getClassCode() != null ? m.getClassCode() : "-");
                    row.createCell(5).setCellValue("A'lo");
                    row.createCell(6).setCellValue(m.isActive() ? "Faol" : "Nofaol");
                    for (int j = 0; j < 7; j++) row.getCell(j).setCellStyle(dataStyle);
                }

                r++;
                Row signRow = vazSheet.createRow(r++);
                signRow.createCell(1).setCellValue("Tasdiqlayman: Maktab ma'muriyati va Bosh analitik: J. To'xtayev (imzo: ___________)");
                for (int i = 0; i < headers.length; i++) vazSheet.autoSizeColumn(i);
                wb.write(out);
                return out.toByteArray();
            } else if (code.startsWith("SPORT")) {
                Sheet spSheet = wb.createSheet("Sport chempionatlari");
                int r = 0;
                Row tRow = spSheet.createRow(r++);
                tRow.createCell(0).setCellValue("SERGELI TIM — MAKTAB SPORT MUSOBAQALARI VA CHEMPIONATLARI (" + code + ")");
                tRow.getCell(0).setCellStyle(titleStyle);
                r++;

                String[] headers = {"№", "Musobaqa nomi", "Sana", "Joylashuv", "1-o'rin", "2-o'rin", "3-o'rin", "Holati", "Natijalar va tavsif"};
                Row h = spSheet.createRow(r++);
                for (int i = 0; i < headers.length; i++) {
                    Cell c = h.createCell(i);
                    c.setCellValue(headers[i]);
                    c.setCellStyle(headerStyle);
                }

                int num = 1;
                for (SchoolEvent ev : filterSportEvents()) {
                    Row row = spSheet.createRow(r++);
                    row.createCell(0).setCellValue(num++);
                    row.createCell(1).setCellValue(ev.getTitle() != null ? ev.getTitle() : "-");
                    row.createCell(2).setCellValue(ev.getEventDate() != null ? ev.getEventDate() : "-");
                    row.createCell(3).setCellValue(ev.getLocation() != null ? ev.getLocation() : "Maktab sport maydoni");
                    row.createCell(4).setCellValue(ev.isHasWinners() && ev.getWinnerFirst() != null && !ev.getWinnerFirst().isBlank() ? ev.getWinnerFirst() : "-");
                    row.createCell(5).setCellValue(ev.isHasWinners() && ev.getWinnerSecond() != null && !ev.getWinnerSecond().isBlank() ? ev.getWinnerSecond() : "-");
                    row.createCell(6).setCellValue(ev.isHasWinners() && ev.getWinnerThird() != null && !ev.getWinnerThird().isBlank() ? ev.getWinnerThird() : "-");
                    row.createCell(7).setCellValue(ev.getStatus() != null ? ev.getStatus() : "O'tkazilgan");
                    row.createCell(8).setCellValue(ev.getDescription() != null ? ev.getDescription() : "-");
                    for (int j = 0; j < 9; j++) row.getCell(j).setCellStyle(dataStyle);
                }

                r++;
                Row signRow = spSheet.createRow(r++);
                signRow.createCell(1).setCellValue("Tasdiqlayman: Maktab ma'muriyati va Sport vaziri (imzo: ___________)");
                for (int i = 0; i < headers.length; i++) spSheet.autoSizeColumn(i);
                wb.write(out);
                return out.toByteArray();
            } else if (code.startsWith("ZAK")) {
                List<ZakovatTeam> allZak = zakovatService != null ? zakovatService.getAllTeams() : Collections.emptyList();
                List<ZakovatTeam> katta = allZak.stream().filter(t -> {
                    String cls = t.getClassCode() != null ? t.getClassCode().trim() : "";
                    String name = t.getTeamName() != null ? t.getTeamName().toLowerCase(Locale.ROOT) : "";
                    return !(name.contains("kichik") || cls.startsWith("5-") || cls.startsWith("6-") || cls.startsWith("7-"));
                }).toList();
                List<ZakovatTeam> kichik = allZak.stream().filter(t -> {
                    String cls = t.getClassCode() != null ? t.getClassCode().trim() : "";
                    String name = t.getTeamName() != null ? t.getTeamName().toLowerCase(Locale.ROOT) : "";
                    return name.contains("kichik") || cls.startsWith("5-") || cls.startsWith("6-") || cls.startsWith("7-");
                }).toList();

                String[] headers = {"O'rin", "Jamoa nomi", "Sinf", "Sardor va tarkib", "To'plangan ochkolar", "O'ynalgan turlar"};
                boolean includeKatta = !"ZAK-01".equals(code);
                boolean includeKichik = !"ZAK-02".equals(code);

                if (includeKatta) {
                    Sheet kattaSheet = wb.createSheet("Katta liga (8-10)");
                    int r = 0;
                    Row tRow = kattaSheet.createRow(r++);
                    tRow.createCell(0).setCellValue("SERGELI TIM — ZAKOVAT KATTA LIGASI (8-10 SINFLAR)");
                    tRow.getCell(0).setCellStyle(titleStyle);
                    r++;
                    Row h = kattaSheet.createRow(r++);
                    for (int i = 0; i < headers.length; i++) { Cell c = h.createCell(i); c.setCellValue(headers[i]); c.setCellStyle(headerStyle); }
                    int rNum = 1;
                    for (ZakovatTeam t : katta) {
                        Row row = kattaSheet.createRow(r++);
                        row.createCell(0).setCellValue(t.getRankPosition() > 0 ? t.getRankPosition() : rNum++);
                        row.createCell(1).setCellValue(t.getTeamName());
                        row.createCell(2).setCellValue(t.getClassCode() != null ? t.getClassCode() : "-");
                        row.createCell(3).setCellValue(t.getCaptainName() != null ? t.getCaptainName() : "-");
                        row.createCell(4).setCellValue(t.getScore());
                        row.createCell(5).setCellValue(t.getRoundsPlayed());
                        for (int j = 0; j < 6; j++) row.getCell(j).setCellStyle(dataStyle);
                    }
                    for (int i = 0; i < headers.length; i++) kattaSheet.autoSizeColumn(i);
                }

                if (includeKichik) {
                    Sheet kichikSheet = wb.createSheet("Kichik liga (5-7)");
                    int r = 0;
                    Row tRow = kichikSheet.createRow(r++);
                    tRow.createCell(0).setCellValue("SERGELI TIM — ZAKOVAT KICHIK LIGASI (5-7 SINFLAR)");
                    tRow.getCell(0).setCellStyle(titleStyle);
                    r++;
                    Row h = kichikSheet.createRow(r++);
                    for (int i = 0; i < headers.length; i++) { Cell c = h.createCell(i); c.setCellValue(headers[i]); c.setCellStyle(headerStyle); }
                    int rNum = 1;
                    for (ZakovatTeam t : kichik) {
                        Row row = kichikSheet.createRow(r++);
                        row.createCell(0).setCellValue(t.getRankPosition() > 0 ? t.getRankPosition() : rNum++);
                        row.createCell(1).setCellValue(t.getTeamName());
                        row.createCell(2).setCellValue(t.getClassCode() != null ? t.getClassCode() : "-");
                        row.createCell(3).setCellValue(t.getCaptainName() != null ? t.getCaptainName() : "-");
                        row.createCell(4).setCellValue(t.getScore());
                        row.createCell(5).setCellValue(t.getRoundsPlayed());
                        for (int j = 0; j < 6; j++) row.getCell(j).setCellStyle(dataStyle);
                    }
                    for (int i = 0; i < headers.length; i++) kichikSheet.autoSizeColumn(i);
                }

                // Also include Zakovat tournaments sheet
                List<SchoolEvent> zakEvents = events.stream()
                        .filter(e -> (e.getCategory() != null && e.getCategory().equalsIgnoreCase("ZAKOVAT"))
                                || (e.getTitle() != null && e.getTitle().toLowerCase(Locale.ROOT).contains("zakovat")))
                        .toList();
                if (!zakEvents.isEmpty()) {
                    Sheet evS = wb.createSheet("Zakovat turnirlari");
                    int r = 0;
                    Row tRow = evS.createRow(r++);
                    tRow.createCell(0).setCellValue("O'TKAZILGAN ZAKOVAT TURNIRLARI");
                    tRow.getCell(0).setCellStyle(titleStyle);
                    r++;
                    String[] eh = {"№", "Turnir nomi", "Sana", "Joylashuv", "1-o'rin", "2-o'rin", "3-o'rin", "Tavsif"};
                    Row h = evS.createRow(r++);
                    for (int i = 0; i < eh.length; i++) { Cell c = h.createCell(i); c.setCellValue(eh[i]); c.setCellStyle(headerStyle); }
                    int n = 1;
                    for (SchoolEvent ev : zakEvents) {
                        Row row = evS.createRow(r++);
                        row.createCell(0).setCellValue(n++);
                        row.createCell(1).setCellValue(ev.getTitle());
                        row.createCell(2).setCellValue(ev.getEventDate() != null ? ev.getEventDate() : "-");
                        row.createCell(3).setCellValue(ev.getLocation() != null ? ev.getLocation() : "-");
                        row.createCell(4).setCellValue(ev.isHasWinners() && ev.getWinnerFirst() != null ? ev.getWinnerFirst() : "-");
                        row.createCell(5).setCellValue(ev.isHasWinners() && ev.getWinnerSecond() != null ? ev.getWinnerSecond() : "-");
                        row.createCell(6).setCellValue(ev.isHasWinners() && ev.getWinnerThird() != null ? ev.getWinnerThird() : "-");
                        row.createCell(7).setCellValue(ev.getDescription() != null ? ev.getDescription() : "-");
                        for (int j = 0; j < 8; j++) row.getCell(j).setCellStyle(dataStyle);
                    }
                    for (int i = 0; i < eh.length; i++) evS.autoSizeColumn(i);
                }

                wb.write(out);
                return out.toByteArray();
            }

            // Sheet: O'quvchilar va Natijalar
            if (req.isIncStudentList()) {
                Sheet sheet = wb.createSheet("O'quvchilar");
                int rIdx = 0;

                Row titleRow = sheet.createRow(rIdx++);
                titleRow.createCell(0).setCellValue("SERGELI TIM — " + getScopeTitle(req).toUpperCase());
                titleRow.getCell(0).setCellStyle(titleStyle);

                Row dateRow = sheet.createRow(rIdx++);
                dateRow.createCell(0).setCellValue("Sana: " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));

                rIdx++; // blank line

                List<String> headers = new ArrayList<>(List.of("№", "F.I.SH.", "Sinf", "Eski sinf"));
                if (req.isIncContacts()) {
                    headers.add("Telefon");
                    headers.add("Telegram");
                }
                if (req.isIncCertificates()) headers.add("Sertifikatlar soni");
                headers.add("CHSB (maks 40)");
                headers.add("Yakuniy ball (maks 100)");
                if (req.isIncVolunteering()) headers.add("Volontyorlik (soat)");
                if (req.isIncEvents()) headers.add("Tadbirlar soni");

                Row hRow = sheet.createRow(rIdx++);
                for (int i = 0; i < headers.size(); i++) {
                    Cell c = hRow.createCell(i);
                    c.setCellValue(headers.get(i));
                    c.setCellStyle(headerStyle);
                }

                int num = 1;
                for (Student s : students) {
                    Row row = sheet.createRow(rIdx++);
                    int col = 0;
                    row.createCell(col++).setCellValue(num++);
                    row.createCell(col++).setCellValue(s.getFullName());
                    row.createCell(col++).setCellValue(s.getClassCode());
                    row.createCell(col++).setCellValue(s.getLegacyCode() != null ? s.getLegacyCode() : "");

                    if (req.isIncContacts()) {
                        row.createCell(col++).setCellValue(s.getPhone() != null ? s.getPhone() : "");
                        row.createCell(col++).setCellValue(s.getTelegramUsername() != null ? s.getTelegramUsername() : "");
                    }
                    if (req.isIncCertificates()) row.createCell(col++).setCellValue(s.getCertCount());
                    row.createCell(col++).setCellValue(s.getAvgChsb());
                    row.createCell(col++).setCellValue(s.getAvgFinal());
                    if (req.isIncVolunteering()) row.createCell(col++).setCellValue(s.getVolunteerHours());
                    if (req.isIncEvents()) row.createCell(col++).setCellValue(s.getEventsCount());

                    for (int c = 0; c < col; c++) {
                        row.getCell(c).setCellStyle(dataStyle);
                    }
                }

                for (int i = 0; i < headers.size(); i++) {
                    sheet.autoSizeColumn(i);
                }
            }

            // Sheet 2: Sertifikatlar
            if (req.isIncCertificates()) {
                Sheet certSheet = wb.createSheet("Sertifikatlar");
                int rIdx = 0;
                Row hRow = certSheet.createRow(rIdx++);
                String[] certHeaders = {"ID", "O'quvchi", "Sinf", "Yo'nalish", "Sertifikat nomi", "Ball / Natija", "Berilgan tashkilot", "Sana", "Holat"};
                for (int i = 0; i < certHeaders.length; i++) {
                    Cell c = hRow.createCell(i);
                    c.setCellValue(certHeaders[i]);
                    c.setCellStyle(headerStyle);
                }

                for (Certificate c : certs) {
                    Row row = certSheet.createRow(rIdx++);
                    row.createCell(0).setCellValue(c.getId());
                    row.createCell(1).setCellValue(c.getStudentName());
                    row.createCell(2).setCellValue(c.getClassCode());
                    row.createCell(3).setCellValue(c.getCategory());
                    row.createCell(4).setCellValue(c.getTitle());
                    row.createCell(5).setCellValue(c.getScore());
                    row.createCell(6).setCellValue(c.getIssuer());
                    row.createCell(7).setCellValue(c.getIssueDate());
                    row.createCell(8).setCellValue(c.isVerified() ? "Tasdiqlangan" : "Kutilmoqda");
                    for (int j = 0; j < 9; j++) row.getCell(j).setCellStyle(dataStyle);
                }
                for (int i = 0; i < certHeaders.length; i++) certSheet.autoSizeColumn(i);
            }

            // Sheet 3: CHSB va Yakuniy baholar
            if (req.isIncBsb() || req.isIncChsb()) {
                Sheet bsbSheet = wb.createSheet("Baholash");
                int rIdx = 0;
                Row hRow = bsbSheet.createRow(rIdx++);
                String[] bsbHeaders = {"ID", "O'quvchi", "Sinf", "Fan", "Chorak", "CHSB (maks 40)", "Yakuniy ball (maks 100)", "Sana"};
                for (int i = 0; i < bsbHeaders.length; i++) {
                    Cell c = hRow.createCell(i);
                    c.setCellValue(bsbHeaders[i]);
                    c.setCellStyle(headerStyle);
                }
                for (BsbChsb b : bsbList) {
                    Row row = bsbSheet.createRow(rIdx++);
                    row.createCell(0).setCellValue(b.getId());
                    row.createCell(1).setCellValue(b.getStudentName());
                    row.createCell(2).setCellValue(b.getClassCode());
                    row.createCell(3).setCellValue(b.getSubject());
                    row.createCell(4).setCellValue(b.getQuarter());
                    row.createCell(5).setCellValue(b.getChsbScore());
                    row.createCell(6).setCellValue(b.getFinalScore());
                    row.createCell(7).setCellValue(b.getRecordedDate());
                    for (int j = 0; j < 8; j++) row.getCell(j).setCellStyle(dataStyle);
                }
                for (int i = 0; i < bsbHeaders.length; i++) bsbSheet.autoSizeColumn(i);
            }

            // Sheet 4: Tadbirlar
            if (req.isIncEvents()) {
                Sheet evSheet = wb.createSheet("Tadbirlar");
                int rIdx = 0;
                Row hRow = evSheet.createRow(rIdx++);
                String[] evHeaders = {"ID", "Tadbir nomi", "Yo'nalish", "Sana", "Joylashuv", "Holat", "Qatnashuvchilar soni"};
                for (int i = 0; i < evHeaders.length; i++) {
                    Cell c = hRow.createCell(i);
                    c.setCellValue(evHeaders[i]);
                    c.setCellStyle(headerStyle);
                }
                for (SchoolEvent ev : events) {
                    Row row = evSheet.createRow(rIdx++);
                    row.createCell(0).setCellValue(ev.getId());
                    row.createCell(1).setCellValue(ev.getTitle());
                    row.createCell(2).setCellValue(ev.getCategory());
                    row.createCell(3).setCellValue(ev.getEventDate());
                    row.createCell(4).setCellValue(ev.getLocation());
                    row.createCell(5).setCellValue(ev.getStatus());
                    row.createCell(6).setCellValue(ev.getParticipantCount());
                    for (int j = 0; j < 7; j++) row.getCell(j).setCellStyle(dataStyle);
                }
                for (int i = 0; i < evHeaders.length; i++) evSheet.autoSizeColumn(i);
            }

            if (wb.getNumberOfSheets() == 0) {
                Sheet fb = wb.createSheet("Tahliliy hisobot");
                Row r0 = fb.createRow(0);
                r0.createCell(0).setCellValue("SERGELI TIM — " + getScopeTitle(req));
            }

            wb.write(out);
            return out.toByteArray();
        }
    }

    // ==========================================
    // 2. WORD (.DOCX) GENERATION (APACHE POI)
    // ==========================================
    public byte[] generateWord(ReportRequest req) throws IOException {
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (isEventRequest(req)) {
                return generateEventWord(req, doc, out);
            }

            List<Student> students = filterStudents(req);
            List<Certificate> certs = filterCertificates(req, students);
            List<BsbChsb> bsbList = filterAssessments(req, students);
            String code = req.getReportCode() != null ? req.getReportCode().toUpperCase().trim() : "";

            // Official Header
            if (req.isIncOfficialHeader()) {
                XWPFParagraph pHeader = doc.createParagraph();
                pHeader.setAlignment(ParagraphAlignment.CENTER);
                XWPFRun r1 = pHeader.createRun();
                r1.setText("O'ZBEKISTON RESPUBLIKASI MAKTABGACHA VA MAKTAB TA'LIMI VAZIRLIGI");
                r1.setBold(true);
                r1.setFontSize(10);
                r1.addBreak();

                XWPFRun r2 = pHeader.createRun();
                r2.setText("IXTISOSLASHTIRILGAN TA'LIM MUASSASALARI AGENTLIGI");
                r2.setBold(true);
                r2.setFontSize(10);
                r2.addBreak();

                XWPFRun r3 = pHeader.createRun();
                r3.setText("SERGELI TUMAN IXTISOSLASHTIRILGAN MAKTABI (SERGELI TIM)");
                r3.setBold(true);
                r3.setFontSize(12);
                r3.setColor("0071E3");
                r3.addBreak();

                XWPFRun rDiv = pHeader.createRun();
                rDiv.setText("_________________________________________________________________________");
                rDiv.addBreak();
                rDiv.addBreak();
            }

            // Report Title
            XWPFParagraph pTitle = doc.createParagraph();
            pTitle.setAlignment(ParagraphAlignment.CENTER);
            XWPFRun rt = pTitle.createRun();
            rt.setText("TAHLILIY HISOBOT");
            rt.setBold(true);
            rt.setFontSize(16);
            rt.addBreak();

            XWPFRun rtSub = pTitle.createRun();
            rtSub.setText(getScopeTitle(req));
            rtSub.setBold(true);
            rtSub.setFontSize(12);
            rtSub.setColor("555555");
            rtSub.addBreak();

            XWPFParagraph pMeta = doc.createParagraph();
            XWPFRun rm = pMeta.createRun();
            rm.setText("Tuzilgan sana: " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")));
            rm.setFontSize(10);
            rm.setItalic(true);
            rm.addBreak();

            // Summary Section (Tailored strictly to report category!)
            XWPFParagraph pSec1 = doc.createParagraph();
            XWPFRun rs1 = pSec1.createRun();
            rs1.setText("1. UMUMIY STATISTIKA VA XULOSA");
            rs1.setBold(true);
            rs1.setFontSize(12);
            rs1.addBreak();

            XWPFParagraph pSumText = doc.createParagraph();
            XWPFRun rst = pSumText.createRun();
            if (code.startsWith("ZAK")) {
                List<ZakovatTeam> zTeams = filterZakovatTeamsByCode(code);
                String leader = !zTeams.isEmpty() ? zTeams.get(0).getTeamName() + " (" + zTeams.get(0).getClassCode() + ", " + zTeams.get(0).getScore() + " ball)" : "-";
                rst.setText(String.format("Ushbu hisobotda Zakovat intellektual ligasining jami %d ta jamoasi natijalari jamlandi. Peshqadam jamoa: %s.", zTeams.size(), leader));
            } else if (code.startsWith("SPORT")) {
                List<SchoolEvent> sEvents = filterSportEvents();
                String champ = sEvents.stream().filter(e -> e.isHasWinners() && e.getWinnerFirst() != null && !e.getWinnerFirst().isBlank())
                        .map(SchoolEvent::getWinnerFirst).findFirst().orElse("-");
                rst.setText(String.format("Ushbu hisobotda maktabning jami %d ta sport musobaqasi va chempionati tahlil qilindi. Amaldagi chempion sinf: %s.", sEvents.size(), champ));
            } else if (code.startsWith("CAB") || code.startsWith("VAZ")) {
                List<SystemUser> cab = roleService != null ? roleService.getCabinetMembers() : Collections.emptyList();
                long act = cab.stream().filter(SystemUser::isActive).count();
                rst.setText(String.format("Maktab parlamenti va Vazirlar Mahkamasi tarkibida jami %d nafar mas'ul (shundan %d nafari faol) faoliyat yuritmoqda.", cab.size(), act));
            } else if (code.startsWith("CERT")) {
                rst.setText(String.format("Ushbu hisobotda jami %d ta xalqaro va respublika darajasidagi sertifikat (IELTS, SAT, CEFR, IT, Olimpiada) jamlandi.", certs.size()));
            } else if (code.startsWith("CHSB")) {
                double overallAvgChsb = bsbList.stream().mapToDouble(BsbChsb::getChsbScore).filter(v -> v > 0).average().orElse(0.0);
                double overallAvgFinal = bsbList.stream().mapToDouble(BsbChsb::getFinalScore).filter(v -> v > 0).average().orElse(0.0);
                rst.setText(String.format("Ushbu hisobotda jami %d ta baholash yozuvi tahlil qilindi. O'rtacha CHSB: %.1f (maks 40). O'rtacha yakuniy baho: %.1f (maks 100).", bsbList.size(), overallAvgChsb, overallAvgFinal));
            } else {
                rst.setText(String.format("Ushbu hisobot doirasida jami %d nafar o'quvchi tahlil qilindi. ", students.size()));
                rst.setText(String.format("Mavjud sertifikatlar soni: %d ta. ", certs.size()));
                double overallAvgChsb = students.stream().mapToDouble(Student::getAvgChsb).filter(v -> v > 0).average().orElse(0.0);
                double overallAvgFinal = students.stream().mapToDouble(Student::getAvgFinal).filter(v -> v > 0).average().orElse(0.0);
                rst.setText(String.format("O'rtacha CHSB: %.1f ball (maks 40). O'rtacha yakuniy baho: %.1f ball (maks 100).", overallAvgChsb, overallAvgFinal));
            }
            rst.addBreak();

            int secNum = 2;

            // Specialized Cabinet / Zakovat / Sport Word tables
            if (code.startsWith("CAB") || code.startsWith("VAZ")) {
                List<SystemUser> cabinet = roleService != null ? roleService.getCabinetMembers() : Collections.emptyList();
                XWPFParagraph pSec = doc.createParagraph();
                XWPFRun rs = pSec.createRun();
                rs.setText((secNum++) + ". MAKTAB PARLAMENTI VA VAZIRLAR MAHKAMASI");
                rs.setBold(true); rs.setFontSize(12); rs.addBreak();
                if (!cabinet.isEmpty()) {
                    XWPFTable table = doc.createTable();
                    XWPFTableRow hr = table.getRow(0);
                    hr.getCell(0).setText("№");
                    hr.addNewTableCell().setText("Lavozim");
                    hr.addNewTableCell().setText("F.I.SH.");
                    hr.addNewTableCell().setText("Sinf");
                    hr.addNewTableCell().setText("Telefon");
                    hr.addNewTableCell().setText("Holati");
                    int n = 1;
                    for (SystemUser m : cabinet) {
                        XWPFTableRow r = table.createRow();
                        r.getCell(0).setText(String.valueOf(n++));
                        r.getCell(1).setText(m.getRoleDisplayName() != null ? m.getRoleDisplayName() : (m.getRoleName() != null ? m.getRoleName() : "-"));
                        r.getCell(2).setText(m.getFullName() != null ? m.getFullName() : "-");
                        r.getCell(3).setText(m.getClassCode() != null ? m.getClassCode() : "-");
                        r.getCell(4).setText(m.getPhone() != null ? m.getPhone() : "-");
                        r.getCell(5).setText(m.isActive() ? "Faol" : "Nofaol");
                    }
                }
            } else if (code.startsWith("ZAK")) {
                List<ZakovatTeam> teams = filterZakovatTeamsByCode(code);
                XWPFParagraph pSec = doc.createParagraph();
                XWPFRun rs = pSec.createRun();
                rs.setText((secNum++) + ". ZAKOVAT INTELLEKTUAL LIGASI JAMOALARI");
                rs.setBold(true); rs.setFontSize(12); rs.addBreak();
                if (!teams.isEmpty()) {
                    XWPFTable table = doc.createTable();
                    XWPFTableRow hr = table.getRow(0);
                    hr.getCell(0).setText("O'rin");
                    hr.addNewTableCell().setText("Jamoa nomi");
                    hr.addNewTableCell().setText("Sinf");
                    hr.addNewTableCell().setText("Sardor va tarkib");
                    hr.addNewTableCell().setText("Ball");
                    hr.addNewTableCell().setText("Turlar");
                    int n = 1;
                    for (ZakovatTeam t : teams) {
                        XWPFTableRow r = table.createRow();
                        r.getCell(0).setText(String.valueOf(t.getRankPosition() > 0 ? t.getRankPosition() : n++));
                        r.getCell(1).setText(t.getTeamName() != null ? t.getTeamName() : "-");
                        r.getCell(2).setText(t.getClassCode() != null ? t.getClassCode() : "-");
                        r.getCell(3).setText(t.getCaptainName() != null ? t.getCaptainName() : "-");
                        r.getCell(4).setText(String.valueOf(t.getScore()));
                        r.getCell(5).setText(String.valueOf(t.getRoundsPlayed()));
                    }
                }
            } else if (code.startsWith("SPORT")) {
                List<SchoolEvent> sportEvents = filterSportEvents();
                XWPFParagraph pSec = doc.createParagraph();
                XWPFRun rs = pSec.createRun();
                rs.setText((secNum++) + ". SPORT CHEMPIONATLARI VA MUSOBAQALAR");
                rs.setBold(true); rs.setFontSize(12); rs.addBreak();
                if (!sportEvents.isEmpty()) {
                    XWPFTable table = doc.createTable();
                    XWPFTableRow hr = table.getRow(0);
                    hr.getCell(0).setText("№");
                    hr.addNewTableCell().setText("Musobaqa nomi");
                    hr.addNewTableCell().setText("Sana");
                    hr.addNewTableCell().setText("1-o'rin");
                    hr.addNewTableCell().setText("2-o'rin");
                    hr.addNewTableCell().setText("3-o'rin");
                    hr.addNewTableCell().setText("Natijalar");
                    int n = 1;
                    for (SchoolEvent ev : sportEvents) {
                        XWPFTableRow r = table.createRow();
                        r.getCell(0).setText(String.valueOf(n++));
                        r.getCell(1).setText(ev.getTitle() != null ? ev.getTitle() : "-");
                        r.getCell(2).setText(ev.getEventDate() != null ? ev.getEventDate() : "-");
                        r.getCell(3).setText(ev.isHasWinners() && ev.getWinnerFirst() != null && !ev.getWinnerFirst().isBlank() ? ev.getWinnerFirst() : "-");
                        r.getCell(4).setText(ev.isHasWinners() && ev.getWinnerSecond() != null && !ev.getWinnerSecond().isBlank() ? ev.getWinnerSecond() : "-");
                        r.getCell(5).setText(ev.isHasWinners() && ev.getWinnerThird() != null && !ev.getWinnerThird().isBlank() ? ev.getWinnerThird() : "-");
                        r.getCell(6).setText(ev.getDescription() != null ? ev.getDescription() : "-");
                    }
                }
            } else {
                // Students Table
                if (req.isIncStudentList() && !students.isEmpty()) {
                    XWPFParagraph pSec2 = doc.createParagraph();
                    XWPFRun rs2 = pSec2.createRun();
                    rs2.setText((secNum++) + ". O'QUVCHILAR RO'YXATI VA KO'RSATKICHLARI");
                    rs2.setBold(true);
                    rs2.setFontSize(12);
                    rs2.addBreak();

                    XWPFTable table = doc.createTable();
                    XWPFTableRow headerRow = table.getRow(0);
                    headerRow.getCell(0).setText("№");
                    headerRow.addNewTableCell().setText("F.I.SH.");
                    headerRow.addNewTableCell().setText("Sinf");
                    headerRow.addNewTableCell().setText("Sertifikatlar");
                    headerRow.addNewTableCell().setText("CHSB (maks 40)");
                    headerRow.addNewTableCell().setText("Yakuniy ball (maks 100)");

                    int num = 1;
                    for (Student s : students) {
                        XWPFTableRow row = table.createRow();
                        row.getCell(0).setText(String.valueOf(num++));
                        row.getCell(1).setText(s.getFullName() != null ? s.getFullName() : "-");
                        row.getCell(2).setText(s.getClassCode() != null ? s.getClassCode() : "-");
                        row.getCell(3).setText(String.valueOf(s.getCertCount()));
                        row.getCell(4).setText(String.format("%.1f", s.getAvgChsb()));
                        row.getCell(5).setText(String.format("%.1f", s.getAvgFinal()));
                    }
                }

                // Certificates Table
                if (req.isIncCertificates() && !certs.isEmpty()) {
                    XWPFParagraph pSecC = doc.createParagraph();
                    XWPFRun rsc = pSecC.createRun();
                    rsc.setText((secNum++) + ". SERTIFIKATLAR REYESTRI");
                    rsc.setBold(true);
                    rsc.setFontSize(12);
                    rsc.addBreak();

                    XWPFTable cTable = doc.createTable();
                    XWPFTableRow hr = cTable.getRow(0);
                    hr.getCell(0).setText("№");
                    hr.addNewTableCell().setText("O'quvchi");
                    hr.addNewTableCell().setText("Sinf");
                    hr.addNewTableCell().setText("Yo'nalish");
                    hr.addNewTableCell().setText("Sertifikat");
                    hr.addNewTableCell().setText("Ball");
                    int num = 1;
                    for (Certificate c : certs) {
                        XWPFTableRow row = cTable.createRow();
                        row.getCell(0).setText(String.valueOf(num++));
                        row.getCell(1).setText(c.getStudentName() != null ? c.getStudentName() : "-");
                        row.getCell(2).setText(c.getClassCode() != null ? c.getClassCode() : "-");
                        row.getCell(3).setText(c.getCategory() != null ? c.getCategory() : "-");
                        row.getCell(4).setText(c.getTitle() != null ? c.getTitle() : "-");
                        row.getCell(5).setText(c.getScore() != null ? c.getScore() : "-");
                    }
                }

                // Assessments Table
                if ((req.isIncBsb() || req.isIncChsb() || code.startsWith("CHSB")) && !bsbList.isEmpty()) {
                    XWPFParagraph pSecB = doc.createParagraph();
                    XWPFRun rsb = pSecB.createRun();
                    rsb.setText((secNum++) + ". CHSB VA YAKUNIY BAHOLAR");
                    rsb.setBold(true);
                    rsb.setFontSize(12);
                    rsb.addBreak();

                    XWPFTable bTable = doc.createTable();
                    XWPFTableRow hr = bTable.getRow(0);
                    hr.getCell(0).setText("№");
                    hr.addNewTableCell().setText("O'quvchi");
                    hr.addNewTableCell().setText("Sinf");
                    hr.addNewTableCell().setText("Fan");
                    hr.addNewTableCell().setText("Chorak");
                    hr.addNewTableCell().setText("CHSB (40)");
                    hr.addNewTableCell().setText("Yakuniy (100)");
                    int num = 1;
                    for (BsbChsb b : bsbList) {
                        XWPFTableRow row = bTable.createRow();
                        row.getCell(0).setText(String.valueOf(num++));
                        row.getCell(1).setText(b.getStudentName() != null ? b.getStudentName() : "-");
                        row.getCell(2).setText(b.getClassCode() != null ? b.getClassCode() : "-");
                        row.getCell(3).setText(b.getSubject() != null ? b.getSubject() : "-");
                        row.getCell(4).setText(String.valueOf(b.getQuarter()));
                        row.getCell(5).setText(String.valueOf(b.getChsbScore()));
                        row.getCell(6).setText(String.valueOf(b.getFinalScore()));
                    }
                }
            }

            // Signatures (4 official signatories)
            XWPFParagraph pSign = doc.createParagraph();
            pSign.setSpacingBefore(400);
            XWPFRun rSign = pSign.createRun();
            rSign.addBreak();
            rSign.addBreak();
            rSign.setText("Maktab direktori:                          ___________________ /                 /");
            rSign.addBreak();
            rSign.setText("Maktab bosh tahlilchisi (Analitik):         ___________________ / J. To'xtayev /");
            rSign.addBreak();
            rSign.setText("Maktab ma'muriyati:                         ___________________ /                 /");
            rSign.addBreak();
            rSign.setText("Maktab parlamenti mas'uli:                  ___________________ /                 /");

            polishWordDocumentA4Landscape(doc);
            doc.write(out);
            return out.toByteArray();
        }
    }

    private void polishWordDocumentA4Landscape(XWPFDocument doc) {
        try {
            var body = doc.getDocument().getBody();
            var sectPr = body.isSetSectPr() ? body.getSectPr() : body.addNewSectPr();
            var pgSz = sectPr.isSetPgSz() ? sectPr.getPgSz() : sectPr.addNewPgSz();
            pgSz.setW(java.math.BigInteger.valueOf(16838)); // A4 Landscape width
            pgSz.setH(java.math.BigInteger.valueOf(11906)); // A4 Landscape height
            pgSz.setOrient(org.openxmlformats.schemas.wordprocessingml.x2006.main.STPageOrientation.LANDSCAPE);
            var pgMar = sectPr.isSetPgMar() ? sectPr.getPgMar() : sectPr.addNewPgMar();
            pgMar.setTop(java.math.BigInteger.valueOf(720));
            pgMar.setBottom(java.math.BigInteger.valueOf(720));
            pgMar.setLeft(java.math.BigInteger.valueOf(720));
            pgMar.setRight(java.math.BigInteger.valueOf(720));

            for (XWPFParagraph p : doc.getParagraphs()) {
                for (XWPFRun run : p.getRuns()) {
                    var rPr = run.getCTR().isSetRPr() ? run.getCTR().getRPr() : run.getCTR().addNewRPr();
                    if (rPr.sizeOfNoProofArray() == 0) rPr.addNewNoProof();
                }
            }

            for (XWPFTable table : doc.getTables()) {
                table.setWidth("100%");
                table.setCellMargins(90, 120, 90, 120);
                List<XWPFTableRow> rows = table.getRows();
                for (int rIdx = 0; rIdx < rows.size(); rIdx++) {
                    XWPFTableRow row = rows.get(rIdx);
                    boolean isHeader = (rIdx == 0);
                    if (isHeader) row.setRepeatHeader(true);
                    String fillHex = isHeader ? "0F294A" : (rIdx % 2 == 1 ? "FFFFFF" : "F1F5F9");
                    String textHex = isHeader ? "FFFFFF" : "1E293B";
                    for (var cell : row.getTableCells()) {
                        var tcPr = cell.getCTTc().isSetTcPr() ? cell.getCTTc().getTcPr() : cell.getCTTc().addNewTcPr();
                        var shd = tcPr.isSetShd() ? tcPr.getShd() : tcPr.addNewShd();
                        shd.setVal(org.openxmlformats.schemas.wordprocessingml.x2006.main.STShd.CLEAR);
                        shd.setColor("auto");
                        shd.setFill(fillHex);
                        for (XWPFParagraph p : cell.getParagraphs()) {
                            p.setSpacingBefore(0);
                            p.setSpacingAfter(0);
                            for (XWPFRun run : p.getRuns()) {
                                run.setFontFamily("Arial");
                                run.setFontSize(isHeader ? 9 : 9);
                                run.setBold(isHeader);
                                run.setColor(textHex);
                                var rPr = run.getCTR().isSetRPr() ? run.getCTR().getRPr() : run.getCTR().addNewRPr();
                                if (rPr.sizeOfNoProofArray() == 0) rPr.addNewNoProof();
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    private byte[] generateEventWord(ReportRequest req, XWPFDocument doc, ByteArrayOutputStream out) throws IOException {
        String target = req.getTargetId();
        SchoolEvent ev = null;
        if (target != null && !target.isBlank()) {
            try {
                ev = eventService.getEventById(Long.parseLong(target));
            } catch (Exception ignored) {}
        }

        // Official Header
        if (req.isIncOfficialHeader()) {
            XWPFParagraph pHeader = doc.createParagraph();
            pHeader.setAlignment(ParagraphAlignment.CENTER);
            XWPFRun r1 = pHeader.createRun();
            r1.setText("O'ZBEKISTON RESPUBLIKASI MAKTABGACHA VA MAKTAB TA'LIMI VAZIRLIGI");
            r1.setBold(true);
            r1.setFontSize(10);
            r1.addBreak();

            XWPFRun r2 = pHeader.createRun();
            r2.setText("IXTISOSLASHTIRILGAN TA'LIM MUASSASALARI AGENTLIGI");
            r2.setBold(true);
            r2.setFontSize(10);
            r2.addBreak();

            XWPFRun r3 = pHeader.createRun();
            r3.setText("SERGELI TUMAN IXTISOSLASHTIRILGAN MAKTABI (SERGELI TIM)");
            r3.setBold(true);
            r3.setFontSize(12);
            r3.setColor("0071E3");
            r3.addBreak();

            XWPFRun rDiv = pHeader.createRun();
            rDiv.setText("_________________________________________________________________________");
            rDiv.addBreak();
            rDiv.addBreak();
        }

        // Title
        XWPFParagraph pTitle = doc.createParagraph();
        pTitle.setAlignment(ParagraphAlignment.CENTER);
        XWPFRun rt = pTitle.createRun();
        rt.setText("TAHLILIY HISOBOT");
        rt.setBold(true);
        rt.setFontSize(16);
        rt.addBreak();

        XWPFRun rtSub = pTitle.createRun();
        rtSub.setText(ev != null ? "Tadbir monitoringi va sinflar qamrovi: " + ev.getTitle() : "Maktab tadbirlari va davomat monitoringi");
        rtSub.setBold(true);
        rtSub.setFontSize(12);
        rtSub.setColor("555555");
        rtSub.addBreak();

        XWPFParagraph pMeta = doc.createParagraph();
        XWPFRun rm = pMeta.createRun();
        rm.setText("Tuzilgan sana: " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")) + (ev != null ? " | Hujjat kodi: TIM-EV-" + ev.getId() : ""));
        rm.setFontSize(10);
        rm.setItalic(true);
        rm.addBreak();

        if (ev != null) {
            List<EventParticipant> parts = eventService.getParticipants(ev.getId());
            long attended = parts.stream().filter(p -> "QATNASHDI".equalsIgnoreCase(p.getAttendance())).count();
            long absent = parts.size() - attended;
            double attendanceRate = parts.isEmpty() ? 0.0 : (attended * 100.0 / parts.size());
            List<ClassParticipationStat> classStats = calculateClassStats(parts);
            List<String> distinctClasses = classStats.stream().map(ClassParticipationStat::getClassCode).toList();
            String classesSummary = distinctClasses.isEmpty() ? "Aniqlanmagan" : String.join(", ", distinctClasses) + " (jami " + distinctClasses.size() + " ta sinf)";
            String[] minister = getResponsibleMinisterForEvent(ev);

            // 1. Event Passport
            XWPFParagraph pSec1 = doc.createParagraph();
            XWPFRun rs1 = pSec1.createRun();
            rs1.setText("1. TADBIRNING ASOSIY PASPORTI VA IJROIYA STATISTIKASI");
            rs1.setBold(true);
            rs1.setFontSize(12);
            rs1.addBreak();

            XWPFParagraph pInfo = doc.createParagraph();
            XWPFRun ri = pInfo.createRun();
            ri.setText("• Tadbir nomi: " + ev.getTitle());
            ri.addBreak();
            ri.setText("• Yo'nalishi / Turi: " + (ev.getCategory() != null ? ev.getCategory() : "Umumiy"));
            ri.addBreak();
            ri.setText("• O'tkazilgan sana: " + (ev.getEventDate() != null ? ev.getEventDate() : "Belgilanmagan"));
            ri.addBreak();
            ri.setText("• O'tkazilgan joy: " + (ev.getLocation() != null ? ev.getLocation() : "Maktab"));
            ri.addBreak();
            ri.setText("• Tadbir holati: " + ev.getStatus());
            ri.addBreak();
            ri.setText("• Mas'ul tashkilotchi: " + minister[0] + " — " + minister[1] + " (tel: " + minister[2] + ")");
            ri.addBreak();
            if (ev.getDescription() != null && !ev.getDescription().isBlank()) {
                ri.setText("• Tadbir tavsifi: " + ev.getDescription());
                ri.addBreak();
            }
            if (ev.isHasWinners()) {
                ri.setText(String.format("🏆 TADBIR G'OLIBLARI (SINFLAR): 1-o'rin: %s | 2-o'rin: %s | 3-o'rin: %s",
                        (ev.getWinnerFirst() != null && !ev.getWinnerFirst().isBlank() ? ev.getWinnerFirst() : "-"),
                        (ev.getWinnerSecond() != null && !ev.getWinnerSecond().isBlank() ? ev.getWinnerSecond() : "-"),
                        (ev.getWinnerThird() != null && !ev.getWinnerThird().isBlank() ? ev.getWinnerThird() : "-")));
                ri.addBreak();
            }
            ri.setText("• Ishtirok etgan sinflar: " + (ev.getParticipatingClasses() != null && !ev.getParticipatingClasses().isBlank() ? ev.getParticipatingClasses() : (classesSummary.isBlank() ? "Barcha sinflar" : classesSummary)));
            ri.addBreak();

            // 2. Class Breakdown Table
            XWPFParagraph pSecClasses = doc.createParagraph();
            XWPFRun rsc = pSecClasses.createRun();
            rsc.setText("2. ISHTIROK ETGAN SINFLAR REYESTRI VA NATIJALARI");
            rsc.setBold(true);
            rsc.setFontSize(12);
            rsc.addBreak();

            List<String> partClasses = new ArrayList<>();
            if (ev.getParticipatingClasses() != null && !ev.getParticipatingClasses().isBlank()) {
                for (String c : ev.getParticipatingClasses().split(",")) {
                    if (!c.trim().isBlank()) partClasses.add(c.trim());
                }
            } else {
                partClasses.addAll(distinctClasses);
            }

            if (partClasses.isEmpty()) {
                XWPFParagraph pEmptyCls = doc.createParagraph();
                pEmptyCls.createRun().setText("Sinflar bo'yicha ishtirok ma'lumotlari kiritilmagan.");
            } else {
                XWPFTable cTable = doc.createTable();
                XWPFTableRow cHeaderRow = cTable.getRow(0);
                cHeaderRow.getCell(0).setText("№");
                cHeaderRow.addNewTableCell().setText("Sinf kodi");
                cHeaderRow.addNewTableCell().setText("Ishtirok holati");
                cHeaderRow.addNewTableCell().setText("Natijasi / O'rni");

                int cIdx = 1;
                for (String clsCode : partClasses) {
                    XWPFTableRow row = cTable.createRow();
                    row.getCell(0).setText(String.valueOf(cIdx++));
                    row.getCell(1).setText(clsCode);
                    row.getCell(2).setText("Qatnashdi");

                    String rank = "Ishtirokchi";
                    if (clsCode.equalsIgnoreCase(ev.getWinnerFirst())) rank = "🥇 1-o'rin (G'olib)";
                    else if (clsCode.equalsIgnoreCase(ev.getWinnerSecond())) rank = "🥈 2-o'rin";
                    else if (clsCode.equalsIgnoreCase(ev.getWinnerThird())) rank = "🥉 3-o'rin";
                    row.getCell(3).setText(rank);
                }
            }

            // 3. Participants Table (Parlament va Tashkilotchilar)
            XWPFParagraph pSec2 = doc.createParagraph();
            XWPFRun rs2 = pSec2.createRun();
            rs2.setText("3. MAKTAB PARLAMENTI VA TASHKILOTCHILAR DAVOMATI");
            rs2.setBold(true);
            rs2.setFontSize(12);
            rs2.addBreak();

            if (parts.isEmpty()) {
                XWPFParagraph pEmpty = doc.createParagraph();
                pEmpty.createRun().setText("Ushbu tadbir bo'yicha hozircha parlament va mas'ullar davomati qayd etilmagan.");
            } else {
                XWPFTable table = doc.createTable();
                XWPFTableRow headerRow = table.getRow(0);
                headerRow.getCell(0).setText("№");
                headerRow.addNewTableCell().setText("Vazir / Mas'ul (F.I.SH.)");
                headerRow.addNewTableCell().setText("Lavozimi / Sinf");
                headerRow.addNewTableCell().setText("Tadbirdagi roli");
                headerRow.addNewTableCell().setText("Davomat holati");

                int idx = 1;
                for (EventParticipant ep : parts) {
                    XWPFTableRow row = table.createRow();
                    row.getCell(0).setText(String.valueOf(idx++));
                    row.getCell(1).setText(ep.getStudentName() != null ? ep.getStudentName() : "-");
                    row.getCell(2).setText(ep.getClassCode() != null ? ep.getClassCode() : "-");
                    row.getCell(3).setText(ep.getRoleOrResult() != null ? ep.getRoleOrResult() : "Mas'ul");
                    row.getCell(4).setText("QATNASHDI".equalsIgnoreCase(ep.getAttendance()) ? "Qatnashdi" : ep.getAttendance());
                }
            }

            // 4. Executive Conclusion & Recommendations
            XWPFParagraph pSec4 = doc.createParagraph();
            XWPFRun rs4 = pSec4.createRun();
            rs4.setText("4. IJROIYA XULOSA VA TAVSIYALAR");
            rs4.setBold(true);
            rs4.setFontSize(12);
            rs4.addBreak();

            XWPFParagraph pConc = doc.createParagraph();
            XWPFRun rc = pConc.createRun();
            rc.setText(String.format("Ushbu tadbirda Sergeli TIM ixtisoslashtirilgan maktabining jami %d ta sinfi jalb etildi. ", partClasses.size()));
            if (ev.isHasWinners() && ev.getWinnerFirst() != null && !ev.getWinnerFirst().isBlank()) {
                rc.setText(String.format("Tadbir yakunlariga ko'ra %s sinfi mutlaq g'oliblikni qo'lga kiritdi. Faol ishtirok etgan sinflar va tashkilotchi parlament a'zolarini Maktab Prezidenti va ma'muriyati nomidan taqdirlash tavsiya etiladi.", ev.getWinnerFirst()));
            } else {
                rc.setText("Barcha ishtirok etgan sinflar va tashkilotchi maktab parlamenti a'zolarining faollik darajasi yuqori baholanadi.");
            }
            rc.addBreak();

            // 5. Signatures
            XWPFParagraph pSign = doc.createParagraph();
            pSign.setSpacingBefore(400);
            XWPFRun rSign = pSign.createRun();
            rSign.setText("5. TASDIQLASH VA MAS'UL SHAXSLARNING IMZOLARI");
            rSign.setBold(true);
            rSign.setFontSize(12);
            rSign.addBreak();
            rSign.addBreak();
            rSign.setText("Maktab direktori:                          ___________________ /                 /");
            rSign.addBreak();
            rSign.setText("Maktab bosh tahlilchisi (Analitik):         ___________________ / J. To'xtayev /");
            rSign.addBreak();
            rSign.setText("Maktab ma'muriyati:                         ___________________ /                 /");
            rSign.addBreak();
            rSign.setText("Mas'ul tashkilotchi (" + minister[0] + "):          ___________________ / " + minister[1] + " /");

        } else {
            // All Events list
            List<SchoolEvent> events = eventService.getAllEvents();
            XWPFParagraph pSec1 = doc.createParagraph();
            XWPFRun rs1 = pSec1.createRun();
            rs1.setText("1. MAKTAB TADBIRLARI RO'YXATI VA QAMROVI");
            rs1.setBold(true);
            rs1.setFontSize(12);
            rs1.addBreak();

            XWPFParagraph pSum = doc.createParagraph();
            int totalPart = events.stream().mapToInt(SchoolEvent::getParticipantCount).sum();
            pSum.createRun().setText(String.format("Jami tadbirlar soni: %d ta. Barcha tadbirlar bo'yicha umumiy ishtirokchilar soni: %d nafar.", events.size(), totalPart));

            XWPFTable table = doc.createTable();
            XWPFTableRow headerRow = table.getRow(0);
            headerRow.getCell(0).setText("№");
            headerRow.addNewTableCell().setText("Tadbir nomi");
            headerRow.addNewTableCell().setText("Yo'nalish");
            headerRow.addNewTableCell().setText("Sana");
            headerRow.addNewTableCell().setText("Joylashuv");
            headerRow.addNewTableCell().setText("Holat");
            headerRow.addNewTableCell().setText("Qatnashuvchilar");

            int idx = 1;
            for (SchoolEvent e : events) {
                XWPFTableRow row = table.createRow();
                row.getCell(0).setText(String.valueOf(idx++));
                row.getCell(1).setText(e.getTitle());
                row.getCell(2).setText(e.getCategory() != null ? e.getCategory() : "-");
                row.getCell(3).setText(e.getEventDate() != null ? e.getEventDate() : "-");
                row.getCell(4).setText(e.getLocation() != null ? e.getLocation() : "-");
                row.getCell(5).setText(e.getStatus() != null ? e.getStatus() : "-");
                row.getCell(6).setText(String.valueOf(e.getParticipantCount()) + " nafar");
            }

            // Signatures
            XWPFParagraph pSign = doc.createParagraph();
            pSign.setSpacingBefore(400);
            XWPFRun rSign = pSign.createRun();
            rSign.addBreak();
            rSign.addBreak();
            rSign.setText("Maktab direktori:                          ___________________ /                 /");
            rSign.addBreak();
            rSign.setText("Maktab bosh tahlilchisi (Analitik):         ___________________ / J. To'xtayev /");
            rSign.addBreak();
            rSign.setText("Maktab ma'muriyati:                         ___________________ /                 /");
            rSign.addBreak();
            rSign.setText("Maktab parlamenti mas'uli:                  ___________________ /                 /");
        }

        polishWordDocumentA4Landscape(doc);
        doc.write(out);
        return out.toByteArray();
    }

    // ==========================================
    // 3. PDF (.PDF) GENERATION (OPENPDF)
    // ==========================================
    private com.lowagie.text.Font createUnicodePdfFont(float size, int style, Color color) {
        String[] candidates = (style == com.lowagie.text.Font.BOLD)
                ? new String[]{
                        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
                        "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf",
                        "/System/Library/Fonts/Supplemental/Arial Bold.ttf"
                }
                : new String[]{
                        "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
                        "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
                        "/System/Library/Fonts/Supplemental/Arial.ttf"
                };
        for (String path : candidates) {
            try {
                java.io.File f = new java.io.File(path);
                if (f.exists()) {
                    com.lowagie.text.pdf.BaseFont bf = com.lowagie.text.pdf.BaseFont.createFont(
                            path, com.lowagie.text.pdf.BaseFont.IDENTITY_H, com.lowagie.text.pdf.BaseFont.EMBEDDED);
                    return new com.lowagie.text.Font(bf, size, com.lowagie.text.Font.NORMAL, color);
                }
            } catch (Exception ignored) {}
        }
        return FontFactory.getFont(style == com.lowagie.text.Font.BOLD ? FontFactory.HELVETICA_BOLD : FontFactory.HELVETICA, size, color);
    }

    public byte[] generatePdf(ReportRequest req) throws DocumentException, IOException {
        if (isEventRequest(req)) {
            return generateEventPdf(req);
        }

        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            com.lowagie.text.Document document = new com.lowagie.text.Document(PageSize.A4.rotate(), 32, 32, 34, 34);
            PdfWriter.getInstance(document, out);
            document.open();

            com.lowagie.text.Font titleFont = createUnicodePdfFont(14, com.lowagie.text.Font.BOLD, Color.BLACK);
            com.lowagie.text.Font subTitleFont = createUnicodePdfFont(11, com.lowagie.text.Font.BOLD, new Color(15, 41, 74));
            com.lowagie.text.Font normalFont = createUnicodePdfFont(9, com.lowagie.text.Font.NORMAL, new Color(30, 41, 59));
            com.lowagie.text.Font boldFont = createUnicodePdfFont(9, com.lowagie.text.Font.BOLD, Color.BLACK);
            com.lowagie.text.Font headerFont = createUnicodePdfFont(9, com.lowagie.text.Font.BOLD, Color.WHITE);

            // Official Header
            if (req.isIncOfficialHeader()) {
                Paragraph pOrg = new Paragraph("SERGELI TUMAN IXTISOSLASHTIRILGAN MAKTABI", subTitleFont);
                pOrg.setAlignment(Element.ALIGN_CENTER);
                document.add(pOrg);

                Paragraph pSub = new Paragraph("Maktab ma'muriyati tahliliy monitoring tizimi (sergelitim.uz)", normalFont);
                pSub.setAlignment(Element.ALIGN_CENTER);
                document.add(pSub);
                document.add(new Paragraph(" "));
            }

            Paragraph title = new Paragraph("TAHLILIY HISOBOT — " + getScopeTitle(req).toUpperCase(), titleFont);
            title.setAlignment(Element.ALIGN_CENTER);
            document.add(title);

            Paragraph pDate = new Paragraph("Sana: " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")), normalFont);
            pDate.setAlignment(Element.ALIGN_RIGHT);
            document.add(pDate);
            document.add(new Paragraph(" "));

            List<Student> students = filterStudents(req);
            List<Certificate> certs = filterCertificates(req, students);
            List<BsbChsb> bsbList = filterAssessments(req, students);
            String code = req.getReportCode() != null ? req.getReportCode().toUpperCase().trim() : "";

            // Summary Table / Cards (Tailored strictly to report category!)
            PdfPTable sumTable = new PdfPTable(4);
            sumTable.setWidthPercentage(100);
            sumTable.setSpacingAfter(15);

            String k1, k2, k3, k4;
            if (code.startsWith("ZAK")) {
                List<ZakovatTeam> zTeams = filterZakovatTeamsByCode(code);
                String leader = !zTeams.isEmpty() ? zTeams.get(0).getTeamName() : "-";
                double maxSc = zTeams.stream().mapToDouble(ZakovatTeam::getScore).max().orElse(0.0);
                int maxRnd = zTeams.stream().mapToInt(ZakovatTeam::getRoundsPlayed).max().orElse(0);
                k1 = "Jamoalar soni: " + zTeams.size();
                k2 = "Peshqadam: " + leader;
                k3 = "Eng yuqori ball: " + maxSc;
                k4 = "Turlar soni: " + maxRnd;
            } else if (code.startsWith("SPORT")) {
                List<SchoolEvent> sEvents = filterSportEvents();
                String champ = sEvents.stream().filter(e -> e.isHasWinners() && e.getWinnerFirst() != null && !e.getWinnerFirst().isBlank())
                        .map(SchoolEvent::getWinnerFirst).findFirst().orElse("-");
                long doneCnt = sEvents.stream().filter(e -> "OTKAZILGAN".equalsIgnoreCase(e.getStatus())).count();
                k1 = "Musobaqalar: " + sEvents.size();
                k2 = "Yakunlangan: " + doneCnt;
                k3 = "Chempion sinf: " + champ;
                k4 = "Yo'nalish: Sport Full";
            } else if (code.startsWith("CAB") || code.startsWith("VAZ")) {
                List<SystemUser> cab = roleService != null ? roleService.getCabinetMembers() : Collections.emptyList();
                long act = cab.stream().filter(SystemUser::isActive).count();
                k1 = "Vazirlar soni: " + cab.size();
                k2 = "Faol a'zolar: " + act;
                k3 = "Sinflar: " + classService.getAllClasses().size();
                k4 = "Organ: Parlament";
            } else if (code.startsWith("CERT")) {
                long ielts = certs.stream().filter(c -> "IELTS".equalsIgnoreCase(c.getCategory())).count();
                long sat = certs.stream().filter(c -> "SAT".equalsIgnoreCase(c.getCategory())).count();
                long cefr = certs.stream().filter(c -> "CEFR".equalsIgnoreCase(c.getCategory())).count();
                k1 = "Jami sertifikat: " + certs.size();
                k2 = "IELTS: " + ielts;
                k3 = "SAT: " + sat;
                k4 = "CEFR / Milliy: " + cefr;
            } else if (code.startsWith("CHSB")) {
                double avgChsb = bsbList.stream().mapToDouble(BsbChsb::getChsbScore).filter(v -> v > 0).average().orElse(0.0);
                double avgFinal = bsbList.stream().mapToDouble(BsbChsb::getFinalScore).filter(v -> v > 0).average().orElse(0.0);
                long honors = bsbList.stream().filter(b -> b.getFinalScore() >= 86).count();
                k1 = "Baholar soni: " + bsbList.size();
                k2 = String.format("O'rtacha CHSB: %.1f", avgChsb);
                k3 = String.format("Yakuniy ball: %.1f", avgFinal);
                k4 = "A'lochilar (86+): " + honors;
            } else {
                double avgChsb = students.stream().mapToDouble(Student::getAvgChsb).filter(v -> v > 0).average().orElse(0.0);
                double avgFinal = students.stream().mapToDouble(Student::getAvgFinal).filter(v -> v > 0).average().orElse(0.0);
                k1 = "Jami o'quvchilar: " + students.size();
                k2 = "Sertifikatlar: " + certs.size();
                k3 = String.format("O'rtacha CHSB: %.1f", avgChsb);
                k4 = String.format("Yakuniy ball: %.1f", avgFinal);
            }

            for (String txt : new String[]{k1, k2, k3, k4}) {
                PdfPCell c = new PdfPCell(new Phrase(txt, boldFont));
                c.setPadding(8);
                c.setBackgroundColor(new Color(245, 245, 247));
                sumTable.addCell(c);
            }
            document.add(sumTable);

            if (code.startsWith("CAB") || code.startsWith("VAZ")) {
                List<SystemUser> cabinet = roleService != null ? roleService.getCabinetMembers() : Collections.emptyList();
                PdfPTable table = new PdfPTable(new float[]{1f, 3.5f, 3.5f, 2f, 2.5f, 1.5f});
                table.setWidthPercentage(100);
                for (String h : new String[]{"№", "Lavozim", "F.I.SH.", "Sinf", "Telefon", "Holat"}) {
                    PdfPCell cell = new PdfPCell(new Phrase(h, headerFont));
                    cell.setBackgroundColor(new Color(0, 113, 227));
                    cell.setPadding(5);
                    cell.setHorizontalAlignment(Element.ALIGN_CENTER);
                    table.addCell(cell);
                }
                int idx = 1;
                for (SystemUser m : cabinet) {
                    table.addCell(new Phrase(String.valueOf(idx++), normalFont));
                    table.addCell(new Phrase(m.getRoleDisplayName() != null ? m.getRoleDisplayName() : (m.getRoleName() != null ? m.getRoleName() : "-"), normalFont));
                    table.addCell(new Phrase(m.getFullName() != null ? m.getFullName() : "-", normalFont));
                    table.addCell(new Phrase(m.getClassCode() != null ? m.getClassCode() : "-", normalFont));
                    table.addCell(new Phrase(m.getPhone() != null ? m.getPhone() : "-", normalFont));
                    table.addCell(new Phrase(m.isActive() ? "Faol" : "Nofaol", normalFont));
                }
                document.add(table);
            } else if (code.startsWith("ZAK")) {
                List<ZakovatTeam> teams = filterZakovatTeamsByCode(code);
                PdfPTable table = new PdfPTable(new float[]{1f, 3.5f, 1.8f, 4f, 1.3f, 1.3f});
                table.setWidthPercentage(100);
                for (String h : new String[]{"O'rin", "Jamoa nomi", "Sinf", "Sardor va tarkib", "Ball", "Tur"}) {
                    PdfPCell cell = new PdfPCell(new Phrase(h, headerFont));
                    cell.setBackgroundColor(new Color(0, 113, 227));
                    cell.setPadding(5);
                    cell.setHorizontalAlignment(Element.ALIGN_CENTER);
                    table.addCell(cell);
                }
                int idx = 1;
                for (ZakovatTeam t : teams) {
                    table.addCell(new Phrase(String.valueOf(t.getRankPosition() > 0 ? t.getRankPosition() : idx++), normalFont));
                    table.addCell(new Phrase(t.getTeamName() != null ? t.getTeamName() : "-", normalFont));
                    table.addCell(new Phrase(t.getClassCode() != null ? t.getClassCode() : "-", normalFont));
                    table.addCell(new Phrase(t.getCaptainName() != null ? t.getCaptainName() : "-", normalFont));
                    table.addCell(new Phrase(String.valueOf(t.getScore()), normalFont));
                    table.addCell(new Phrase(String.valueOf(t.getRoundsPlayed()), normalFont));
                }
                document.add(table);
            } else if (code.startsWith("SPORT")) {
                List<SchoolEvent> sportEvents = filterSportEvents();
                PdfPTable table = new PdfPTable(new float[]{0.8f, 3.5f, 1.8f, 1.4f, 1.4f, 1.4f, 4f});
                table.setWidthPercentage(100);
                for (String h : new String[]{"№", "Musobaqa", "Sana", "1-o'rin", "2-o'rin", "3-o'rin", "Natijalar"}) {
                    PdfPCell cell = new PdfPCell(new Phrase(h, headerFont));
                    cell.setBackgroundColor(new Color(0, 113, 227));
                    cell.setPadding(5);
                    cell.setHorizontalAlignment(Element.ALIGN_CENTER);
                    table.addCell(cell);
                }
                int idx = 1;
                for (SchoolEvent ev : sportEvents) {
                    table.addCell(new Phrase(String.valueOf(idx++), normalFont));
                    table.addCell(new Phrase(ev.getTitle() != null ? ev.getTitle() : "-", normalFont));
                    table.addCell(new Phrase(ev.getEventDate() != null ? ev.getEventDate() : "-", normalFont));
                    table.addCell(new Phrase(ev.isHasWinners() && ev.getWinnerFirst() != null && !ev.getWinnerFirst().isBlank() ? ev.getWinnerFirst() : "-", normalFont));
                    table.addCell(new Phrase(ev.isHasWinners() && ev.getWinnerSecond() != null && !ev.getWinnerSecond().isBlank() ? ev.getWinnerSecond() : "-", normalFont));
                    table.addCell(new Phrase(ev.isHasWinners() && ev.getWinnerThird() != null && !ev.getWinnerThird().isBlank() ? ev.getWinnerThird() : "-", normalFont));
                    table.addCell(new Phrase(ev.getDescription() != null ? ev.getDescription() : "-", normalFont));
                }
                document.add(table);
            } else {
                // Students Table
                if (req.isIncStudentList() && !students.isEmpty()) {
                    PdfPTable table = new PdfPTable(new float[]{1f, 4f, 2f, 2f, 2f, 2.5f});
                    table.setWidthPercentage(100);
                    table.setSpacingAfter(12);

                    String[] headers = {"№", "F.I.SH.", "Sinf", "Sertifikat", "CHSB (40)", "Yakuniy (100)"};
                    for (String h : headers) {
                        PdfPCell cell = new PdfPCell(new Phrase(h, headerFont));
                        cell.setBackgroundColor(new Color(0, 113, 227));
                        cell.setPadding(5);
                        cell.setHorizontalAlignment(Element.ALIGN_CENTER);
                        table.addCell(cell);
                    }

                    int idx = 1;
                    for (Student s : students) {
                        table.addCell(new Phrase(String.valueOf(idx++), normalFont));
                        table.addCell(new Phrase(s.getFullName() != null ? s.getFullName() : "-", normalFont));
                        table.addCell(new Phrase(s.getClassCode() != null ? s.getClassCode() : "-", normalFont));
                        table.addCell(new Phrase(String.valueOf(s.getCertCount()), normalFont));
                        table.addCell(new Phrase(String.format("%.1f", s.getAvgChsb()), normalFont));
                        table.addCell(new Phrase(String.format("%.1f", s.getAvgFinal()), normalFont));
                    }
                    document.add(table);
                }

                // Certificates Table
                if (req.isIncCertificates() && !certs.isEmpty()) {
                    Paragraph pCertH = new Paragraph("Sertifikatlar reyestri", boldFont);
                    pCertH.setSpacingAfter(6);
                    document.add(pCertH);
                    PdfPTable cTable = new PdfPTable(new float[]{1f, 3.5f, 1.8f, 1.8f, 3.5f, 1.5f});
                    cTable.setWidthPercentage(100);
                    cTable.setSpacingAfter(12);
                    for (String h : new String[]{"№", "O'quvchi", "Sinf", "Tur", "Sertifikat", "Ball"}) {
                        PdfPCell cell = new PdfPCell(new Phrase(h, headerFont));
                        cell.setBackgroundColor(new Color(0, 113, 227));
                        cell.setPadding(5);
                        cell.setHorizontalAlignment(Element.ALIGN_CENTER);
                        cTable.addCell(cell);
                    }
                    int idx = 1;
                    for (Certificate c : certs) {
                        cTable.addCell(new Phrase(String.valueOf(idx++), normalFont));
                        cTable.addCell(new Phrase(c.getStudentName() != null ? c.getStudentName() : "-", normalFont));
                        cTable.addCell(new Phrase(c.getClassCode() != null ? c.getClassCode() : "-", normalFont));
                        cTable.addCell(new Phrase(c.getCategory() != null ? c.getCategory() : "-", normalFont));
                        cTable.addCell(new Phrase(c.getTitle() != null ? c.getTitle() : "-", normalFont));
                        cTable.addCell(new Phrase(c.getScore() != null ? c.getScore() : "-", normalFont));
                    }
                    document.add(cTable);
                }

                // Assessments Table
                if ((req.isIncBsb() || req.isIncChsb() || code.startsWith("CHSB")) && !bsbList.isEmpty()) {
                    Paragraph pBsbH = new Paragraph("CHSB va Yakuniy baholar", boldFont);
                    pBsbH.setSpacingAfter(6);
                    document.add(pBsbH);
                    PdfPTable bTable = new PdfPTable(new float[]{1f, 3.5f, 1.8f, 2.5f, 1.2f, 1.5f, 1.8f});
                    bTable.setWidthPercentage(100);
                    bTable.setSpacingAfter(12);
                    for (String h : new String[]{"№", "O'quvchi", "Sinf", "Fan", "Chorak", "CHSB", "Yakuniy"}) {
                        PdfPCell cell = new PdfPCell(new Phrase(h, headerFont));
                        cell.setBackgroundColor(new Color(0, 113, 227));
                        cell.setPadding(5);
                        cell.setHorizontalAlignment(Element.ALIGN_CENTER);
                        bTable.addCell(cell);
                    }
                    int idx = 1;
                    for (BsbChsb b : bsbList) {
                        bTable.addCell(new Phrase(String.valueOf(idx++), normalFont));
                        bTable.addCell(new Phrase(b.getStudentName() != null ? b.getStudentName() : "-", normalFont));
                        bTable.addCell(new Phrase(b.getClassCode() != null ? b.getClassCode() : "-", normalFont));
                        bTable.addCell(new Phrase(b.getSubject() != null ? b.getSubject() : "-", normalFont));
                        bTable.addCell(new Phrase(String.valueOf(b.getQuarter()), normalFont));
                        bTable.addCell(new Phrase(String.valueOf(b.getChsbScore()), normalFont));
                        bTable.addCell(new Phrase(String.valueOf(b.getFinalScore()), normalFont));
                    }
                    document.add(bTable);
                }
            }

            document.add(new Paragraph(" "));
            Paragraph pSign = new Paragraph(
                    "Maktab direktori:                          ___________________ /                 /\n" +
                    "Maktab bosh tahlilchisi (Analitik):         ___________________ / J. To'xtayev /\n" +
                    "Maktab ma'muriyati:                         ___________________ /                 /\n" +
                    "Maktab parlamenti mas'uli:                  ___________________ /                 /", boldFont);
            pSign.setSpacingBefore(25);
            document.add(pSign);

            document.close();
            return out.toByteArray();
        }
    }

    private byte[] generateEventPdf(ReportRequest req) throws DocumentException, IOException {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            com.lowagie.text.Document document = new com.lowagie.text.Document(PageSize.A4.rotate(), 32, 32, 34, 34);
            PdfWriter.getInstance(document, out);
            document.open();

            com.lowagie.text.Font titleFont = createUnicodePdfFont(14, com.lowagie.text.Font.BOLD, Color.BLACK);
            com.lowagie.text.Font subTitleFont = createUnicodePdfFont(11, com.lowagie.text.Font.BOLD, new Color(15, 41, 74));
            com.lowagie.text.Font normalFont = createUnicodePdfFont(9, com.lowagie.text.Font.NORMAL, new Color(30, 41, 59));
            com.lowagie.text.Font boldFont = createUnicodePdfFont(9, com.lowagie.text.Font.BOLD, Color.BLACK);
            com.lowagie.text.Font headerFont = createUnicodePdfFont(9, com.lowagie.text.Font.BOLD, Color.WHITE);

            String target = req.getTargetId();
            SchoolEvent ev = null;
            if (target != null && !target.isBlank()) {
                try {
                    ev = eventService.getEventById(Long.parseLong(target));
                } catch (Exception ignored) {}
            }

            // Official Header
            if (req.isIncOfficialHeader()) {
                Paragraph pOrg = new Paragraph("SERGELI TUMAN IXTISOSLASHTIRILGAN MAKTABI", subTitleFont);
                pOrg.setAlignment(Element.ALIGN_CENTER);
                document.add(pOrg);

                Paragraph pSub = new Paragraph("Maktab ma'muriyati va Prezidentlik Kengashi monitoring tizimi (sergelitim.uz)", normalFont);
                pSub.setAlignment(Element.ALIGN_CENTER);
                document.add(pSub);
                document.add(new Paragraph(" "));
            }

            Paragraph title = new Paragraph("TAHLILIY HISOBOT — TADBIR VA DAVOMAT MONITORINGI", titleFont);
            title.setAlignment(Element.ALIGN_CENTER);
            document.add(title);

            Paragraph pSubT = new Paragraph(ev != null ? "Tadbir: " + ev.getTitle() : "Barcha maktab tadbirlari umumiy hisoboti", subTitleFont);
            pSubT.setAlignment(Element.ALIGN_CENTER);
            document.add(pSubT);

            Paragraph pDate = new Paragraph("Sana: " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")), normalFont);
            pDate.setAlignment(Element.ALIGN_RIGHT);
            document.add(pDate);
            document.add(new Paragraph(" "));

            if (ev != null) {
                List<EventParticipant> parts = eventService.getParticipants(ev.getId());
                long attendedMinisters = parts.stream().filter(p -> "QATNASHDI".equalsIgnoreCase(p.getAttendance())).count();
                String[] minister = getResponsibleMinisterForEvent(ev);

                List<String> partClasses = new ArrayList<>();
                if (ev.getParticipatingClasses() != null && !ev.getParticipatingClasses().isBlank()) {
                    for (String c : ev.getParticipatingClasses().split(",")) {
                        if (!c.trim().isBlank()) partClasses.add(c.trim());
                    }
                } else {
                    partClasses.addAll(calculateClassStats(parts).stream().map(ClassParticipationStat::getClassCode).toList());
                }

                // Top KPI Summary Cards (4 Cards)
                PdfPTable infoTable = new PdfPTable(4);
                infoTable.setWidthPercentage(100);
                infoTable.setSpacingAfter(12);

                String winnerText = (ev.isHasWinners() && ev.getWinnerFirst() != null && !ev.getWinnerFirst().isBlank()) ? ev.getWinnerFirst() : "Mavjud emas";

                PdfPCell c1 = new PdfPCell(new Phrase("Ishtirokchi sinflar: " + partClasses.size() + " ta", boldFont));
                PdfPCell c2 = new PdfPCell(new Phrase("G'olib sinf: " + winnerText, boldFont));
                PdfPCell c3 = new PdfPCell(new Phrase("Parlament davomati: " + attendedMinisters + " nafar", boldFont));
                PdfPCell c4 = new PdfPCell(new Phrase("Holati: " + (ev.getStatus() != null ? ev.getStatus() : "O'tkazilgan"), boldFont));

                c1.setPadding(8); c2.setPadding(8); c3.setPadding(8); c4.setPadding(8);
                c1.setBackgroundColor(new Color(245, 245, 247));
                c2.setBackgroundColor(new Color(245, 245, 247));
                c3.setBackgroundColor(new Color(245, 245, 247));
                c4.setBackgroundColor(new Color(245, 245, 247));
                infoTable.addCell(c1); infoTable.addCell(c2); infoTable.addCell(c3); infoTable.addCell(c4);
                document.add(infoTable);

                Paragraph pDetails = new Paragraph(
                        "O'tkazilgan sana: " + (ev.getEventDate() != null ? ev.getEventDate() : "-") +
                        " | Joylashuv: " + (ev.getLocation() != null ? ev.getLocation() : "Maktab") +
                        " | Yo'nalish: " + (ev.getCategory() != null ? ev.getCategory() : "Umumiy") + "\n" +
                        "Qamrab olingan sinflar ro'yxati: " + (partClasses.isEmpty() ? "Aniqlanmagan" : String.join(", ", partClasses)) + "\n" +
                        "Mas'ul tashkilotchi: " + minister[0] + " — " + minister[1] + " (tel: " + minister[2] + ")", normalFont);
                pDetails.setSpacingAfter(10);
                document.add(pDetails);

                // Table 1: Classes breakdown
                Paragraph pTbl1Head = new Paragraph("1. Ishtirok etgan sinflar reyestri va o'rinlari", boldFont);
                pTbl1Head.setSpacingAfter(6);
                document.add(pTbl1Head);

                if (!partClasses.isEmpty()) {
                    PdfPTable classTable = new PdfPTable(new float[]{1f, 3f, 3f, 3f});
                    classTable.setWidthPercentage(100);
                    classTable.setSpacingAfter(14);

                    String[] cHeaders = {"№", "Sinf kodi", "Ishtirok holati", "Natijasi / O'rni"};
                    for (String h : cHeaders) {
                        PdfPCell cell = new PdfPCell(new Phrase(h, headerFont));
                        cell.setBackgroundColor(new Color(0, 113, 227));
                        cell.setPadding(5);
                        cell.setHorizontalAlignment(Element.ALIGN_CENTER);
                        classTable.addCell(cell);
                    }

                    int cIdx = 1;
                    for (String clsCode : partClasses) {
                        classTable.addCell(new Phrase(String.valueOf(cIdx++), normalFont));
                        classTable.addCell(new Phrase(clsCode, boldFont));
                        classTable.addCell(new Phrase("Qatnashdi", normalFont));

                        String rank = "Ishtirokchi";
                        if (clsCode.equalsIgnoreCase(ev.getWinnerFirst())) rank = "1-o'rin (G'olib)";
                        else if (clsCode.equalsIgnoreCase(ev.getWinnerSecond())) rank = "2-o'rin";
                        else if (clsCode.equalsIgnoreCase(ev.getWinnerThird())) rank = "3-o'rin";
                        classTable.addCell(new Phrase(rank, boldFont));
                    }
                    document.add(classTable);
                }

                // Table 2: Participants list (Maktab parlamenti)
                Paragraph pTbl2Head = new Paragraph("2. Maktab Parlamenti va Tashkilotchilar davomati", boldFont);
                pTbl2Head.setSpacingAfter(6);
                document.add(pTbl2Head);

                if (!parts.isEmpty()) {
                    PdfPTable table = new PdfPTable(new float[]{1f, 4f, 2f, 3f, 2f});
                    table.setWidthPercentage(100);

                    String[] headers = {"№", "Vazir / Mas'ul (F.I.SH.)", "Sinf", "Tadbirdagi roli", "Davomat holati"};
                    for (String h : headers) {
                        PdfPCell cell = new PdfPCell(new Phrase(h, headerFont));
                        cell.setBackgroundColor(new Color(0, 113, 227));
                        cell.setPadding(5);
                        cell.setHorizontalAlignment(Element.ALIGN_CENTER);
                        table.addCell(cell);
                    }

                    int idx = 1;
                    for (EventParticipant ep : parts) {
                        table.addCell(new Phrase(String.valueOf(idx++), normalFont));
                        table.addCell(new Phrase(ep.getStudentName() != null ? ep.getStudentName() : "-", normalFont));
                        table.addCell(new Phrase(ep.getClassCode() != null ? ep.getClassCode() : "-", normalFont));
                        table.addCell(new Phrase(ep.getRoleOrResult() != null ? ep.getRoleOrResult() : "Mas'ul", normalFont));
                        table.addCell(new Phrase("QATNASHDI".equalsIgnoreCase(ep.getAttendance()) ? "Qatnashdi" : "Qatnashmadi", normalFont));
                    }
                    document.add(table);
                }

                document.add(new Paragraph(" "));
                Paragraph pSign = new Paragraph(
                        "Maktab direktori:                          ___________________ /                 /\n" +
                        "Maktab bosh tahlilchisi (Analitik):         ___________________ / J. To'xtayev /\n" +
                        "Maktab ma'muriyati:                         ___________________ /                 /\n" +
                        "Mas'ul tashkilotchi (" + minister[0] + "):          ___________________ / " + minister[1] + " /", boldFont);
                pSign.setSpacingBefore(25);
                document.add(pSign);

            } else {
                List<SchoolEvent> events = eventService.getAllEvents();
                PdfPTable table = new PdfPTable(new float[]{1f, 4f, 2f, 2f, 2f, 2f});
                table.setWidthPercentage(100);

                String[] headers = {"№", "Tadbir nomi", "Yo'nalish", "Sana", "Joylashuv", "Holati"};
                for (String h : headers) {
                    PdfPCell cell = new PdfPCell(new Phrase(h, headerFont));
                    cell.setBackgroundColor(new Color(0, 113, 227));
                    cell.setPadding(5);
                    cell.setHorizontalAlignment(Element.ALIGN_CENTER);
                    table.addCell(cell);
                }

                int idx = 1;
                for (SchoolEvent e : events) {
                    table.addCell(new Phrase(String.valueOf(idx++), normalFont));
                    table.addCell(new Phrase(e.getTitle(), normalFont));
                    table.addCell(new Phrase(e.getCategory() != null ? e.getCategory() : "-", normalFont));
                    table.addCell(new Phrase(e.getEventDate() != null ? e.getEventDate() : "-", normalFont));
                    table.addCell(new Phrase(e.getLocation() != null ? e.getLocation() : "-", normalFont));
                    table.addCell(new Phrase(e.getStatus() != null ? e.getStatus() : "O'tkazilgan", normalFont));
                }
                document.add(table);

                document.add(new Paragraph(" "));
                Paragraph pSign = new Paragraph(
                        "Maktab direktori:                          ___________________ /                 /\n" +
                        "Maktab bosh tahlilchisi (Analitik):         ___________________ / J. To'xtayev /\n" +
                        "Maktab ma'muriyati:                         ___________________ /                 /\n" +
                        "Maktab parlamenti mas'uli:                  ___________________ /                 /", boldFont);
                pSign.setSpacingBefore(25);
                document.add(pSign);
            }

            document.close();
            return out.toByteArray();
        }
    }

    // ==========================================
    // 4. CSV (.CSV) GENERATION (COMMONS CSV)
    // ==========================================
    public byte[] generateCsv(ReportRequest req) throws IOException {
        if (isEventRequest(req)) {
            return generateEventCsv(req);
        }

        try (ByteArrayOutputStream out = new ByteArrayOutputStream();
             OutputStreamWriter writer = new OutputStreamWriter(out, StandardCharsets.UTF_8);
             CSVPrinter printer = new CSVPrinter(writer, CSVFormat.DEFAULT)) {

            out.write(0xEF);
            out.write(0xBB);
            out.write(0xBF);

            List<Student> students = filterStudents(req);
            List<Certificate> certs = filterCertificates(req, students);
            List<BsbChsb> bsbList = filterAssessments(req, students);
            String code = req.getReportCode() != null ? req.getReportCode().toUpperCase().trim() : "";

            if (code.startsWith("CAB") || code.startsWith("VAZ")) {
                printer.printRecord("ID", "Lavozim", "FISH", "Sinf", "Telefon", "Telegram", "Holati");
                for (SystemUser m : (roleService != null ? roleService.getCabinetMembers() : Collections.<SystemUser>emptyList())) {
                    printer.printRecord(m.getId(), m.getRoleDisplayName(), m.getFullName(), m.getClassCode(), m.getPhone(), m.getTelegramContact(), m.isActive() ? "Faol" : "Nofaol");
                }
            } else if (code.startsWith("ZAK")) {
                printer.printRecord("Orin", "Jamoa_Nomi", "Sinf", "Sardor_va_Tarkib", "Ball", "Turlar");
                for (ZakovatTeam t : filterZakovatTeamsByCode(code)) {
                    printer.printRecord(t.getRankPosition(), t.getTeamName(), t.getClassCode(), t.getCaptainName(), t.getScore(), t.getRoundsPlayed());
                }
            } else if (code.startsWith("SPORT")) {
                printer.printRecord("ID", "Musobaqa_Nomi", "Sana", "Joylashuv", "1_Orin", "2_Orin", "3_Orin", "Holati", "Tavsif");
                for (SchoolEvent ev : filterSportEvents()) {
                    printer.printRecord(ev.getId(), ev.getTitle(), ev.getEventDate(), ev.getLocation(), ev.getWinnerFirst(), ev.getWinnerSecond(), ev.getWinnerThird(), ev.getStatus(), ev.getDescription());
                }
            } else if (code.startsWith("CERT") || (req.isIncCertificates() && !req.isIncStudentList())) {
                printer.printRecord("ID", "Oquvchi", "Sinf", "Yonalish", "Sertifikat", "Ball", "Tashkilot", "Sana");
                for (Certificate c : certs) {
                    printer.printRecord(c.getId(), c.getStudentName(), c.getClassCode(), c.getCategory(), c.getTitle(), c.getScore(), c.getIssuer(), c.getIssueDate());
                }
            } else if (code.startsWith("CHSB") || ((req.isIncBsb() || req.isIncChsb()) && !req.isIncStudentList())) {
                printer.printRecord("ID", "Oquvchi", "Sinf", "Fan", "Chorak", "CHSB_40", "Yakuniy_100", "Sana");
                for (BsbChsb b : bsbList) {
                    printer.printRecord(b.getId(), b.getStudentName(), b.getClassCode(), b.getSubject(), b.getQuarter(), b.getChsbScore(), b.getFinalScore(), b.getRecordedDate());
                }
            } else {
                printer.printRecord("ID", "F.I.SH.", "Sinf", "Eski_Sinf", "Jinsi", "Tugilgan_Sana",
                                    "Telefon", "Telegram", "Sertifikatlar_Soni", "Ortacha_CHSB", "Ortacha_Yakuniy_Ball", "Volontyorlik_Soati", "Tadbirlar_Soni");

                for (Student s : students) {
                    printer.printRecord(
                            s.getId(),
                            s.getFullName(),
                            s.getClassCode(),
                            s.getLegacyCode(),
                            s.getGender(),
                            s.getBirthDate(),
                            s.getPhone(),
                            s.getTelegramUsername(),
                            s.getCertCount(),
                            s.getAvgChsb(),
                            s.getAvgFinal(),
                            s.getVolunteerHours(),
                            s.getEventsCount()
                    );
                }
            }
            printer.flush();
            return out.toByteArray();
        }
    }

    private byte[] generateEventCsv(ReportRequest req) throws IOException {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream();
             OutputStreamWriter writer = new OutputStreamWriter(out, StandardCharsets.UTF_8);
             CSVPrinter printer = new CSVPrinter(writer, CSVFormat.DEFAULT)) {

            out.write(0xEF);
            out.write(0xBB);
            out.write(0xBF);

            String target = req.getTargetId();
            SchoolEvent ev = null;
            if (target != null && !target.isBlank()) {
                try {
                    ev = eventService.getEventById(Long.parseLong(target));
                } catch (Exception ignored) {}
            }

            if (ev != null) {
                List<EventParticipant> parts = eventService.getParticipants(ev.getId());
                List<String> distinctClasses = new ArrayList<>();
                if (ev.getParticipatingClasses() != null && !ev.getParticipatingClasses().isBlank()) {
                    for (String c : ev.getParticipatingClasses().split(",")) {
                        if (!c.trim().isBlank()) distinctClasses.add(c.trim());
                    }
                } else {
                    distinctClasses.addAll(calculateClassStats(parts).stream().map(ClassParticipationStat::getClassCode).toList());
                }
                String classesStr = String.join("; ", distinctClasses);
                String[] minister = getResponsibleMinisterForEvent(ev);

                printer.printRecord("Tadbir_ID", "Tadbir_Nomi", "Oquvchi_FISH", "Sinf", "Roli_Yoki_Natijasi", "Davomati", "Tadbir_Sanasi", "Tadbir_Turi", "Joylashuv", "Masul_Vazirlik", "Masul_Shaxs", "Qatnashgan_Sinflar_Soni", "Sinflar_Royxati");
                for (EventParticipant ep : parts) {
                    printer.printRecord(
                            ev.getId(),
                            ev.getTitle(),
                            ep.getStudentName(),
                            ep.getClassCode(),
                            ep.getRoleOrResult(),
                            ep.getAttendance(),
                            ev.getEventDate(),
                            ev.getCategory(),
                            ev.getLocation(),
                            minister[0],
                            minister[1],
                            distinctClasses.size(),
                            classesStr
                    );
                }
            } else {
                List<SchoolEvent> events = eventService.getAllEvents();
                printer.printRecord("ID", "Tadbir_Nomi", "Yonalishi", "Sanasi", "Joylashuvi", "Holati", "Qatnashuvchilar_Soni", "Tavsif");
                for (SchoolEvent e : events) {
                    printer.printRecord(
                            e.getId(),
                            e.getTitle(),
                            e.getCategory(),
                            e.getEventDate(),
                            e.getLocation(),
                            e.getStatus(),
                            e.getParticipantCount(),
                            e.getDescription()
                    );
                }
            }
            printer.flush();
            return out.toByteArray();
        }
    }

    // ==========================================
    // 5. JSON (.JSON) GENERATION (JACKSON)
    // ==========================================
    public byte[] generateJson(ReportRequest req) throws IOException {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("school", "Sergeli tuman ixtisoslashtirilgan maktabi (Sergeli TIM)");
        data.put("portal", "sergelitim.uz");
        data.put("generatedAt", LocalDateTime.now().toString());
        data.put("scope", req.getScope());
        data.put("targetId", req.getTargetId());

        if (isEventRequest(req)) {
            String target = req.getTargetId();
            SchoolEvent ev = null;
            if (target != null && !target.isBlank()) {
                try {
                    ev = eventService.getEventById(Long.parseLong(target));
                } catch (Exception ignored) {}
            }

            if (ev != null) {
                List<EventParticipant> parts = eventService.getParticipants(ev.getId());
                long attended = parts.stream().filter(p -> "QATNASHDI".equalsIgnoreCase(p.getAttendance())).count();
                long absent = parts.size() - attended;
                double rate = parts.isEmpty() ? 0.0 : Math.round((attended * 1000.0) / parts.size()) / 10.0;
                List<ClassParticipationStat> classStats = calculateClassStats(parts);
                List<String> distinctClasses = classStats.stream().map(ClassParticipationStat::getClassCode).toList();
                String[] minister = getResponsibleMinisterForEvent(ev);

                data.put("event", ev);

                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("totalRegistered", parts.size());
                metrics.put("attendedCount", attended);
                metrics.put("absentCount", absent);
                metrics.put("attendanceRate", rate);
                metrics.put("participatingClassesCount", distinctClasses.size());
                metrics.put("participatingClasses", distinctClasses);
                metrics.put("classBreakdown", classStats);
                data.put("metrics", metrics);

                Map<String, Object> respMinister = new LinkedHashMap<>();
                respMinister.put("ministryTitle", minister[0]);
                respMinister.put("fullName", minister[1]);
                respMinister.put("phone", minister[2]);
                data.put("responsibleMinister", respMinister);

                data.put("participants", parts);
                return objectMapper.writeValueAsBytes(data);
            } else {
                data.put("events", eventService.getAllEvents());
                return objectMapper.writeValueAsBytes(data);
            }
        }

        List<Student> students = filterStudents(req);
        String code = req.getReportCode() != null ? req.getReportCode().toUpperCase().trim() : "";
        if (code.startsWith("CAB") || code.startsWith("VAZ")) {
            data.put("cabinet", roleService != null ? roleService.getCabinetMembers() : Collections.emptyList());
            return objectMapper.writeValueAsBytes(data);
        }
        if (code.startsWith("ZAK")) {
            data.put("zakovatTeams", filterZakovatTeamsByCode(code));
            return objectMapper.writeValueAsBytes(data);
        }
        if (code.startsWith("SPORT")) {
            data.put("sportEvents", filterSportEvents());
            return objectMapper.writeValueAsBytes(data);
        }
        if (code.startsWith("CERT")) {
            List<Certificate> certList = filterCertificates(req, students);
            data.put("certificatesCount", certList.size());
            data.put("certificates", certList);
            return objectMapper.writeValueAsBytes(data);
        }
        if (code.startsWith("CHSB")) {
            List<BsbChsb> bList = filterAssessments(req, students);
            data.put("assessmentsCount", bList.size());
            data.put("assessments", bList);
            return objectMapper.writeValueAsBytes(data);
        }

        data.put("studentsCount", students.size());
        if (req.isIncStudentList()) {
            data.put("students", students);
        }

        if (req.isIncCertificates()) {
            data.put("certificates", filterCertificates(req, students));
        }
        if (req.isIncBsb() || req.isIncChsb()) {
            data.put("assessments", filterAssessments(req, students));
        }
        if (req.isIncEvents()) {
            data.put("events", eventService.getAllEvents());
        }

        return objectMapper.writeValueAsBytes(data);
    }
}
