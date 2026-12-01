package uz.sergelitim.analytics;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import uz.sergelitim.analytics.model.Certificate;
import uz.sergelitim.analytics.model.SchoolClass;
import uz.sergelitim.analytics.model.Student;
import uz.sergelitim.analytics.service.*;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class AnalyticsPlatformTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void registerTempProps(DynamicPropertyRegistry registry) {
        registry.add("app.db.path", () -> tempDir.resolve("test_sergeli.db").toString());
        registry.add("app.upload.dir", () -> tempDir.resolve("uploads").toString());
        registry.add("telegram.bot.token", () -> "");
    }

    @Autowired MockMvc mockMvc;
    @Autowired QrScannerService qrScannerService;
    @Autowired ClassService classService;
    @Autowired StudentService studentService;
    @Autowired CertificateService certificateService;
    @Autowired ReportCatalogService reportCatalogService;

    @Test
    void healthEndpointReturnsSystemDiagnostics() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.version").value("2.0.0"))
                .andExpect(jsonPath("$.virtualThreads").value(true))
                .andExpect(jsonPath("$.dbOk").value(true));
    }

    @Test
    void malformedJsonReturnsRfc9457ProblemDetail() throws Exception {
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{broken-json"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.title").isNotEmpty());
    }

    @Test
    void qrScannerDetectsBottomCenterQrAndRejectsBlankCertificate() throws Exception {
        BufferedImage realImg = new BufferedImage(800, 1100, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = realImg.createGraphics();
        g.setColor(new Color(252, 248, 240));
        g.fillRect(0, 0, 800, 1100);
        String expectedUrl = "https://my.gov.uz/uz/certificate/verify/SERGELI-2026";
        BitMatrix bm = new QRCodeWriter().encode(expectedUrl, BarcodeFormat.QR_CODE, 150, 150);
        for (int x = 0; x < 150; x++) {
            for (int y = 0; y < 150; y++) {
                realImg.setRGB(325 + x, 860 + y, bm.get(x, y) ? 0x000000 : 0xFFFFFF);
            }
        }
        g.dispose();
        File realFile = tempDir.resolve("real_qr.png").toFile();
        ImageIO.write(realImg, "png", realFile);

        BufferedImage fakeImg = new BufferedImage(800, 1100, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = fakeImg.createGraphics();
        g2.setColor(Color.WHITE);
        g2.fillRect(0, 0, 800, 1100);
        g2.dispose();
        File fakeFile = tempDir.resolve("fake_no_qr.png").toFile();
        ImageIO.write(fakeImg, "png", fakeFile);

        QrScannerService.QrScanResult realResult = qrScannerService.scanFile(realFile);
        QrScannerService.QrScanResult fakeResult = qrScannerService.scanFile(fakeFile);

        assertThat(realResult.detected()).isTrue();
        assertThat(realResult.content()).isEqualTo(expectedUrl);
        assertThat(fakeResult.detected()).isFalse();
        assertThat(fakeResult.content()).isEmpty();
    }

    @Test
    void certificateModerationExcludesPendingAndRejectedFromOfficialStats() {
        List<SchoolClass> classes = classService.getAllClasses();
        assertThat(classes).isNotEmpty();

        Student s = new Student();
        s.setClassId(classes.get(0).getId());
        s.setFullName("Test Moderation Student");
        s.setGender("ERKAK");
        s.setPhone("+998901112233");
        Student savedStudent = studentService.saveStudent(s);

        Certificate pending = new Certificate();
        pending.setStudentId(savedStudent.getId());
        pending.setCategory("CEFR");
        pending.setTitle("CEFR B2 Test");
        pending.setScore("B2");
        pending.setIssuer("DTM");
        pending.setIssueDate("2026-12-01");
        pending.setVerified(false);
        pending.setStatus("KUTILMOQDA");
        pending.setSubmittedBy("@student");
        certificateService.saveCertificate(pending);

        assertThat(certificateService.getVerifiedCertificates())
                .noneMatch(c -> c.getId().equals(pending.getId()));

        Certificate rejected = certificateService.reviewCertificate(
                pending.getId(), "RAD_ETILGAN", "QR-kod ko'rinmagan", "Mr_Life");
        assertThat(rejected.getStatus()).isEqualTo("RAD_ETILGAN");
        assertThat(rejected.isVerified()).isFalse();
        assertThat(rejected.getReviewNote()).isEqualTo("QR-kod ko'rinmagan");
        assertThat(rejected.getStudentPhone()).isEqualTo("+998901112233");

        Certificate approved = certificateService.reviewCertificate(
                pending.getId(), "TASDIQLANGAN", "Tasdiqlandi", "Mr_Life");
        assertThat(approved.getStatus()).isEqualTo("TASDIQLANGAN");
        assertThat(approved.isVerified()).isTrue();
        assertThat(certificateService.getVerifiedCertificates())
                .anyMatch(c -> c.getId().equals(pending.getId()));

        certificateService.deleteCertificate(pending.getId());
        studentService.deleteStudent(savedStudent.getId());
    }

    @Test
    @SuppressWarnings("unchecked")
    void zakovatAndSportPreviewsMaintainStrictDomainIsolation() {
        Map<String, Object> zak1 = reportCatalogService.getReportPreview("ZAK-01");
        Map<String, Object> sport1 = reportCatalogService.getReportPreview("SPORT-01");
        Map<String, Object> cert1 = reportCatalogService.getReportPreview("CERT-01");

        assertThat(((Map<String, Object>) zak1.get("stats")).get("previewType")).isEqualTo("ZAKOVAT");
        assertThat(((Map<String, Object>) sport1.get("stats")).get("previewType")).isEqualTo("SPORT");
        assertThat(((Map<String, Object>) cert1.get("stats")).get("previewType")).isEqualTo("CERT");
    }
}
