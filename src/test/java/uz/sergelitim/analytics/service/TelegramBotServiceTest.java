package uz.sergelitim.analytics.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import uz.sergelitim.analytics.model.Certificate;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class TelegramBotServiceTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("app.db.path", () -> tempDir.resolve("tg_bot_v24_test.db").toString());
        r.add("app.upload.dir", () -> tempDir.resolve("uploads").toString());
        r.add("telegram.bot.token", () -> "");
    }

    @Autowired TelegramBotService botService;
    @Autowired CertificateService certificateService;

    @Test
    void rejectsCertificateAndSubjectNamesAsStudentNamesWhileAcceptingRealNames() {
        assertThat(TelegramBotService.isValidStudentName("Matematika olimpiadasi")).isFalse();
        assertThat(TelegramBotService.isValidStudentName("Ingliz tili")).isFalse();
        assertThat(TelegramBotService.isValidStudentName("IELTS Academic")).isFalse();
        assertThat(TelegramBotService.isValidStudentName("Python dasturlash")).isFalse();
        assertThat(TelegramBotService.isValidStudentName("Tuman olimpiadasi")).isFalse();
        assertThat(TelegramBotService.isValidStudentName("Respublika taekvondo")).isFalse();

        assertThat(TelegramBotService.isValidStudentName("To'xtayev Jahongir")).isTrue();
        assertThat(TelegramBotService.isValidStudentName("O'ngarov Asadbek")).isTrue();
        assertThat(TelegramBotService.isValidStudentName("Малика Олимова")).isTrue();
        assertThat(TelegramBotService.isValidStudentName("Jasur Karimov")).isTrue();
    }

    @Test
    void splitsInlineMultipleCertsWithoutBreakingDecimalCommas() {
        assertThat(TelegramBotService.splitMultipleCertTitles("IELTS 7.5, SAT 1450, CEFR B2"))
                .containsExactly("IELTS 7.5", "SAT 1450", "CEFR B2");
        assertThat(TelegramBotService.splitMultipleCertTitles("IELTS 7.5,SAT 1400"))
                .containsExactly("IELTS 7.5", "SAT 1400");
        assertThat(TelegramBotService.splitMultipleCertTitles("IELTS 7.5; Python 95%"))
                .containsExactly("IELTS 7.5", "Python 95%");
        assertThat(TelegramBotService.splitMultipleCertTitles("IELTS 7,5"))
                .containsExactly("IELTS 7,5");

        assertThat(TelegramBotService.stripListPrefix("9-B Jasur Karimov")).isEqualTo("9-B Jasur Karimov");
        assertThat(TelegramBotService.stripListPrefix("10-A")).isEqualTo("10-A");
        assertThat(TelegramBotService.stripListPrefix("1-o'rin Matematika")).isEqualTo("1-o'rin Matematika");
        assertThat(TelegramBotService.stripListPrefix("1. Ali Valiyev - IELTS 7.5")).isEqualTo("Ali Valiyev - IELTS 7.5");
        assertThat(TelegramBotService.stripListPrefix("2) Malika Olimova - SAT 1400")).isEqualTo("Malika Olimova - SAT 1400");
        assertThat(TelegramBotService.stripListPrefix("3 - Sardor Sobirov - CEFR B2")).isEqualTo("Sardor Sobirov - CEFR B2");
    }

    @Test
    void savesMultipleCertificatesForOneStudentInlineAndMultilineWithoutCreatingFakeStudents() {
        long chatId = 70001L;

        // 1) Inline comma-separated multi-certs for ONE student with 3 photos
        boolean ok1 = botService.handleFastCertSubmission(
                chatId,
                "9-B Jasur Karimov - IELTS 7.5, SAT 1450, CEFR B2",
                List.of("/uploads/p1.jpg", "/uploads/p2.jpg", "/uploads/p3.jpg"),
                "@starosta9b"
        );
        assertThat(ok1).isTrue();

        List<Certificate> saved1 = certificateService.getCertificatesByChatId(chatId);
        assertThat(saved1).hasSize(3);
        assertThat(saved1).allSatisfy(c -> {
            assertThat(c.getStudentName()).isEqualTo("Jasur Karimov");
            assertThat(c.getStatus()).isEqualTo("KUTILMOQDA");
        });
        assertThat(saved1).extracting(Certificate::getFileUrl)
                .containsExactlyInAnyOrder("/uploads/p1.jpg", "/uploads/p2.jpg", "/uploads/p3.jpg");

        // 2) Explicit ONE_STUDENT multi-line mode where line 2 contains "Matematika olimpiadasi - 1-o'rin"
        long chatId2 = 70002L;
        boolean ok2 = botService.saveAllCertsToOneStudent(
                chatId2,
                "10-A Malika Olimova\n1. IELTS 7.0\n2. Matematika olimpiadasi - 1-o'rin",
                List.of("/uploads/m1.jpg", "/uploads/m2.jpg"),
                "@starosta10a"
        );
        assertThat(ok2).isTrue();

        List<Certificate> saved2 = certificateService.getCertificatesByChatId(chatId2);
        assertThat(saved2).hasSize(2);
        assertThat(saved2).allSatisfy(c -> assertThat(c.getStudentName()).isEqualTo("Malika Olimova"));
        assertThat(saved2).extracting(Certificate::getTitle)
                .containsExactlyInAnyOrder("IELTS 7.0", "Matematika olimpiadasi - 1-o'rin");
    }

    @Test
    void handlesMultiStudentBatchWithMixedMultiCertsAndPreservesLeftoverPhotos() {
        long chatId = 70003L;
        String batchText = """
                /certs 9-A
                1. Ali Valiyev - IELTS 7.5, SAT 1400
                2. Sardor Sobirov - CEFR B2
                """;
        // 4 photos uploaded, 3 certificates described -> 3 linked 1:1 and 1 leftover photo preserved in queue!
        boolean ok = botService.handleFastCertSubmission(
                chatId,
                batchText,
                List.of("/uploads/b1.jpg", "/uploads/b2.jpg", "/uploads/b3.jpg", "/uploads/b4.jpg"),
                "@starosta9a"
        );
        assertThat(ok).isTrue();

        List<Certificate> saved = certificateService.getCertificatesByChatId(chatId);
        assertThat(saved).hasSize(3);
        assertThat(saved).extracting(Certificate::getFileUrl)
                .containsExactlyInAnyOrder("/uploads/b1.jpg", "/uploads/b2.jpg", "/uploads/b3.jpg");

        var leftoverSession = botService.getMultiPhotoSessionForTest(chatId);
        assertThat(leftoverSession).isNotNull();
        assertThat(leftoverSession.fileUrls).containsExactly("/uploads/b4.jpg");
    }

    @Test
    void doesNotDuplicateStudentOnePhotoOntoStudentThreeWhenPhotosAreFewer() {
        long chatId = 70004L;
        String batchText = """
                /certs 11-A
                1. Aziz Azimov - IELTS 7.0
                2. Dilshod Karimov - SAT 1420
                3. Nodira Islomova - CEFR B2
                """;
        boolean ok = botService.handleFastCertSubmission(
                chatId,
                batchText,
                List.of("/uploads/x1.jpg", "/uploads/x2.jpg"),
                "@starosta11a"
        );
        assertThat(ok).isTrue();

        List<Certificate> saved = certificateService.getCertificatesByChatId(chatId);
        assertThat(saved).hasSize(3);
        Certificate nodira = saved.stream()
                .filter(c -> c.getStudentName().equals("Nodira Islomova"))
                .findFirst().orElseThrow();
        assertThat(nodira.getFileUrl()).isEmpty();
    }

    @Test
    void convertsMarkdownToSafeTelegramHtmlWithoutBreakingUnderscores() {
        String raw = "👋 **Assalomu alaykum!** @Sergeli_TIM_Analitika_bot (10-04_T)\n"
                + "Namuna: `9-B Jasur Karimov IELTS 7.5`\n"
                + "*tasdiqlangach xabar keladi* <tag> & ok";
        String html = TelegramBotService.markdownToTelegramHtml(raw);
        assertThat(html).contains("<b>Assalomu alaykum!</b>");
        assertThat(html).contains("@Sergeli_TIM_Analitika_bot (10-04_T)");
        assertThat(html).contains("<code>9-B Jasur Karimov IELTS 7.5</code>");
        assertThat(html).contains("<i>tasdiqlangach xabar keladi</i>");
        assertThat(html).contains("&lt;tag&gt; &amp; ok");
    }
}
