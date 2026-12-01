package uz.sergelitim.analytics;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import uz.sergelitim.analytics.model.Certificate;
import uz.sergelitim.analytics.model.ReportRequest;
import uz.sergelitim.analytics.model.SchoolClass;
import uz.sergelitim.analytics.model.Student;
import uz.sergelitim.analytics.service.CertificateForensicsService;
import uz.sergelitim.analytics.service.CertificateService;
import uz.sergelitim.analytics.service.ClassService;
import uz.sergelitim.analytics.service.ReportExportService;
import uz.sergelitim.analytics.service.StudentService;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class CertificateForensicsTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("app.db.path", () -> tempDir.resolve("forensics_v22_test.db").toString());
        r.add("app.upload.dir", () -> tempDir.resolve("uploads").toString());
        r.add("telegram.bot.token", () -> "");
    }

    @Autowired CertificateForensicsService forensicsService;
    @Autowired CertificateService certificateService;
    @Autowired ClassService classService;
    @Autowired StudentService studentService;
    @Autowired ReportExportService reportExportService;

    private File createTexturedCertImage(String filename, String qrText, String editorTag, boolean addWhiteoutSmudge) throws Exception {
        // Realistic off-white paper with subtle natural camera/scan grain (like real CEFR certificate)
        BufferedImage img = new BufferedImage(800, 1100, BufferedImage.TYPE_INT_RGB);
        Random rnd = new Random(42);
        for (int y = 0; y < 1100; y++) {
            for (int x = 0; x < 800; x++) {
                int n = rnd.nextInt(9) - 4;
                int r = Math.min(255, Math.max(0, 244 + n));
                int g = Math.min(255, Math.max(0, 239 + n));
                int b = Math.min(255, Math.max(0, 228 + n));
                img.setRGB(x, y, (r << 16) | (g << 8) | b);
            }
        }
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(25, 45, 90));
        g.setStroke(new BasicStroke(6));
        g.drawRect(30, 30, 740, 1040);
        g.setFont(new Font("SansSerif", Font.BOLD, 34));
        g.drawString("SERTIFIKAT CEFR B2", 185, 220);
        g.setFont(new Font("SansSerif", Font.PLAIN, 24));
        g.drawString("ALI VALIYEV", 280, 360);

        if (addWhiteoutSmudge) {
            // Simulate amateur white-brush smudge over personal data (pure flat #FFFFFF rectangle!)
            g.setColor(Color.WHITE);
            g.fillRect(220, 310, 340, 110);
            g.fillRect(460, 460, 200, 90);
        }

        if (qrText != null && !qrText.isBlank()) {
            BitMatrix bm = new QRCodeWriter().encode(qrText, BarcodeFormat.QR_CODE, 150, 150);
            for (int x = 0; x < 150; x++) {
                for (int y = 0; y < 150; y++) {
                    img.setRGB(325 + x, 850 + y, bm.get(x, y) ? 0x000000 : 0xFFFFFF);
                }
            }
        }
        g.dispose();

        File dir = tempDir.resolve("uploads").toFile();
        dir.mkdirs();
        File target = new File(dir, filename);
        ImageIO.write(img, "png", target);

        if (editorTag != null) {
            try (FileOutputStream fos = new FileOutputStream(target, true)) {
                fos.write(("\nSoftware: " + editorTag + "\n").getBytes(StandardCharsets.UTF_8));
            }
        }
        return target;
    }

    @Test
    void detectsOfficialWhitelistedQrDomainVsUntrustedAndShortener() {
        assertThat(forensicsService.classifyQrDomain("https://sertifikat.uzbmb.uz/verify/CEFR-2026-11").status()).isEqualTo("OFFICIAL");
        assertThat(forensicsService.classifyQrDomain("https://my.gov.uz/uz/certificate/999").status()).isEqualTo("OFFICIAL");
        assertThat(forensicsService.classifyQrDomain("https://ielts.britishcouncil.org/verify/77").status()).isEqualTo("OFFICIAL");
        assertThat(forensicsService.classifyQrDomain("https://fake-cefr-maker.xyz/cert/123").status()).isEqualTo("UNTRUSTED");
        assertThat(forensicsService.classifyQrDomain("https://bit.ly/fake-cert").status()).isEqualTo("SUSPICIOUS");
    }

    @Test
    void zeroTrustHardCapsMissingQrOnCefrAsSoxtaXavfi() throws Exception {
        File noQr = createTexturedCertImage("cefr_no_qr.png", null, null, false);
        Certificate cert = new Certificate();
        cert.setCategory("CEFR");
        cert.setTitle("CEFR B2");
        cert.setScore("B2");
        cert.setStudentName("Ali Valiyev");
        cert.setFileUrl("/uploads/" + noQr.getName());

        var rep = forensicsService.analyzeCertificate(cert, List.of(), false);
        assertThat(rep.qrDetected()).isFalse();
        assertThat(rep.trustScore()).isLessThanOrEqualTo(35);
        assertThat(rep.verdict()).isEqualTo("SOXTA_XAVFI");
    }

    @Test
    void detectsWhiteoutSmudgeBrushEvenWithoutEditorMetadataAndGeneratesTamperMask() throws Exception {
        // Simulates Telegram re-upload (NO Photoshop metadata!), real QR present, but white brush smudged over fields!
        File smudged = createTexturedCertImage("smudged_telegram.png", "https://my.gov.uz/uz/cert/7777", null, true);
        Certificate cert = new Certificate();
        cert.setCategory("CEFR");
        cert.setTitle("CEFR B2");
        cert.setScore("B2");
        cert.setStudentName("Ali Valiyev");
        cert.setFileUrl("/uploads/" + smudged.getName());

        var rep = forensicsService.analyzeCertificate(cert, List.of(), false);
        assertThat(rep.whiteoutDetected()).isTrue();
        assertThat(rep.trustScore()).isLessThanOrEqualTo(30);
        assertThat(rep.verdict()).isEqualTo("SOXTA_XAVFI");

        byte[] maskPng = forensicsService.generateTamperMaskPng("/uploads/" + smudged.getName());
        assertThat(maskPng).isNotNull();
        assertThat(maskPng.length).isGreaterThan(1000);
        assertThat(maskPng[0]).isEqualTo((byte) 0x89);
        assertThat(maskPng[1]).isEqualTo((byte) 0x50);
    }

    @Test
    void detectsQrReplayAttackAcrossDifferentCertificates() throws Exception {
        String sharedQr = "https://sertifikat.uzbmb.uz/verify/UNIQUE-991122";
        File f1 = createTexturedCertImage("qr_owner1.png", sharedQr, null, false);
        File f2 = createTexturedCertImage("qr_replay2.png", sharedQr, null, true); // different file hash, SAME QR!

        List<SchoolClass> classes = classService.getAllClasses();
        Student s1 = new Student();
        s1.setClassId(classes.get(0).getId());
        s1.setFullName("Ali Valiyev");
        s1.setGender("ERKAK");
        s1 = studentService.saveStudent(s1);

        Certificate c1 = new Certificate();
        c1.setStudentId(s1.getId());
        c1.setStudentName("Ali Valiyev");
        c1.setCategory("CEFR");
        c1.setTitle("CEFR B2");
        c1.setScore("B2");
        c1.setFileUrl("/uploads/" + f1.getName());
        var rep1 = forensicsService.analyzeCertificate(c1, List.of(), false);
        forensicsService.applyReportToCertificate(c1, rep1);
        c1 = certificateService.saveCertificate(c1);

        Certificate c2 = new Certificate();
        c2.setStudentId(s1.getId());
        c2.setStudentName("Jasur Karimov");
        c2.setCategory("CEFR");
        c2.setTitle("CEFR B2 Forged");
        c2.setScore("B2");
        c2.setFileUrl("/uploads/" + f2.getName());

        var rep2 = forensicsService.analyzeCertificate(c2, certificateService.getAllCertificates(), false);
        assertThat(rep2.qrReplayDetected()).isTrue();
        assertThat(rep2.trustScore()).isLessThanOrEqualTo(10);
        assertThat(rep2.verdict()).isEqualTo("SOXTA_XAVFI");

        certificateService.deleteCertificate(c1.getId());
        studentService.deleteStudent(s1.getId());
    }

    @Test
    void detectsOcrScoreContradictionWhenClaimedB2ButCertSaysA2() {
        Certificate claimed = new Certificate();
        claimed.setCategory("CEFR");
        claimed.setTitle("CEFR B2");
        claimed.setScore("B2");
        claimed.setStudentName("Zafarjon Zokirov");

        String ocrTextFromImage = "O'ZBEKISTON RESPUBLIKASI SERTIFIKAT CERTIFICATE\n"
                + "Familiyasi: ZOKIROV\nIsmi: ZAFARJON\nDaraja / Level: A2\nUmumiy ball: 55";

        var match = forensicsService.crossCheckTextAgainstClaim(ocrTextFromImage, claimed);
        assertThat(match.nameMatched()).isTrue();
        assertThat(match.scoreContradicted()).isTrue();
        assertThat(match.detectedScoreInText()).isEqualTo("A2");
    }

    @Test
    void detectsSejdaAndPhotoshopMetadata() throws Exception {
        File fake = createTexturedCertImage("sejda_fake.png", "https://my.gov.uz/uz/c/1", "Sejda PDF Editor", false);
        Certificate cert = new Certificate();
        cert.setCategory("CEFR");
        cert.setTitle("CEFR B2");
        cert.setScore("B2");
        cert.setFileUrl("/uploads/" + fake.getName());

        var rep = forensicsService.analyzeCertificate(cert, List.of(), false);
        assertThat(rep.editorDetected()).isTrue();
        assertThat(rep.editorName()).containsIgnoringCase("Sejda");
        assertThat(rep.trustScore()).isLessThanOrEqualTo(25);
        assertThat(rep.verdict()).isEqualTo("SOXTA_XAVFI");
    }

    @Test
    void generatesValidElaHeatmapPngBytes() throws Exception {
        File img = createTexturedCertImage("ela_v22.png", "https://sertifikat.uzbmb.uz/v/1", null, true);
        byte[] png = forensicsService.generateElaHeatmapPng("/uploads/" + img.getName());
        assertThat(png).isNotNull();
        assertThat(png.length).isGreaterThan(1000);
        assertThat(png[0]).isEqualTo((byte) 0x89);
        assertThat(png[1]).isEqualTo((byte) 0x50);
    }

    @Test
    void rejectsNonCertificateDesktopScreenshotTextAndAcceptsRealCertificates() {
        assertThat(forensicsService.looksLikeCertificateDocument(
                "Ожидайте, выполняется настройка параметров Chrome Settings Window Tabs 14:22"))
                .isFalse();
        assertThat(forensicsService.looksLikeCertificateDocument(
                "Instagram Stories Messages Follow Like Comment Share"))
                .isFalse();
        assertThat(forensicsService.looksLikeCertificateDocument(
                "O'ZBEKISTON RESPUBLIKASI SERTIFIKAT CERTIFICATE CEFR B2"))
                .isTrue();
        assertThat(forensicsService.looksLikeCertificateDocument(
                "IELTS Academic Test Report Form Overall Band Score 7.5"))
                .isTrue();
        assertThat(forensicsService.looksLikeCertificateDocument(
                "DIPLOM 1-O'RIN MATEMATIKA OLIMPIADA"))
                .isTrue();
    }

    @Test
    void generatesCleanA4LandscapeWordAndPdfReports() throws Exception {
        ReportRequest req = new ReportRequest();
        req.setScope("catalog");
        req.setTargetId("ZAK-00");
        req.setReportTitle("Zakovat Ligalari");
        req.setIncEvents(true);
        req.setIncOfficialHeader(true);

        byte[] docx = reportExportService.generateWord(req);
        assertThat(docx).isNotNull();
        assertThat(docx.length).isGreaterThan(2000);
        // ZIP / DOCX magic bytes 'PK'
        assertThat(docx[0]).isEqualTo((byte) 'P');
        assertThat(docx[1]).isEqualTo((byte) 'K');

        byte[] pdf = reportExportService.generatePdf(req);
        assertThat(pdf).isNotNull();
        assertThat(pdf.length).isGreaterThan(1000);
        // PDF magic bytes '%PDF'
        assertThat(new String(pdf, 0, 4, StandardCharsets.US_ASCII)).isEqualTo("%PDF");
    }
}
