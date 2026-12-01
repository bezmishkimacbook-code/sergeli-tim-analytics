package uz.sergelitim.analytics.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import uz.sergelitim.analytics.model.*;
import uz.sergelitim.analytics.service.*;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api")
@CrossOrigin(origins = "*")
public class ApiController {

    private final ClassService classService;
    private final StudentService studentService;
    private final CertificateService certificateService;
    private final BsbChsbService bsbChsbService;
    private final EventService eventService;
    private final ReportExportService reportExportService;
    private final RoleService roleService;
    private final ReportCatalogService reportCatalogService;
    private final ZakovatService zakovatService;
    private final QrScannerService qrScannerService;
    private final CertificateForensicsService forensicsService;
    private final TelegramBotService telegramBotService;

    @Value("${app.upload.dir:uploads}")
    private String uploadDir;

    public ApiController(ClassService classService,
                         StudentService studentService,
                         CertificateService certificateService,
                         BsbChsbService bsbChsbService,
                         EventService eventService,
                         ReportExportService reportExportService,
                         RoleService roleService,
                         ReportCatalogService reportCatalogService,
                         ZakovatService zakovatService,
                         QrScannerService qrScannerService,
                         CertificateForensicsService forensicsService,
                         TelegramBotService telegramBotService) {
        this.classService = classService;
        this.studentService = studentService;
        this.certificateService = certificateService;
        this.bsbChsbService = bsbChsbService;
        this.eventService = eventService;
        this.reportExportService = reportExportService;
        this.roleService = roleService;
        this.reportCatalogService = reportCatalogService;
        this.zakovatService = zakovatService;
        this.qrScannerService = qrScannerService;
        this.forensicsService = forensicsService;
        this.telegramBotService = telegramBotService;
    }

    // ================= HEALTH =================
    public record HealthStatus(String status, String version, String javaVersion, boolean virtualThreads, boolean dbOk) {}

    @GetMapping("/health")
    public HealthStatus health() {
        boolean dbOk = false;
        try {
            dbOk = !classService.getAllClasses().isEmpty();
        } catch (Exception ignored) {}
        return new HealthStatus(
                dbOk ? "UP" : "DEGRADED",
                "2.0.0",
                System.getProperty("java.version"),
                true,
                dbOk
        );
    }

    // ================= CLASSES =================
    @GetMapping("/classes")
    public List<SchoolClass> getClasses() {
        return classService.getAllClasses();
    }

    @PostMapping("/classes")
    public SchoolClass saveClass(@RequestBody SchoolClass sc) {
        return classService.saveClass(sc);
    }

    @DeleteMapping("/classes/{id}")
    public Map<String, Boolean> deleteClass(@PathVariable Long id) {
        return Map.of("success", classService.deleteClass(id));
    }

    // ================= STUDENTS =================
    @GetMapping("/students")
    public List<Student> getStudents(@RequestParam(required = false) Long classId,
                                     @RequestParam(required = false) Integer grade) {
        if (classId != null) return studentService.getStudentsByClassId(classId);
        if (grade != null) return studentService.getStudentsByGrade(grade);
        return studentService.getAllStudents();
    }

    @GetMapping("/students/{id}")
    public Map<String, Object> getStudentProfile(@PathVariable Long id) {
        Student s = studentService.getStudentById(id);
        if (s == null) return Collections.emptyMap();

        Map<String, Object> map = new HashMap<>();
        map.put("student", s);
        map.put("certificates", certificateService.getCertificatesByStudent(id));
        map.put("assessments", bsbChsbService.getByStudentId(id));
        return map;
    }

    @PostMapping("/students")
    public Student saveStudent(@RequestBody Student s) {
        return studentService.saveStudent(s);
    }

