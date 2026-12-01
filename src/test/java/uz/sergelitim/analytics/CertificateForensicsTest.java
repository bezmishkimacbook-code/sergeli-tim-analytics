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
import uz.sergelitim.analytics.model.SchoolClass;
import uz.sergelitim.analytics.model.Student;
import uz.sergelitim.analytics.service.CertificateForensicsService;
import uz.sergelitim.analytics.service.CertificateService;
import uz.sergelitim.analytics.service.ClassService;
import uz.sergelitim.analytics.service.StudentService;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class CertificateForensicsTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("app.db.path", () -> tempDir.resolve("forensics_test.db").toString());
        r.add("app.upload.dir", () -> tempDir.resolve("uploads").toString());
        r.add("telegram.bot.token", () -> "");
    }

    @Autowired CertificateForensicsService forensicsService;
    @Autowired CertificateService certificateService;
    @Autowired ClassService classService;
    @Autowired StudentService studentService;

    private File createCertImage(String filename, String qrText, String editorTag, boolean injectTamperedPatch) throws Exception {
        BufferedImage img = new BufferedImage(800, 1100, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(250, 247, 240));
        g.fillRect(0, 0, 800, 1100);
        g.setColor(new Color(25, 45, 90));
        g.setStroke(new BasicStroke(6));
        g.drawRect(30, 30, 740, 1040);
        g.setFont(new Font("SansSerif", Font.BOLD, 34));
        g.drawString("OFFICIAL CERTIFICATE B2", 165, 220);

        if (qrText != null && !qrText.isBlank()) {
            BitMatrix bm = new QRCodeWriter().encode(qrText, BarcodeFormat.QR_CODE, 150, 150);
            for (int x = 0; x < 150; x++) {
                for (int y = 0; y < 150; y++) {
                    img.setRGB(325 + x, 850 + y, bm.get(x, y) ? 0x000000 : 0xFFFFFF);
                }
            }
        }
        g.dispose();

        // Save first as JPEG quality 70 to simulate authentic camera/scan compression
        File dir = tempDir.resolve("uploads").toFile();
        dir.mkdirs();
        File target = new File(dir, filename);

        if (injectTamperedPatch) {
            // Re-save base at low JPEG, then paint sharp high-contrast fake text patch on top
            ByteArrayOutputStream baseOut = new ByteArrayOutputStream();
            ImageIO.write(img, "jpg", baseOut);
            BufferedImage reloaded = ImageIO.read(new java.io.ByteArrayInputStream(baseOut.toByteArray()));
            Graphics2D gt = reloaded.createGraphics();
            gt.setColor(Color.WHITE);
            gt.fillRect(150, 350, 480, 120);
            gt.setColor(Color.BLACK);
            gt.setFont(new Font("SansSerif", Font.BOLD, 42));
            gt.drawString("FAKE SCORE C2 99", 170, 425);
            gt.dispose();
            ImageIO.write(reloaded, "png", target);
        } else {
            ImageIO.write(img, "png", target);
        }

        if (editorTag != null) {
            // Append simulated editor metadata comment bytes safely inside PNG trailing chunk or comment
            try (FileOutputStream fos = new FileOutputStream(target, true)) {
                fos.write(("\nSoftware: " + editorTag + "\n").getBytes(StandardCharsets.UTF_8));
            }
        }
        return target;
    }

    @Test
    void detectsOfficialWhitelistedQrDomainVsUntrustedDomain() {
        var official = forensicsService.classifyQrDomain("https://sertifikat.uzbmb.uz/verify/CEFR-2026-11");
        var officialMyGov = forensicsService.classifyQrDomain("https://my.gov.uz/uz/certificate/999");
        var officialIelts = forensicsService.classifyQrDomain("https://ielts.britishcouncil.org/verify/77");
        var suspicious = forensicsService.classifyQrDomain("https://fake-cefr-maker.xyz/cert/123");
        var shortener = forensicsService.classifyQrDomain("https://bit.ly/fake-cert");

        assertThat(official.status()).isEqualTo("OFFICIAL");
        assertThat(officialMyGov.status()).isEqualTo("OFFICIAL");
        assertThat(officialIelts.status()).isEqualTo("OFFICIAL");
        assertThat(suspicious.status()).isEqualTo("UNTRUSTED");
        assertThat(shortener.status()).isEqualTo("SUSPICIOUS");
    }

    @Test
    void detectsPhotoshopMetadataAndMissingQrAsHighForgeryRisk() throws Exception {
        File fake = createCertImage("photoshopped_fake.png", null, "Adobe Photoshop 2025", true);

        Certificate cert = new Certificate();
        cert.setTitle("CEFR B2");
        cert.setCategory("CEFR");
        cert.setScore("B2");
        cert.setFileUrl("/uploads/" + fake.getName());

        var report = forensicsService.analyzeCertificate(cert, List.of(), false);

        assertThat(report.editorDetected()).isTrue();
        assertThat(report.editorName()).containsIgnoringCase("Photoshop");
        assertThat(report.qrDetected()).isFalse();
        assertThat(report.trustScore()).isLessThan(45);
        assertThat(report.verdict()).isEqualTo("SOXTA_XAVFI");
        assertThat(report.summaryUz()).isNotBlank();
    }

    @Test
    void detectsExactSha256AndPerceptualVisualDuplicates() throws Exception {
        File orig = createCertImage("orig_cert.png", "https://my.gov.uz/uz/cert/1001", null, false);
        File copy = createCertImage("copy_cert.png", "https://my.gov.uz/uz/cert/1001", null, false);

        List<SchoolClass> classes = classService.getAllClasses();
        Student s1 = new Student();
        s1.setClassId(classes.get(0).getId());
        s1.setFullName("Ali Valiyev");
        s1.setGender("ERKAK");
        s1 = studentService.saveStudent(s1);

        Certificate c1 = new Certificate();
        c1.setStudentId(s1.getId());
        c1.setCategory("CEFR");
        c1.setTitle("CEFR B2");
        c1.setScore("B2");
        c1.setFileUrl("/uploads/" + orig.getName());
        var rep1 = forensicsService.analyzeCertificate(c1, List.of(), false);
        forensicsService.applyReportToCertificate(c1, rep1);
        c1 = certificateService.saveCertificate(c1);

        assertThat(c1.getFileSha256()).hasSize(64);
        assertThat(c1.getImagePhash()).hasSize(16);
        assertThat(rep1.trustScore()).isGreaterThanOrEqualTo(75);
        assertThat(rep1.verdict()).isEqualTo("ISHONCHLI");

        // Now upload identical file as a second certificate -> MUST catch duplicate!
        Certificate c2 = new Certificate();
        c2.setStudentId(s1.getId());
        c2.setCategory("CEFR");
        c2.setTitle("CEFR B2 Duplicate");
        c2.setScore("B2");
        c2.setFileUrl("/uploads/" + copy.getName());

        var rep2 = forensicsService.analyzeCertificate(c2, certificateService.getAllCertificates(), false);
        assertThat(rep2.duplicateDetected()).isTrue();
        assertThat(rep2.duplicateOfCertId()).isEqualTo(c1.getId());
        assertThat(rep2.trustScore()).isLessThan(rep1.trustScore());

        certificateService.deleteCertificate(c1.getId());
        studentService.deleteStudent(s1.getId());
    }

    @Test
    void generatesValidElaHeatmapPngBytes() throws Exception {
        File img = createCertImage("ela_sample.png", "https://sertifikat.uzbmb.uz/v/1", null, true);
        byte[] png = forensicsService.generateElaHeatmapPng("/uploads/" + img.getName());

        assertThat(png).isNotNull();
        assertThat(png.length).isGreaterThan(1000);
        // PNG magic header: 89 50 4E 47
        assertThat(png[0]).isEqualTo((byte) 0x89);
        assertThat(png[1]).isEqualTo((byte) 0x50);
        assertThat(png[2]).isEqualTo((byte) 0x4E);
        assertThat(png[3]).isEqualTo((byte) 0x47);
    }
}