    @PostMapping("/students/bulk")
    public ResponseEntity<?> saveBulkStudents(@RequestBody Map<String, Object> body) {
        Long classId = (body.get("classId") != null && !String.valueOf(body.get("classId")).isBlank())
                ? Long.valueOf(body.get("classId").toString()) : null;
        String linesText = body.get("linesText") != null ? String.valueOf(body.get("linesText")) : "";
        String defaultGender = body.get("defaultGender") != null ? String.valueOf(body.get("defaultGender")).trim().toUpperCase(Locale.ROOT) : "ERKAK";
        if (!"AYOL".equals(defaultGender)) defaultGender = "ERKAK";

        if (classId == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Iltimos, sinfni tanlang!"));
        }
        if (linesText.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "O'quvchilar ro'yxati bo'sh!"));
        }

        List<Student> existing = new ArrayList<>(studentService.getStudentsByClassId(classId));
        List<Student> added = new ArrayList<>();
        List<String> skipped = new ArrayList<>();

        for (String raw : linesText.split("\r?\n")) {
            String trimmed = raw.trim();
            if (trimmed.isBlank()) continue;
            // Remove leading numbering like "1.", "12)", "- ", "• "
            String cleaned = trimmed.replaceFirst("^[0-9]+[.)\\-:]\\s*", "").replaceFirst("^[-*•]\\s*", "").trim();
            if (cleaned.isBlank()) continue;

            // Optional gender/phone split via | or ; or tab
            String namePart = cleaned;
            String phone = "";
            String tg = "";
            String gender = defaultGender;
            String[] cols = cleaned.split("\\s*[|\\t;]\\s*");
            if (cols.length >= 2) {
                namePart = cols[0].trim();
                for (int k = 1; k < cols.length; k++) {
                    String col = cols[k].trim();
                    if (col.startsWith("@")) tg = col;
                    else if (col.matches(".*\\d{7,}.*")) phone = col;
                    else if (col.equalsIgnoreCase("qiz") || col.equalsIgnoreCase("ayol") || col.equalsIgnoreCase("f")) gender = "AYOL";
                    else if (col.equalsIgnoreCase("o'g'il") || col.equalsIgnoreCase("ogil") || col.equalsIgnoreCase("erkak") || col.equalsIgnoreCase("m")) gender = "ERKAK";
                }
            }

            if (!TelegramBotService.isValidStudentName(namePart)) {
                skipped.add(trimmed + " — to'liq F.I.SH. (kamida 2 so'z) bo'lishi kerak");
                continue;
            }

            Student dup = uz.sergelitim.analytics.util.FuzzyMatcher.matchStudent(namePart, existing);
            if (dup != null) {
                skipped.add(namePart + " — allaqachon sinfda mavjud (" + dup.getFullName() + ")");
                continue;
            }

            String finalName = uz.sergelitim.analytics.util.FuzzyMatcher.toUzbekLatinIfCyrillic(namePart);
            // Auto-detect Uzbek female surname/ending if defaultGender wasn't explicitly set to AYOL
            String lowerName = finalName.toLowerCase(Locale.ROOT);
            if (cols.length == 1 && (lowerName.matches(".*(ova|eva|yeva|qizi)\\b.*"))) {
                gender = "AYOL";
            }

            Student ns = new Student();
            ns.setClassId(classId);
            ns.setFullName(finalName);
            ns.setGender(gender);
            ns.setPhone(phone);
            ns.setTelegramUsername(tg);
            Student saved = studentService.saveStudent(ns);
            if (saved != null) {
                existing.add(saved);
                added.add(saved);
            }
        }

        return ResponseEntity.ok(Map.of(
                "success", !added.isEmpty(),
                "addedCount", added.size(),
                "skippedCount", skipped.size(),
                "skipped", skipped
        ));
    }

    @DeleteMapping("/students/{id}")
    public Map<String, Boolean> deleteStudent(@PathVariable Long id) {
        return Map.of("success", studentService.deleteStudent(id));
    }

    @PostMapping("/students/{id}/photo")
    public Map<String, Object> uploadStudentPhoto(@PathVariable Long id, @RequestParam("file") MultipartFile file) throws IOException {
        if (file.isEmpty()) return Map.of("success", false, "error", "Fayl bo'sh");
        Path dir = Paths.get(uploadDir);
        if (!Files.exists(dir)) Files.createDirectories(dir);

        String ext = file.getOriginalFilename() != null && file.getOriginalFilename().contains(".") ?
                file.getOriginalFilename().substring(file.getOriginalFilename().lastIndexOf(".")) : ".jpg";
        String name = "st_" + id + "_" + System.currentTimeMillis() + ext;
        Path target = dir.resolve(name);
        try (FileOutputStream fos = new FileOutputStream(target.toFile())) {
            fos.write(file.getBytes());
        }
        String photoUrl = "/uploads/" + name;
        studentService.updateStudentPhoto(id, photoUrl);
        return Map.of("success", true, "photoUrl", photoUrl);
    }

    // ================= CERTIFICATES =================
    @GetMapping("/certificates")
    public List<Certificate> getCertificates(@RequestParam(required = false) Long studentId,
                                             @RequestParam(required = false) String classCode,
                                             @RequestParam(required = false) String status) {
        List<Certificate> list;
        if (studentId != null) list = certificateService.getCertificatesByStudent(studentId);
        else if (classCode != null) list = certificateService.getCertificatesByClass(classCode);
        else list = certificateService.getAllCertificates();

        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            String targetStatus = status.trim().toUpperCase(Locale.ROOT);
            list = list.stream()
                    .filter(c -> targetStatus.equalsIgnoreCase(c.getStatus()))
                    .toList();
        }
        return list;
    }

    @PostMapping("/certificates")
    public Certificate saveCertificate(@RequestBody Certificate c) {
        if (c.getStatus() == null || c.getStatus().isBlank()) {
            c.setStatus(c.isVerified() ? "TASDIQLANGAN" : "KUTILMOQDA");
        }
        if (c.getFileUrl() != null && !c.getFileUrl().isBlank() && c.getTrustScore() < 0) {
            try {
                List<Certificate> existing = certificateService.getAllCertificates();
                CertificateForensicsService.ForensicReport rep = forensicsService.analyzeCertificate(c, existing, true);
                forensicsService.applyReportToCertificate(c, rep);
            } catch (Exception ignored) {
                QrScannerService.QrScanResult qr = qrScannerService.scanFromUploadUrl(c.getFileUrl());
                c.setQrDetected(qr.detected());
                c.setQrContent(qr.content());
            }
        }
        return certificateService.saveCertificate(c);
    }

    @PostMapping("/certificates/{id}/forensics")
    public ResponseEntity<?> runCertificateForensics(@PathVariable Long id) {
        Certificate existing = certificateService.getCertificateById(id);
        if (existing == null) {
            return ResponseEntity.notFound().build();
        }
        List<Certificate> all = certificateService.getAllCertificates();
        CertificateForensicsService.ForensicReport rep = forensicsService.analyzeCertificate(existing, all, true);
        forensicsService.applyReportToCertificate(existing, rep);
        Certificate updated = certificateService.updateForensics(id, existing);
        return ResponseEntity.ok(Map.of(
                "success", true,
                "report", rep,
                "certificate", updated
        ));
    }

    @PostMapping("/certificates/forensics-all")
    public ResponseEntity<?> runForensicsForAllCertificates() {
        List<Certificate> all = certificateService.getAllCertificates();
        int scanned = 0;
        for (Certificate c : all) {
            if (c.getFileUrl() == null || c.getFileUrl().isBlank()) continue;
            CertificateForensicsService.ForensicReport rep = forensicsService.analyzeCertificate(c, all, true);
            forensicsService.applyReportToCertificate(c, rep);
            certificateService.updateForensics(c.getId(), c);
            scanned++;
        }
        return ResponseEntity.ok(Map.of("success", true, "scannedCount", scanned));
    }

    @GetMapping("/certificates/{id}/ela-image")
    public ResponseEntity<byte[]> getCertificateElaImage(@PathVariable Long id) {
        Certificate existing = certificateService.getCertificateById(id);
        if (existing == null || existing.getFileUrl() == null || existing.getFileUrl().isBlank()) {
            return ResponseEntity.notFound().build();
        }
        byte[] png = forensicsService.generateElaHeatmapPng(existing.getFileUrl());
        if (png == null || png.length == 0) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(png);
    }

    @GetMapping("/certificates/{id}/tamper-mask")
    public ResponseEntity<byte[]> getCertificateTamperMask(@PathVariable Long id) {
        Certificate existing = certificateService.getCertificateById(id);
        if (existing == null || existing.getFileUrl() == null || existing.getFileUrl().isBlank()) {
            return ResponseEntity.notFound().build();
        }
        byte[] png = forensicsService.generateTamperMaskPng(existing.getFileUrl());
        if (png == null || png.length == 0) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(png);
    }

    @PostMapping("/certificates/{id}/review")
    public ResponseEntity<?> reviewCertificate(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Certificate existing = certificateService.getCertificateById(id);
        if (existing == null) {
            return ResponseEntity.notFound().build();
        }
        String status = body.get("status") != null ? String.valueOf(body.get("status")).trim().toUpperCase(Locale.ROOT) : "TASDIQLANGAN";
        String reviewNote = body.get("reviewNote") != null ? String.valueOf(body.get("reviewNote")).trim() : "";
        String reviewedBy = body.get("reviewedBy") != null && !String.valueOf(body.get("reviewedBy")).isBlank()
                ? String.valueOf(body.get("reviewedBy")).trim() : "Mr_Life";

        if ("RAD_ETILGAN".equals(status) && reviewNote.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Rad etish sababi (Izoh) kiritilishi shart!"));
        }

        Certificate updated = certificateService.reviewCertificate(id, status, reviewNote, reviewedBy);
        if (updated != null && ("TASDIQLANGAN".equals(status) || "RAD_ETILGAN".equals(status))) {
            try {
                telegramBotService.notifyCertReview(updated);
            } catch (Exception ignored) {}
        }
        return ResponseEntity.ok(Map.of("success", true, "certificate", updated));
    }

    @PostMapping("/certificates/{id}/scan-qr")
    public ResponseEntity<?> scanCertificateQr(@PathVariable Long id) {
        Certificate existing = certificateService.getCertificateById(id);
        if (existing == null) {
            return ResponseEntity.notFound().build();
        }
        QrScannerService.QrScanResult qr = qrScannerService.scanFromUploadUrl(existing.getFileUrl());
        Certificate updated = certificateService.updateQrInfo(id, qr.detected(), qr.content());
        return ResponseEntity.ok(Map.of(
                "success", true,
                "qrDetected", qr.detected(),
                "qrContent", qr.content(),
                "certificate", updated
        ));
    }

    @PostMapping("/certificates/approve-all-pending")
    public ResponseEntity<?> approveAllPending(@RequestBody(required = false) Map<String, Object> body) {
        String reviewer = (body != null && body.get("reviewedBy") != null && !String.valueOf(body.get("reviewedBy")).isBlank())
                ? String.valueOf(body.get("reviewedBy")).trim() : "Mr_Life";
        int totalPendingBefore = certificateService.getPendingCertificates().size();
        List<Certificate> approved = certificateService.approveAllPending(reviewer);
        int skippedRisky = Math.max(0, totalPendingBefore - approved.size());
        for (Certificate c : approved) {
            try {
                telegramBotService.notifyCertReview(c);
            } catch (Exception ignored) {}
        }
        return ResponseEntity.ok(Map.of(
                "success", true,
                "approvedCount", approved.size(),
                "skippedRiskyCount", skippedRisky
        ));
    }

    @DeleteMapping("/certificates/{id}")
    public Map<String, Boolean> deleteCertificate(@PathVariable Long id) {
        return Map.of("success", certificateService.deleteCertificate(id));
    }

    @PostMapping("/certificates/bulk-delete")
    public ResponseEntity<?> deleteCertificatesBulk(@RequestBody Map<String, Object> body) {
        if (!(body.get("ids") instanceof List<?> rawIds) || rawIds.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "O'chirish uchun sertifikatlar tanlanmagan!"));
        }
        int deleted = 0;
        for (Object o : rawIds) {
            try {
                Long id = Long.valueOf(String.valueOf(o));
                if (certificateService.deleteCertificate(id)) deleted++;
            } catch (NumberFormatException ignored) {}
        }
        return ResponseEntity.ok(Map.of("success", deleted > 0, "deletedCount", deleted));
    }

    @PostMapping("/certificates/preview-parse")
    public ResponseEntity<?> previewBulkCertificates(@RequestBody Map<String, Object> body) {
        Long defaultClassId = (body.get("defaultClassId") != null && !String.valueOf(body.get("defaultClassId")).isBlank())
                ? Long.valueOf(body.get("defaultClassId").toString()) : null;
        String linesText = body.get("linesText") != null ? String.valueOf(body.get("linesText")) : "";
        if (linesText.isBlank()) {
            return ResponseEntity.ok(Map.of("rows", Collections.emptyList(), "validCount", 0, "errorCount", 0));
        }

        List<SchoolClass> allClasses = classService.getAllClasses();
        SchoolClass defaultClass = defaultClassId != null ? classService.getClassById(defaultClassId) : null;
        List<Map<String, Object>> rows = new ArrayList<>();
        int validCount = 0;
        int errorCount = 0;

        String normLower = linesText.toLowerCase(Locale.ROOT)
                .replace('‘', '\'').replace('’', '\'').replace('ʻ', '\'').replace('ʼ', '\'');
        boolean isKv = normLower.matches("(?s).*(^|\n)\\s*(sinf|class|o'quvchi|oquvchi|student|sertifikat)\\s*:.*");

        if (isKv) {
            List<Map<String, String>> blocks = TelegramBotService.parseKeyValueBlocks(linesText);
            SchoolClass lastClass = defaultClass;
            for (int i = 0; i < blocks.size(); i++) {
                Map<String, String> blk = blocks.get(i);
                String bClass = blk.get("sinf");
                String bStudent = blk.get("student");
                String bCert = blk.get("cert");
                String bScore = blk.get("score");
                SchoolClass rowClass = (bClass != null && !bClass.isBlank())
                        ? uz.sergelitim.analytics.util.FuzzyMatcher.matchClass(bClass, allClasses) : lastClass;
                if (rowClass != null) lastClass = rowClass;

                String err = null;
                if (rowClass == null) err = "Sinf topilmadi";
                else if (bStudent == null || !TelegramBotService.isValidStudentName(bStudent)) err = "F.I.SH. noto'g'ri";
                else if (bCert == null || bCert.isBlank()) err = "Sertifikat nomi yo'q";

                Map<String, Object> row = new LinkedHashMap<>();
                row.put("index", i + 1);
                row.put("valid", err == null);
                row.put("error", err != null ? err : "");
                row.put("classCode", rowClass != null ? rowClass.getLegacyCode() : (bClass != null ? bClass : "-"));
                row.put("studentName", bStudent != null ? uz.sergelitim.analytics.util.FuzzyMatcher.toUzbekLatinIfCyrillic(bStudent) : "-");
                row.put("certTitle", bCert != null ? bCert : "-");
                row.put("score", (bScore != null && !bScore.isBlank()) ? bScore : (bCert != null ? TelegramBotService.extractScore(bCert) : "-"));
                row.put("category", bCert != null ? uz.sergelitim.analytics.util.FuzzyMatcher.matchCategory(bCert) : "-");
                rows.add(row);
                if (err == null) validCount++; else errorCount++;
            }
        } else {
            int idx = 0;
            for (String raw : linesText.split("\r?\n")) {
                String trimmed = raw.trim();
                if (trimmed.isBlank()) continue;
                String line = trimmed.replaceFirst("^[0-9]+[.)\\-:]\\s*", "").replaceFirst("^[-*•]\\s*", "").trim();
                if (line.isBlank()) continue;
                idx++;

                String[] clsSplit = TelegramBotService.extractClassFromLine(line);
                SchoolClass rowClass = defaultClass;
                if (clsSplit[0] != null) {
                    SchoolClass matched = uz.sergelitim.analytics.util.FuzzyMatcher.matchClass(clsSplit[0], allClasses);
                    if (matched != null) { rowClass = matched; line = clsSplit[1]; }
                }
                String[] parts = TelegramBotService.splitStudentAndCert(line);
                String stName = parts[0].replaceAll("[,•]+", " ").replaceAll("\\s+", " ").trim();
                String certDetails = parts[1].trim();

                String err = null;
                if (rowClass == null) err = "Sinf tanlanmagan";
                else if (!TelegramBotService.isValidStudentName(stName)) err = "F.I.SH. kamida 2 so'z";
                else if (certDetails.isBlank()) err = "Sertifikat nomi yo'q";

                Map<String, Object> row = new LinkedHashMap<>();
                row.put("index", idx);
                row.put("valid", err == null);
                row.put("error", err != null ? err : "");
                row.put("classCode", rowClass != null ? rowClass.getLegacyCode() : "-");
                row.put("studentName", !stName.isBlank() ? uz.sergelitim.analytics.util.FuzzyMatcher.toUzbekLatinIfCyrillic(stName) : "-");
                row.put("certTitle", !certDetails.isBlank() ? certDetails : "-");
                row.put("score", !certDetails.isBlank() ? TelegramBotService.extractScore(certDetails) : "-");
                row.put("category", !certDetails.isBlank() ? uz.sergelitim.analytics.util.FuzzyMatcher.matchCategory(certDetails) : "-");
                rows.add(row);
                if (err == null) validCount++; else errorCount++;
            }
        }

        return ResponseEntity.ok(Map.of(
                "rows", rows,
                "validCount", validCount,
                "errorCount", errorCount
        ));
    }

    @PostMapping("/certificates/upload")
    public Map<String, Object> uploadCertFile(@RequestParam("file") MultipartFile file) throws IOException {
        if (file.isEmpty()) return Map.of("success", false, "error", "Fayl bo'sh");
        Path dir = Paths.get(uploadDir);
        if (!Files.exists(dir)) Files.createDirectories(dir);

        String ext = ".png";
        if (file.getOriginalFilename() != null && file.getOriginalFilename().contains(".")) {
            String rawExt = file.getOriginalFilename().substring(file.getOriginalFilename().lastIndexOf(".")).replaceAll("[^a-zA-Z0-9.]", "");
            if (rawExt.length() >= 2 && rawExt.length() <= 6) ext = rawExt;
        }
        String name = "cert_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 8) + ext;
        Path target = dir.resolve(name);
        try (FileOutputStream fos = new FileOutputStream(target.toFile())) {
            fos.write(file.getBytes());
        }
        QrScannerService.QrScanResult qr = qrScannerService.scanFile(target.toFile());
        return Map.of(
                "success", true,
                "fileUrl", "/uploads/" + name,
                "qrDetected", qr.detected(),
                "qrContent", qr.content()
        );
    }

    @PostMapping("/certificates/bulk")
    public ResponseEntity<?> saveBulkCertificates(@RequestBody Map<String, Object> body) {
        Long defaultClassId = (body.get("defaultClassId") != null && !String.valueOf(body.get("defaultClassId")).isBlank())
                ? Long.valueOf(body.get("defaultClassId").toString()) : null;
        String linesText = body.get("linesText") != null ? String.valueOf(body.get("linesText")) : "";
        @SuppressWarnings("unchecked")
        List<String> fileUrls = body.get("fileUrls") instanceof List<?> l
                ? l.stream().map(String::valueOf).toList() : Collections.emptyList();

        if (linesText.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Sertifikatlar ro'yxati bo'sh!"));
        }

        List<SchoolClass> allClasses = classService.getAllClasses();
        SchoolClass defaultClass = defaultClassId != null ? classService.getClassById(defaultClassId) : null;

        List<Certificate> saved = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        Map<Long, List<Student>> studentsByClass = new HashMap<>();

        // Support pasted key-value template blocks ("Sinf: ... O'quvchi: ... Sertifikat: ... Ball: ...")
        String normLower = linesText.toLowerCase(Locale.ROOT)
                .replace('‘', '\'').replace('’', '\'').replace('ʻ', '\'').replace('ʼ', '\'');
        if (normLower.matches("(?s).*(^|\n)\\s*(sinf|class|o'quvchi|oquvchi|student|sertifikat)\\s*:.*")) {
            List<Map<String, String>> blocks = TelegramBotService.parseKeyValueBlocks(linesText);
            SchoolClass lastClass = defaultClass;
            for (int bIdx = 0; bIdx < blocks.size(); bIdx++) {
                Map<String, String> blk = blocks.get(bIdx);
                String bClass = blk.get("sinf");
                String bStudent = blk.get("student");
                String bCert = blk.get("cert");
                String bScore = blk.get("score");
                String bIssuer = blk.get("issuer");

                SchoolClass rowClass = (bClass != null && !bClass.isBlank())
                        ? uz.sergelitim.analytics.util.FuzzyMatcher.matchClass(bClass, allClasses) : lastClass;
                if (rowClass != null) lastClass = rowClass;
                if (rowClass == null) { skipped.add((bIdx + 1) + "-blok — sinf tanlanmagan"); continue; }
                if (bStudent == null || !TelegramBotService.isValidStudentName(bStudent)) { skipped.add((bIdx + 1) + "-blok — o'quvchi F.I.SH. noto'g'ri"); continue; }
                if (bCert == null || bCert.isBlank()) { skipped.add((bIdx + 1) + "-blok — sertifikat nomi yo'q"); continue; }

                List<Student> clsStudents = studentsByClass.computeIfAbsent(
                        rowClass.getId(), cid -> new ArrayList<>(studentService.getStudentsByClassId(cid)));
                Student student = uz.sergelitim.analytics.util.FuzzyMatcher.matchStudent(bStudent, clsStudents);
                if (student == null) {
                    Student ns = new Student();
                    ns.setClassId(rowClass.getId());
                    ns.setFullName(uz.sergelitim.analytics.util.FuzzyMatcher.toUzbekLatinIfCyrillic(bStudent));
                    ns.setGender("ERKAK");
                    student = studentService.saveStudent(ns);
                    if (student != null) clsStudents.add(student);
                }
                String cat = uz.sergelitim.analytics.util.FuzzyMatcher.matchCategory(bCert);
                String sc = (bScore != null && !bScore.isBlank()) ? bScore : TelegramBotService.extractScore(bCert);
                String iss = (bIssuer != null && !bIssuer.isBlank()) ? bIssuer : TelegramBotService.inferIssuer(cat, bCert);
                String fUrl = saved.size() < fileUrls.size() ? fileUrls.get(saved.size()) : (!fileUrls.isEmpty() ? fileUrls.get(0) : "");

                Certificate c = new Certificate();
                c.setStudentId(student.getId());
                c.setCategory(cat);
                c.setTitle(bCert);
                c.setScore(sc);
                c.setIssuer(iss);
                c.setIssueDate(java.time.LocalDate.now().toString());
                c.setFileUrl(fUrl);
                c.setVerified(true);
                c.setStatus("TASDIQLANGAN");
                c.setSubmittedBy("Admin (Ommaviy)");
                if (fUrl != null && !fUrl.isBlank()) {
                    QrScannerService.QrScanResult qr = qrScannerService.scanFromUploadUrl(fUrl);
                    c.setQrDetected(qr.detected());
                    c.setQrContent(qr.content());
                }
                certificateService.saveCertificate(c);
                saved.add(c);
            }
            return ResponseEntity.ok(Map.of(
                    "success", !saved.isEmpty(),
                    "addedCount", saved.size(),
                    "skippedCount", skipped.size(),
                    "skipped", skipped
            ));
        }

        String[] rawLines = linesText.split("\r?\n");

        for (String raw : rawLines) {
            String trimmed = raw.trim();
            if (trimmed.isBlank()) continue;
            String line = trimmed.replaceFirst("^[0-9]+[.)\\-:]\\s*", "").replaceFirst("^[-*•]\\s*", "").trim();
            if (line.isBlank()) continue;

            String[] clsSplit = TelegramBotService.extractClassFromLine(line);
            SchoolClass rowClass = defaultClass;
            if (clsSplit[0] != null) {
                SchoolClass matched = uz.sergelitim.analytics.util.FuzzyMatcher.matchClass(clsSplit[0], allClasses);
                if (matched != null) {
                    rowClass = matched;
                    line = clsSplit[1];
                }
            }
            if (rowClass == null) {
                skipped.add(trimmed + " — sinf tanlanmagan");
                continue;
            }

            String[] parts = TelegramBotService.splitStudentAndCert(line);
            String studentName = parts[0].replaceAll("[,•]+", " ").replaceAll("\\s+", " ").trim();
            String certDetails = parts[1].trim();

            if (!TelegramBotService.isValidStudentName(studentName)) {
                skipped.add(trimmed + " — o'quvchi F.I.SH. noto'g'ri (kamida 2 so'z)");
                continue;
            }
            if (certDetails.isBlank()) {
                skipped.add(trimmed + " — sertifikat nomi aniqlanmadi");
                continue;
            }

            List<Student> clsStudents = studentsByClass.computeIfAbsent(
                    rowClass.getId(), cid -> new ArrayList<>(studentService.getStudentsByClassId(cid)));
            Student student = uz.sergelitim.analytics.util.FuzzyMatcher.matchStudent(studentName, clsStudents);
            if (student == null) {
                Student ns = new Student();
                ns.setClassId(rowClass.getId());
                ns.setFullName(uz.sergelitim.analytics.util.FuzzyMatcher.toUzbekLatinIfCyrillic(studentName));
                ns.setGender("ERKAK");
                student = studentService.saveStudent(ns);
                if (student != null) clsStudents.add(student);
            }

            String score = TelegramBotService.extractScore(certDetails);
            String cat = uz.sergelitim.analytics.util.FuzzyMatcher.matchCategory(certDetails);
            String issuer = TelegramBotService.inferIssuer(cat, certDetails);
            String fUrl = saved.size() < fileUrls.size() ? fileUrls.get(saved.size()) : (!fileUrls.isEmpty() ? fileUrls.get(0) : "");

            Certificate c = new Certificate();
            c.setStudentId(student.getId());
            c.setCategory(cat);
            c.setTitle(certDetails);
            c.setScore(score);
            c.setIssuer(issuer);
            c.setIssueDate(java.time.LocalDate.now().toString());
            c.setFileUrl(fUrl);
            c.setVerified(true);
            c.setStatus("TASDIQLANGAN");
            c.setSubmittedBy("Admin (Ommaviy)");
            if (fUrl != null && !fUrl.isBlank()) {
                QrScannerService.QrScanResult qr = qrScannerService.scanFromUploadUrl(fUrl);
                c.setQrDetected(qr.detected());
                c.setQrContent(qr.content());
            }
            certificateService.saveCertificate(c);
            saved.add(c);
        }

        return ResponseEntity.ok(Map.of(
                "success", !saved.isEmpty(),
                "addedCount", saved.size(),
                "skippedCount", skipped.size(),
                "skipped", skipped
        ));
    }

    // ================= BSB / CHSB =================
    @GetMapping("/bsb")
    public List<BsbChsb> getBsb(@RequestParam(required = false) Long studentId,
                                @RequestParam(required = false) String classCode) {
        if (studentId != null) return bsbChsbService.getByStudentId(studentId);
        if (classCode != null) return bsbChsbService.getByClassCode(classCode);
        return bsbChsbService.getAll();
    }

    @PostMapping("/bsb")
    public BsbChsb saveBsb(@RequestBody BsbChsb b) {
        return bsbChsbService.save(b);
    }

    @PostMapping("/bsb/bulk")
    public ResponseEntity<?> saveBsbBulk(@RequestBody Map<String, Object> body) {
        String subject = body.get("subject") != null ? String.valueOf(body.get("subject")).trim() : "";
        int quarter = body.get("quarter") != null ? Integer.parseInt(String.valueOf(body.get("quarter"))) : 1;
        String recordedDate = body.get("recordedDate") != null && !String.valueOf(body.get("recordedDate")).isBlank()
                ? String.valueOf(body.get("recordedDate")).trim() : java.time.LocalDate.now().toString();
        if (subject.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Fan tanlanmagan!"));
        }
        if (!(body.get("entries") instanceof List<?> entries) || entries.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Baholar ro'yxati bo'sh!"));
        }
        int savedCount = 0;
        for (Object obj : entries) {
            if (!(obj instanceof Map<?, ?> m)) continue;
            if (m.get("studentId") == null) continue;
            Long studentId = Long.valueOf(String.valueOf(m.get("studentId")));
            double chsb = m.get("chsbScore") != null && !String.valueOf(m.get("chsbScore")).isBlank()
                    ? Double.parseDouble(String.valueOf(m.get("chsbScore"))) : 0.0;
            double fin = m.get("finalScore") != null && !String.valueOf(m.get("finalScore")).isBlank()
                    ? Double.parseDouble(String.valueOf(m.get("finalScore"))) : 0.0;
            if (chsb <= 0 && fin <= 0) continue;
            bsbChsbService.upsertByStudentSubjectQuarter(studentId, subject, quarter, chsb, fin, recordedDate);
            savedCount++;
        }
        return ResponseEntity.ok(Map.of("success", savedCount > 0, "savedCount", savedCount));
    }

    @DeleteMapping("/bsb/{id}")
    public Map<String, Boolean> deleteBsb(@PathVariable Long id) {
        return Map.of("success", bsbChsbService.delete(id));
    }

    // ================= EVENTS =================
    @GetMapping("/events")
    public List<SchoolEvent> getEvents() {
        return eventService.getAllEvents();
    }

    @GetMapping("/events/{id}")
    public SchoolEvent getEvent(@PathVariable Long id) {
        return eventService.getEventById(id);
    }

    @PostMapping("/events")
    public SchoolEvent saveEvent(@RequestBody SchoolEvent ev) {
        return eventService.saveEvent(ev);
    }

    @DeleteMapping("/events/{id}")
    public Map<String, Boolean> deleteEvent(@PathVariable Long id) {
        return Map.of("success", eventService.deleteEvent(id));
    }

    @GetMapping("/events/{id}/participants")
    public List<EventParticipant> getEventParticipants(@PathVariable Long id) {
        return eventService.getParticipants(id);
    }

    @PostMapping("/events/{id}/participants")
    public EventParticipant saveParticipant(@PathVariable Long id, @RequestBody EventParticipant ep) {
        ep.setEventId(id);
        return eventService.saveParticipant(ep);
    }

    @DeleteMapping("/events/participants/{id}")
    public Map<String, Boolean> deleteParticipant(@PathVariable Long id) {
        return Map.of("success", eventService.deleteParticipant(id));
    }

    // ================= ANALYTICS & TOPS =================
    @GetMapping("/analytics/summary")
    public Map<String, Object> getSummary() {
        List<Student> students = studentService.getAllStudents();
        List<SchoolClass> classes = classService.getAllClasses();
        List<Certificate> certs = certificateService.getAllCertificates();
        List<SchoolEvent> events = eventService.getAllEvents();

        int totalStudents = students.size();
        int totalClasses = classes.size();
        int totalCerts = (int) certs.stream().filter(Certificate::isVerified).count();
        int pendingCerts = (int) certs.stream().filter(c -> "KUTILMOQDA".equalsIgnoreCase(c.getStatus())).count();
        int rejectedCerts = (int) certs.stream().filter(c -> "RAD_ETILGAN".equalsIgnoreCase(c.getStatus())).count();
        double avgFinal = students.stream().mapToDouble(Student::getAvgFinal).filter(v -> v > 0).average().orElse(0.0);
        double avgChsb = students.stream().mapToDouble(Student::getAvgChsb).filter(v -> v > 0).average().orElse(0.0);

        Map<String, Object> res = new HashMap<>();
        res.put("totalStudents", totalStudents);
        res.put("totalClasses", totalClasses);
        res.put("totalCertificates", totalCerts);
        res.put("pendingCertificates", pendingCerts);
        res.put("rejectedCertificates", rejectedCerts);
        res.put("totalEvents", events.size());
        res.put("avgFinal", Math.round(avgFinal * 10.0) / 10.0);
        res.put("avgChsb", Math.round(avgChsb * 10.0) / 10.0);
        res.put("avgBsb", Math.round(avgFinal * 10.0) / 10.0);
        res.put("categoryStats", certificateService.getCategoryStats());
        return res;
    }

    @GetMapping("/analytics/top-students")
    public List<Student> getTopStudents(@RequestParam(defaultValue = "15") int limit) {
        return studentService.getTopStudentsByCerts(limit);
    }

    @GetMapping("/analytics/top-classes")
    public List<Map<String, Object>> getTopClasses() {
        List<SchoolClass> classes = classService.getAllClasses();
        List<Student> students = studentService.getAllStudents();

        List<Map<String, Object>> result = new ArrayList<>();
        for (SchoolClass sc : classes) {
            List<Student> classStudents = students.stream()
                    .filter(s -> Objects.equals(s.getClassId(), sc.getId()))
                    .toList();

            int certCount = classStudents.stream().mapToInt(Student::getCertCount).sum();
            double avgFinal = classStudents.stream().mapToDouble(Student::getAvgFinal).filter(v -> v > 0).average().orElse(0.0);
            double avgChsb = classStudents.stream().mapToDouble(Student::getAvgChsb).filter(v -> v > 0).average().orElse(0.0);
            int volHours = classStudents.stream().mapToInt(Student::getVolunteerHours).sum();

            Map<String, Object> row = new HashMap<>();
            row.put("id", sc.getId());
            row.put("code", sc.getCode());
            row.put("legacyCode", sc.getLegacyCode());
            row.put("grade", sc.getGrade());
            row.put("streamType", sc.getStreamType());
            row.put("studentCount", classStudents.size());
            row.put("certCount", certCount);
            row.put("avgFinal", Math.round(avgFinal * 10.0) / 10.0);
            row.put("avgBsb", Math.round(avgFinal * 10.0) / 10.0);
            row.put("avgChsb", Math.round(avgChsb * 10.0) / 10.0);
            row.put("volunteerHours", volHours);
            row.put("starastaContact", sc.getStarastaContact());
            result.add(row);
        }

        // Sort by certCount desc, then avgFinal desc
        result.sort((a, b) -> {
            int c1 = (int) b.get("certCount") - (int) a.get("certCount");
            if (c1 != 0) return c1;
            return Double.compare((double) b.get("avgFinal"), (double) a.get("avgFinal"));
        });

        return result;
    }

    @GetMapping("/analytics/grade-stats")
    public Map<Integer, Map<String, Object>> getGradeStats() {
        List<Student> students = studentService.getAllStudents();
        Map<Integer, Map<String, Object>> map = new LinkedHashMap<>();

        for (int g = 5; g <= 11; g++) {
            final int grade = g;
            List<Student> list = students.stream()
                    .filter(s -> {
                        String code = s.getClassCode();
                        return code != null && code.startsWith(grade + "-");
                    })
                    .toList();

            Map<String, Object> st = new HashMap<>();
            st.put("studentCount", list.size());
            st.put("certCount", list.stream().mapToInt(Student::getCertCount).sum());
            st.put("avgBsb", Math.round(list.stream().mapToDouble(Student::getAvgFinal).filter(v -> v > 0).average().orElse(0.0) * 10.0) / 10.0);
            st.put("avgChsb", Math.round(list.stream().mapToDouble(Student::getAvgChsb).filter(v -> v > 0).average().orElse(0.0) * 10.0) / 10.0);
            map.put(g, st);
        }
        return map;
    }

    // ================= REPORTS DOWNLOAD & 50 REPORTS CATALOG =================
    @GetMapping("/reports/catalog")
    public List<Map<String, Object>> getReportCatalog() {
        return reportCatalogService.getAllReports();
    }

    @GetMapping("/reports/preview/{code}")
    public Map<String, Object> getReportPreview(@PathVariable String code) {
        return reportCatalogService.getReportPreview(code);
    }

    @PostMapping("/reports/download")
    public ResponseEntity<byte[]> downloadReport(@RequestBody ReportRequest req) {
        try {
            if (req.getReportCode() != null && !req.getReportCode().isBlank()) {
                Map<String, Object> repMeta = reportCatalogService.getReportByCode(req.getReportCode());
                if (repMeta != null) {
                    if (req.getReportTitle() == null || req.getReportTitle().isBlank()) {
                        req.setReportTitle((String) repMeta.get("title"));
                    }
                    if (req.getScope() == null || req.getScope().isBlank()) {
                        req.setScope((String) repMeta.getOrDefault("targetScope", "school"));
                    }
                }
                if (!req.isIncStudentList() && !req.isIncCertificates() && !req.isIncBsb() && !req.isIncEvents()) {
                    String cat = repMeta != null ? (String) repMeta.getOrDefault("category", "") : "";
                    if ("CHSB".equalsIgnoreCase(cat)) {
                        req.setIncBsb(true);
                        req.setIncChsb(true);
                    } else if ("SERTIFIKAT".equalsIgnoreCase(cat) || (req.getReportCode() != null && req.getReportCode().startsWith("CERT"))) {
                        req.setIncCertificates(true);
                    } else if ("TADBIR".equalsIgnoreCase(cat) || "SPORT".equalsIgnoreCase(cat) || "ZAKOVAT".equalsIgnoreCase(cat)) {
                        req.setIncEvents(true);
                    } else if ("VAZIRLIK".equalsIgnoreCase(cat)) {
                        // Cabinet specialized report handled by code prefix CAB/VAZ
                    } else {
                        req.setIncStudentList(true);
                    }
                }
                req.setIncOfficialHeader(true);
                req.setIncStarastaInfo(true);
            } else if (!req.isIncStudentList() && !req.isIncCertificates() && !req.isIncBsb() && !req.isIncEvents()) {
                req.setIncStudentList(true);
                req.setIncCertificates(true);
                req.setIncBsb(true);
                req.setIncChsb(true);
                req.setIncEvents(true);
                req.setIncOfficialHeader(true);
                req.setIncStarastaInfo(true);
            }

            byte[] fileBytes = reportExportService.generateReport(req);
            String fmt = req.getFormat() != null ? req.getFormat().toLowerCase().trim() : "xlsx";

            String codePart = (req.getReportCode() != null && !req.getReportCode().isBlank()) ? req.getReportCode() + "_" : "";
            String cleanTitle = req.getReportTitle() != null ? req.getReportTitle().replaceAll("[^a-zA-Z0-9_\\u0400-\\u04FF]", "_") : "hisobot";
            if (cleanTitle.length() > 35) cleanTitle = cleanTitle.substring(0, 35);
            String filename = codePart + cleanTitle + "." + fmt;
            MediaType mediaType = switch (fmt) {
                case "xlsx", "excel" -> MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
                case "docx", "word" -> MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
                case "pdf" -> MediaType.APPLICATION_PDF;
                case "csv" -> MediaType.parseMediaType("text/csv; charset=UTF-8");
                case "json" -> MediaType.APPLICATION_JSON;
                default -> MediaType.APPLICATION_OCTET_STREAM;
            };

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                    .contentType(mediaType)
                    .body(fileBytes);
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseEntity.internalServerError().build();
        }
    }

    // ================= CABINET & MINISTRIES =================
    @GetMapping("/council/cabinet")
    public List<Map<String, Object>> getCabinet() {
        List<SystemUser> users = roleService.getAllUsers();
        List<Map<String, Object>> cabinet = new ArrayList<>();

        Map<String, String[]> ministryMeta = Map.of(
            "PREZIDENT", new String[]{"Maktab Parlamenti va Kengashi", "Maktab rivojlanish strategiyasi, umumiy hisobotlarni tasdiqlash va Prezident farmoyishlari"},
            "BOSH_VAZIR", new String[]{"Vazirlar Mahkamasi", "Vazirliklararo muvofiqlashtirish, hukumat majlislari va vazirlar faolligi KPI reytingi"},
            "VAZIR_TALIM", new String[]{"Ta'lim va Ilm-fan vazirligi", "CHSB baholari tahlili, akademik o'zlashtirish, fan to'garaklari va olimpiada nazorati"},
            "VAZIR_IT", new String[]{"Raqamli Texnologiyalar va IT vazirligi", "Maktab tahliliy portali, IT sertifikatlari, Telegram bot, kiberxavfsizlik va axborot tizimi"},
            "VAZIR_SPORT", new String[]{"Sport vazirligi", "Maktab sport ligalari, spartakiadalar, jismoniy tayyorgarlik va salomatlik normativlari"},
            "VAZIR_EKOLOGIYA", new String[]{"Ekologiya vazirligi", "'Yashil Maktab' loyihalari, obodonlashtirish, eko-reydlar, chiqindilarni saralash va ijtimoiy volontyorlik"},
            "VAZIR_ICHKI_TASHQI", new String[]{"Ichki va Tashqi Ishlar vazirligi", "Maktab ichki intizomi, davomat nazorati, formalar va tashqi delegatsiyalar protokoli"},
            "VAZIR_QIZLAR", new String[]{"Qizlar Masalalari vazirligi", "'Lobar qizlar' klubi, liderlik dasturlari, hunarmandchilik va iqtidorli qizlar monitoringi"},
            "MASLAXATCHI_STRATEGIYA", new String[]{"Strategik Rivojlanish va Maslahat kengashi", "Maktab rivojlanish strategiyasi, reyting prognozlari, SWOT-tahlil va tahliliy tavsiyalar"},
            "VAZIR_INNOVATSIYA", new String[]{"Fan va Innovatsiyalar vazirligi", "STEM loyihalari, robototexnika, ixtirolar va ilmiy startaplar boshqaruvi"}
        );

        for (SystemUser u : users) {
            if (u.getRoleName() != null && ministryMeta.containsKey(u.getRoleName())) {
                String[] meta = ministryMeta.get(u.getRoleName());
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", u.getId());
                item.put("username", u.getUsername());
                item.put("fullName", u.getFullName());
                item.put("roleId", u.getRoleId());
                item.put("roleName", u.getRoleName());
                item.put("roleDisplayName", u.getRoleDisplayName());
                item.put("ministryTitle", meta[0]);
                item.put("responsibilities", meta[1]);
                item.put("classCode", u.getClassCode());
                item.put("phone", u.getPhone() != null ? u.getPhone() : "-");
                item.put("telegramContact", u.getTelegramContact() != null ? u.getTelegramContact() : "-");
                item.put("active", u.isActive());
                cabinet.add(item);
            }
        }
        return cabinet;
    }

    // ================= ROLES & PERMISSIONS (RBAC) =================
    @GetMapping("/roles")
    public List<UserRole> getRoles() {
        return roleService.getAllRoles();
    }

    @GetMapping("/roles/{id}")
    public ResponseEntity<UserRole> getRole(@PathVariable Long id) {
        UserRole r = roleService.getRoleById(id);
        return r != null ? ResponseEntity.ok(r) : ResponseEntity.notFound().build();
    }

    @PutMapping("/roles/{id}")
    public ResponseEntity<UserRole> updateRolePermissions(@PathVariable Long id, @RequestBody UserRole role) {
        boolean updated = roleService.updateRolePermissions(id, role);
        if (updated) {
            return ResponseEntity.ok(roleService.getRoleById(id));
        }
        return ResponseEntity.badRequest().build();
    }

    @GetMapping("/roles/current")
    public UserRole getCurrentActiveRole() {
        return roleService.getCurrentActiveRole();
    }

    @PostMapping("/roles/current/{id}")
    public UserRole setCurrentActiveRole(@PathVariable Long id) {
        roleService.setCurrentActiveRoleId(id);
        return roleService.getCurrentActiveRole();
    }

    @GetMapping("/roles/users")
    public List<SystemUser> getSystemUsers() {
        return roleService.getAllUsers();
    }

    @PostMapping("/roles/users")
    public SystemUser saveSystemUser(@RequestBody SystemUser user) {
        return roleService.saveUser(user);
    }

    @DeleteMapping("/roles/users/{id}")
    public ResponseEntity<Void> deleteSystemUser(@PathVariable Long id) {
        boolean ok = roleService.deleteUser(id);
        return ok ? ResponseEntity.ok().build() : ResponseEntity.notFound().build();
    }

    // ================= ZAKOVAT TEAMS =================
    @GetMapping("/zakovat/teams")
    public List<ZakovatTeam> getZakovatTeams() {
        return zakovatService.getAllTeams();
    }

    @PostMapping("/zakovat/teams")
    public ZakovatTeam saveZakovatTeam(@RequestBody ZakovatTeam team) {
        return zakovatService.saveTeam(team);
    }

    @DeleteMapping("/zakovat/teams/{id}")
    public ResponseEntity<Void> deleteZakovatTeam(@PathVariable Long id) {
        zakovatService.deleteTeam(id);
        return ResponseEntity.noContent().build();
    }

    // ================= CABINET MEMBER CREATE / UPDATE / DELETE =================
    @PostMapping("/council/cabinet/member")
    public ResponseEntity<?> updateCabinetMember(@RequestBody Map<String, Object> body) {
        Long id = (body.get("id") != null && !String.valueOf(body.get("id")).isBlank())
                ? Long.valueOf(body.get("id").toString()) : null;

        String fullName = body.get("fullName") != null ? String.valueOf(body.get("fullName")).trim() : "";
        if (fullName.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "F.I.SH. kiritilishi shart!"));
        }

        Long requestedRoleId = null;
        if (body.get("roleId") != null && !String.valueOf(body.get("roleId")).isBlank()) {
            try { requestedRoleId = Long.valueOf(body.get("roleId").toString()); } catch (NumberFormatException ignored) {}
        }

        SystemUser user;
        if (id == null) {
            user = new SystemUser();
            String baseUser = fullName.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
            if (baseUser.isBlank()) baseUser = "vazir";
            String candidate = baseUser;
            int suffix = 1;
            while (roleService.getUserByUsername(candidate) != null) {
                candidate = baseUser + "_" + (suffix++);
            }
            user.setUsername(candidate);
            if (requestedRoleId != null) {
                user.setRoleId(requestedRoleId);
            } else {
                UserRole defRole = roleService.getRoleByName("VAZIR_TALIM");
                user.setRoleId(defRole != null ? defRole.getId() : 1L);
            }
            user.setActive(true);
        } else {
            user = roleService.getUserById(id);
            if (user == null) {
                return ResponseEntity.notFound().build();
            }
            if (requestedRoleId != null) {
                user.setRoleId(requestedRoleId);
            }
        }

        user.setFullName(fullName);
        if (body.containsKey("phone")) user.setPhone(body.get("phone") != null ? String.valueOf(body.get("phone")).trim() : "");
        if (body.containsKey("telegramContact")) user.setTelegramContact(body.get("telegramContact") != null ? String.valueOf(body.get("telegramContact")).trim() : "");
        if (body.containsKey("classCode")) user.setClassCode(body.get("classCode") != null ? String.valueOf(body.get("classCode")).trim() : "");
        if (body.containsKey("active")) user.setActive(Boolean.parseBoolean(String.valueOf(body.get("active"))));
        SystemUser saved = roleService.saveUser(user);
        return ResponseEntity.ok(Map.of("success", true, "user", saved));
    }

    @DeleteMapping("/council/cabinet/member/{id}")
    public ResponseEntity<?> deleteCabinetMember(@PathVariable Long id) {
        if (id == 1L) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bosh analitik akkountini o'chirib bo'lmaydi!"));
        }
        boolean ok = roleService.deleteUser(id);
        return ok ? ResponseEntity.ok(Map.of("success", true)) : ResponseEntity.notFound().build();
    }
}
