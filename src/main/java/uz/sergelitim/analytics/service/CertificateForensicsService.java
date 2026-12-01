package uz.sergelitim.analytics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.text.similarity.LevenshteinDistance;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import uz.sergelitim.analytics.model.Certificate;
import uz.sergelitim.analytics.repository.DatabaseService;
import uz.sergelitim.analytics.util.FuzzyMatcher;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class CertificateForensicsService {

    @Value("${app.upload.dir:uploads}")
    private String uploadDir;

    private final QrScannerService qrScannerService;
    private final DatabaseService db;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public record ForensicCheck(String layer, String status, String title, String detail) {}

    public record QrDomainClassification(String status, String host, String labelUz) {}

    public record TextCrossMatch(
            boolean ocrRan,
            boolean nameMatched,
            boolean scoreMatched,
            boolean scoreContradicted,
            String detectedScoreInText,
            String extractedSnippet
    ) {}

    public record TamperRegion(int x, int y, int w, int h, String reason) {}

    public record WhiteoutAnalysis(boolean detected, int suspiciousTileCount, int regionCount, List<TamperRegion> regions) {}

    public record ForensicReport(
            int trustScore,
            String verdict,
            String summaryUz,
            String fileSha256,
            String imagePhash,
            boolean qrDetected,
            String qrContent,
            String qrDomainStatus,
            boolean qrReplayDetected,
            boolean editorDetected,
            String editorName,
            boolean duplicateDetected,
            Long duplicateOfCertId,
            boolean whiteoutDetected,
            int whiteoutRegionsCount,
            boolean ocrScoreContradicted,
            String ocrSnippet,
            double elaMaxBlock,
            double elaSpikeRatio,
            List<ForensicCheck> checks,
            String checksJson
    ) {}

    private static final List<String> OFFICIAL_DOMAINS = List.of(
            "my.gov.uz", "uzbmb.uz", "dtm.uz", "gov.uz", "edu.uz", "lex.uz", "uzedu.uz", "piima.uz",
            "ielts.org", "britishcouncil.org", "idp.com", "cambridgeenglish.org", "ieltsessentials.com",
            "ets.org", "duolingo.com", "collegeboard.org",
            "coursera.org", "credly.com", "udemy.com", "certiport.com", "microsoft.com",
            "google.com", "cloudskillsboost.google", "aws.amazon.com", "cisco.com", "oracle.com",
            "it-park.uz", "uzbekcoders.uz", "one-million.uz", "astral.uz", "edx.org", "udacity.com",
            "kaggle.com", "freecodecamp.org", "hackerrank.com", "codeforces.com", "github.com",
            "olympiad.uz", "goethe.de", "delfdalf.fr", "topik.go.kr", "jlpt.jp", "sergelitim.uz"
    );

    private static final List<String> SUSPICIOUS_DOMAINS = List.of(
            "bit.ly", "tinyurl.com", "t.co", "rb.gy", "is.gd", "cutt.ly", "shorturl.at",
            "t.me", "telegram.me", "instagram.com", "tiktok.com", "youtube.com", "youtu.be", "vk.com"
    );

    private static final Set<String> QR_MANDATORY_CATEGORIES = Set.of("CEFR", "IELTS", "SAT", "IT");

    private static final Map<String, String> EDITOR_SIGNATURES = new LinkedHashMap<>();
    static {
        // Graphic editors
        EDITOR_SIGNATURES.put("adobe photoshop", "Adobe Photoshop");
        EDITOR_SIGNATURES.put("photoshop", "Adobe Photoshop");
        EDITOR_SIGNATURES.put("canva", "Canva");
        EDITOR_SIGNATURES.put("picsart", "PicsArt");
        EDITOR_SIGNATURES.put("photopea", "Photopea");
        EDITOR_SIGNATURES.put("gimp", "GIMP");
        EDITOR_SIGNATURES.put("pixlr", "Pixlr");
        EDITOR_SIGNATURES.put("snapseed", "Snapseed");
        EDITOR_SIGNATURES.put("coreldraw", "CorelDRAW");
        EDITOR_SIGNATURES.put("adobe illustrator", "Adobe Illustrator");
        EDITOR_SIGNATURES.put("figma", "Figma");
        EDITOR_SIGNATURES.put("paint.net", "Paint.NET");
        EDITOR_SIGNATURES.put("inshot", "InShot");
        EDITOR_SIGNATURES.put("capcut", "CapCut");
        EDITOR_SIGNATURES.put("affinity photo", "Affinity Photo");
        EDITOR_SIGNATURES.put("remove.bg", "Remove.bg");
        // Online PDF editors frequently used to forge my.gov.uz / IELTS PDFs
        EDITOR_SIGNATURES.put("sejda", "Sejda PDF Editor");
        EDITOR_SIGNATURES.put("ilovepdf", "iLovePDF Editor");
        EDITOR_SIGNATURES.put("smallpdf", "Smallpdf Editor");
        EDITOR_SIGNATURES.put("pdfescape", "PDFescape Editor");
        EDITOR_SIGNATURES.put("pdf24", "PDF24 Editor");
        EDITOR_SIGNATURES.put("foxit phantompdf", "Foxit PDF Editor");
        EDITOR_SIGNATURES.put("nitro pdf", "Nitro PDF Editor");
        EDITOR_SIGNATURES.put("wps office", "WPS Office Editor");
        // AI generators
        EDITOR_SIGNATURES.put("midjourney", "Midjourney AI");
        EDITOR_SIGNATURES.put("dall-e", "DALL-E AI");
        EDITOR_SIGNATURES.put("stable diffusion", "Stable Diffusion AI");
    }

    private static final List<String> CERT_DOCUMENT_KEYWORDS = List.of(
            "certificate", "sertifikat", "diplom", "diploma", "ielts", "cefr", "sat", "toefl",
            "duolingo", "multilevel", "uzbmb", "dtm", "british council", "cambridge", "idp",
            "college board", "coursera", "udemy", "credly", "it park", "olimpiada", "olympiad",
            "awarded", "berilgan", "daraja", "level", "overall", "band", "score", "ball",
            "ministry", "vazirlik", "agentlik", "faxriy", "yorliq", "goethe", "topik", "jlpt",
            "listening", "reading", "writing", "speaking", "candidate", "proficiency",
            "completed", "successfully", "academy", "university", "institute", "school", "maktab"
    );

    public CertificateForensicsService(QrScannerService qrScannerService, DatabaseService db) {
        this.qrScannerService = qrScannerService;
        this.db = db;
    }

    public boolean looksLikeCertificateDocument(String rawText) {
        if (rawText == null || rawText.trim().length() < 8) return false;
        String lower = FuzzyMatcher.toUzbekLatinIfCyrillic(rawText).toLowerCase(Locale.ROOT);
        for (String kw : CERT_DOCUMENT_KEYWORDS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    public File resolveUploadFile(String fileUrl) {
        if (fileUrl == null || fileUrl.isBlank()) return null;
        String trimmed = fileUrl.trim();
        if (trimmed.startsWith("/uploads/")) {
            String filename = trimmed.substring("/uploads/".length());
            if (filename.contains("..") || filename.contains("/") || filename.contains("\\")) {
                return null;
            }
            Path p = Paths.get(uploadDir).resolve(filename);
            return p.toFile();
        }
        return new File(trimmed);
    }

    public QrDomainClassification classifyQrDomain(String qrContent) {
        if (qrContent == null || qrContent.isBlank()) {
            return new QrDomainClassification("MISSING", "", "QR-kod topilmadi");
        }
        String trimmed = qrContent.trim();
        if (!trimmed.toLowerCase(Locale.ROOT).startsWith("http://") && !trimmed.toLowerCase(Locale.ROOT).startsWith("https://")) {
            return new QrDomainClassification("PLAIN_TEXT", "", "QR ichida URL emas, oddiy matn bor");
        }
        try {
            URI uri = URI.create(trimmed);
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return new QrDomainClassification("SUSPICIOUS", "", "Noto'g'ri havola formati");
            }
            String lowerHost = host.toLowerCase(Locale.ROOT);
            for (String bad : SUSPICIOUS_DOMAINS) {
                if (lowerHost.equals(bad) || lowerHost.endsWith("." + bad)) {
                    return new QrDomainClassification("SUSPICIOUS", lowerHost, "Shubhali qisqa/ijtimoiy domen: " + lowerHost);
                }
            }
            for (String ok : OFFICIAL_DOMAINS) {
                if (lowerHost.equals(ok) || lowerHost.endsWith("." + ok)) {
                    return new QrDomainClassification("OFFICIAL", lowerHost, "Rasmiy ishonchli domen: " + lowerHost);
                }
            }
            return new QrDomainClassification("UNTRUSTED", lowerHost, "Norasmiy tashqi domen: " + lowerHost);
        } catch (Exception e) {
            return new QrDomainClassification("SUSPICIOUS", "", "Buzilgan URL formati");
        }
    }

    public ForensicReport analyzeCertificate(Certificate cert, List<Certificate> existingCerts, boolean allowNetworkCheck) {
        List<ForensicCheck> checks = new ArrayList<>();
        List<String> redFlagsUz = new ArrayList<>();

        // ZERO-TRUST SCORING: Starts at 0! Points must be EARNED by hard evidence,
        // and any critical forgery signal imposes a strict hardScoreCap!
        int earnedScore = 0;
        int hardScoreCap = 100;

        File file = resolveUploadFile(cert.getFileUrl());
        if (file == null || !file.exists() || !file.isFile()) {
            checks.add(new ForensicCheck("FILE", "FAIL", "Fayl mavjudligi", "Sertifikat rasmi yoki PDF fayli biriktirilmagan"));
            redFlagsUz.add("Sertifikat fayli biriktirilmagan");
            return buildReport(0, "", "", false, "", "MISSING", false, false, "", false, null,
                    false, 0, false, "", 0, 0, checks, redFlagsUz);
        }

        // ------------------------------------------------------------------
        // LAYER 1: Cryptographic SHA-256 Exact Duplicate Check
        // ------------------------------------------------------------------
        String sha256 = computeSha256(file);
        boolean exactDup = false;
        Long dupId = null;
        String dupOwner = "";
        if (!sha256.isEmpty() && existingCerts != null) {
            for (Certificate other : existingCerts) {
                if (cert.getId() != null && Objects.equals(cert.getId(), other.getId())) continue;
                if (sha256.equalsIgnoreCase(other.getFileSha256())) {
                    exactDup = true;
                    dupId = other.getId();
                    dupOwner = (other.getStudentName() != null ? other.getStudentName() : "Boshqa o'quvchi")
                            + (other.getClassCode() != null ? " (" + other.getClassCode() + ")" : "");
                    break;
                }
            }
        }
        if (exactDup) {
            hardScoreCap = Math.min(hardScoreCap, 15);
            checks.add(new ForensicCheck("SHA256", "FAIL", "1. Dublikat fayl (SHA-256)",
                    "Aynan bir xil fayl bazada mavjud: ID #" + dupId + " — " + dupOwner));
            redFlagsUz.add("Dublikat fayl (ID #" + dupId + " bilan aynan bir xil)");
        } else {
            earnedScore += 10;
            checks.add(new ForensicCheck("SHA256", "PASS", "1. Dublikat fayl (SHA-256)", "Noyob fayl — bazada aynan nusxasi yo'q"));
        }

        boolean isPdf = file.getName().toLowerCase(Locale.ROOT).endsWith(".pdf");
        BufferedImage img = null;
        if (!isPdf) {
            try { img = ImageIO.read(file); } catch (Exception ignored) {}
        }

        // ------------------------------------------------------------------
        // LAYER 2: Perceptual 64-bit dHash Visual Near-Duplicate Check
        // ------------------------------------------------------------------
        String phash = img != null ? computeDHash(img) : "";
        boolean nearDup = false;
        if (!exactDup && !phash.isEmpty() && existingCerts != null) {
            int bestDist = 64;
            Certificate bestMatch = null;
            for (Certificate other : existingCerts) {
                if (cert.getId() != null && Objects.equals(cert.getId(), other.getId())) continue;
                if (other.getImagePhash() != null && other.getImagePhash().length() == 16) {
                    int dist = hammingDistance(phash, other.getImagePhash());
                    if (dist < bestDist) {
                        bestDist = dist;
                        bestMatch = other;
                    }
                }
            }
            if (bestMatch != null && bestDist <= 8) {
                nearDup = true;
                dupId = bestMatch.getId();
                int similarityPct = (int) Math.round(((64.0 - bestDist) / 64.0) * 100.0);
                dupOwner = (bestMatch.getStudentName() != null ? bestMatch.getStudentName() : "Boshqa o'quvchi")
                        + (bestMatch.getClassCode() != null ? " (" + bestMatch.getClassCode() + ")" : "");
                hardScoreCap = Math.min(hardScoreCap, 15);
                checks.add(new ForensicCheck("PHASH", "FAIL", "2. Vizual nusxa (Perceptual dHash)",
                        "Vizual o'xshashlik " + similarityPct + "% (ID #" + dupId + " — " + dupOwner + "). Boshqa o'quvchi sertifikatidan nusxa/skrinshot!"));
                redFlagsUz.add("Boshqa sertifikatga " + similarityPct + "% o'xshash (ID #" + dupId + ")");
            }
        }
        if (!nearDup) {
            earnedScore += 10;
            checks.add(new ForensicCheck("PHASH", img != null ? "PASS" : "INFO", "2. Vizual nusxa (Perceptual dHash)",
                    img != null ? "Boshqa sertifikatlar bilan vizual takrorlanish topilmadi" : "PDF hujjat"));
        }

        // ------------------------------------------------------------------
        // LAYER 3: EXIF / XMP / PNG / PDF Editor Metadata Forensics
        // ------------------------------------------------------------------
        String editorFound = detectEditorMetadata(file, isPdf);
        boolean editorDetected = !editorFound.isEmpty();
        if (editorDetected) {
            hardScoreCap = Math.min(hardScoreCap, 25);
            checks.add(new ForensicCheck("METADATA", "FAIL", "3. Grafik / PDF muharrir (Metadata)",
                    "Fayl ichida tahrirlovchi dastur izi topildi: " + editorFound + " — sertifikat tahrirlangan!"));
            redFlagsUz.add("Tahrirlovchi dastur izi aniqlandi (" + editorFound + ")");
        } else {
            earnedScore += 10;
            checks.add(new ForensicCheck("METADATA", "PASS", "3. Grafik / PDF muharrir (Metadata)",
                    "Photoshop, Canva, PicsArt, Sejda, iLovePDF izlari aniqlanmadi"));
        }

        // ------------------------------------------------------------------
        // LAYER 4: Whiteout / Smudge / Brush Erasure Detector (Telegram-Proof!)
        // ------------------------------------------------------------------
        WhiteoutAnalysis whiteout = img != null ? detectWhiteoutSmudges(img) : new WhiteoutAnalysis(false, 0, 0, List.of());
        if (whiteout.detected()) {
            hardScoreCap = Math.min(hardScoreCap, 30);
            checks.add(new ForensicCheck("WHITEOUT", "FAIL", "4. Bo'yash / Замазка (Smudge) tahlili",
                    "Hujjat ichida " + whiteout.regionCount() + " ta sun'iy tekis bo'yalgan/o'chirilgan soha (" + whiteout.suspiciousTileCount()
                            + " blok) aniqlandi! «🖌️ Замазка xaritasi» tugmasi orqali qizil belgilangan joylarni ko'ring!"));
            redFlagsUz.add("Sertifikatda sun'iy bo'yalgan/o'chirilgan (замазка) sohalar aniqlandi");
        } else {
            earnedScore += 10;
            checks.add(new ForensicCheck("WHITEOUT", img != null ? "PASS" : "INFO", "4. Bo'yash / Замазка (Smudge) tahlili",
                    img != null ? "Sun'iy oq bo'yash (замазка) yoki o'chirilgan sohalar aniqlanmadi" : "PDF hujjat"));
        }

        // ------------------------------------------------------------------
        // LAYER 5: Error Level Analysis (ELA) — Pixel Compression Tampering
        // ------------------------------------------------------------------
        double elaMax = 0.0;
        double elaSpike = 0.0;
        if (img != null) {
            double[] elaMetrics = computeElaMetrics(img);
            elaMax = Math.round(elaMetrics[0] * 10.0) / 10.0;
            elaSpike = Math.round(elaMetrics[1] * 10.0) / 10.0;
            if (elaMax >= 16.0 && elaSpike >= 4.5) {
                hardScoreCap = Math.min(hardScoreCap, 35);
                checks.add(new ForensicCheck("ELA", "FAIL", "5. Piksellar siqilishi (ELA)",
                        "Mahalliy tahrirlash anomaliyasi (max=" + elaMax + ", " + elaSpike + "x) — matn yoki ball ustidan yozilgan bo'lishi mumkin!"));
                redFlagsUz.add("ELA piksel tahrirlash anomaliyasi yuqori (" + elaSpike + "x)");
            } else if (elaMax >= 11.0 && elaSpike >= 3.4) {
                earnedScore += 2;
                checks.add(new ForensicCheck("ELA", "WARN", "5. Piksellar siqilishi (ELA)",
                        "O'rtacha mahalliy siqilish farqi (max=" + elaMax + ", " + elaSpike + "x) — ELA xaritasini tekshiring"));
            } else {
                earnedScore += 5;
                checks.add(new ForensicCheck("ELA", "PASS", "5. Piksellar siqilishi (ELA)",
                        "Piksellar siqilish darajasi tabiiy va bir tekis (max=" + elaMax + ", " + elaSpike + "x)"));
            }
        } else {
            earnedScore += 5;
            checks.add(new ForensicCheck("ELA", "INFO", "5. Piksellar siqilishi (ELA)", "PDF hujjat"));
        }

        // ------------------------------------------------------------------
        // LAYER 6: ZXing Multi-Pass QR Scan + Official Domain + QR REPLAY Attack!
        // ------------------------------------------------------------------
        QrScannerService.QrScanResult qr = isPdf
                ? new QrScannerService.QrScanResult(cert.isQrDetected(), cert.getQrContent() != null ? cert.getQrContent() : "")
                : qrScannerService.scanFile(file);
        QrDomainClassification dom = classifyQrDomain(qr.detected() ? qr.content() : "");

        boolean qrReplay = false;
        Long qrReplayId = null;
        String qrReplayOwner = "";
        if (qr.detected() && qr.content() != null && qr.content().length() >= 8 && existingCerts != null) {
            String normQr = qr.content().trim().toLowerCase(Locale.ROOT);
            for (Certificate other : existingCerts) {
                if (cert.getId() != null && Objects.equals(cert.getId(), other.getId())) continue;
                if (other.getQrContent() != null && other.getQrContent().trim().toLowerCase(Locale.ROOT).equals(normQr)) {
                    qrReplay = true;
                    qrReplayId = other.getId();
                    qrReplayOwner = (other.getStudentName() != null ? other.getStudentName() : "Boshqa o'quvchi")
                            + (other.getClassCode() != null ? " (" + other.getClassCode() + ")" : "");
                    break;
                }
            }
        }

        String catUpper = cert.getCategory() != null ? cert.getCategory().trim().toUpperCase(Locale.ROOT) : "";
        boolean qrMandatory = QR_MANDATORY_CATEGORIES.contains(catUpper);

        if (qrReplay) {
            hardScoreCap = Math.min(hardScoreCap, 10);
            checks.add(new ForensicCheck("QR", "FAIL", "6. QR-kod va Takrorlanish (QR Replay)",
                    "XAVFLI! Ushbu QR-kod allaqachon bazada boshqa sertifikatda ishlatilgan: ID #" + qrReplayId + " — " + qrReplayOwner + "! Boshqa birovning QR-kodi yopishtirilgan!"));
            redFlagsUz.add("QR-kod takrorlangan (ID #" + qrReplayId + " bilan bir xil QR — qalbakilashtirish)");
        } else if (!qr.detected()) {
            if (qrMandatory) {
                hardScoreCap = Math.min(hardScoreCap, 35);
            } else {
                hardScoreCap = Math.min(hardScoreCap, 55);
            }
            checks.add(new ForensicCheck("QR", "FAIL", "6. QR-kod va Rasmiy domen",
                    "Rasmda QR-kod topilmadi! " + (qrMandatory ? catUpper + " sertifikatlarida tekshirish QR-kodi bo'lishi SHART — QR o'chirilgan yoki sertifikat soxta!" : "Qo'lda rasmiy tekshirish talab etiladi.")));
            redFlagsUz.add("QR-kod rasmda ko'rinmagan");
        } else if ("OFFICIAL".equals(dom.status())) {
            earnedScore += 25;
            checks.add(new ForensicCheck("QR", "PASS", "6. QR-kod va Rasmiy domen", "Noyob QR-kod • " + dom.labelUz()));
        } else if ("SUSPICIOUS".equals(dom.status())) {
            hardScoreCap = Math.min(hardScoreCap, 15);
            checks.add(new ForensicCheck("QR", "FAIL", "6. QR-kod va Rasmiy domen", dom.labelUz() + " — soxta/qisqartirilgan havola!"));
            redFlagsUz.add("QR-kod shubhali havolaga olib boradi (" + dom.host() + ")");
        } else {
            hardScoreCap = Math.min(hardScoreCap, 55);
            checks.add(new ForensicCheck("QR", "WARN", "6. QR-kod va Rasmiy domen", dom.labelUz() + " — rasmiy ro'yxatda emas, qo'lda tekshiring"));
        }

        // ------------------------------------------------------------------
        // LAYER 7: Offline OCR (Tesseract) / PDFBox Document Gate & Claim Cross-Match!
        // ------------------------------------------------------------------
        String extractedText = isPdf ? extractPdfText(file) : runTesseractOcr(file);
        TextCrossMatch ocrMatch = crossCheckTextAgainstClaim(extractedText, cert);
        if (ocrMatch.ocrRan()) {
            boolean isRealCertDoc = looksLikeCertificateDocument(extractedText);
            if (!isRealCertDoc && !qr.detected()) {
                // Hard reject non-certificate images (desktop screenshots, selfies, memes!) at 0%!
                hardScoreCap = 0;
                checks.add(new ForensicCheck("OCR", "FAIL", "7. Hujjat turi va matni (OCR)",
                        "BU SERTIFIKAT EMAS! Rasmda sertifikat, diplom, IELTS, CEFR, SAT yoki rasmiy tashkilotga oid hech qanday matn topilmadi!"));
                redFlagsUz.clear();
                redFlagsUz.add("Bu sertifikat emas — rasmda hujjat matni ham, QR-kod ham mavjud emas");
            } else if (ocrMatch.scoreContradicted()) {
                hardScoreCap = Math.min(hardScoreCap, 15);
                checks.add(new ForensicCheck("OCR", "FAIL", "7. Hujjat matni tekshiruvi (OCR)",
                        "DARAJA / BALL NOMUVOFIQLIGI! O'quvchi «" + safeStr(cert.getScore()) + "» kiritgan, lekin sertifikatning o'zida «"
                                + ocrMatch.detectedScoreInText() + "» yozilgan!"));
                redFlagsUz.add("Sertifikatdagi ball/daraja mos emas (kiritilgan: " + safeStr(cert.getScore()) + ", rasmda: " + ocrMatch.detectedScoreInText() + ")");
            } else if (ocrMatch.nameMatched() && ocrMatch.scoreMatched()) {
                earnedScore += 15;
                checks.add(new ForensicCheck("OCR", "PASS", "7. Hujjat matni tekshiruvi (OCR)",
                        "Rasmdan o'qilgan matnda o'quvchi ismi va natijasi («" + ocrMatch.detectedScoreInText() + "») to'liq tasdiqlandi!"));
            } else if (ocrMatch.nameMatched()) {
                earnedScore += 10;
                checks.add(new ForensicCheck("OCR", "PASS", "7. Hujjat matni tekshiruvi (OCR)",
                        "Rasmda o'quvchi F.I.SH. topildi; natijani vizual solishtiring"));
            } else {
                hardScoreCap = Math.min(hardScoreCap, 45);
                checks.add(new ForensicCheck("OCR", "WARN", "7. Hujjat matni tekshiruvi (OCR)",
                        "O'quvchi ismi («" + safeStr(cert.getStudentName()) + "») rasmdan o'qilgan matnda topilmadi — ism o'chirilgan, boshqa odamniki yoki rasm xira bo'lishi mumkin!"));
                redFlagsUz.add("O'quvchi ismi sertifikat matnida topilmadi (OCR)");
            }
        } else {
            earnedScore += 5;
            checks.add(new ForensicCheck("OCR", "INFO", "7. Hujjat matni tekshiruvi (OCR)",
                    "Matn ajratib olinmadi (rasm xira yoki OCR vaqtincha band) — F.I.SH. va ballni qo'lda solishtiring"));
        }

        // ------------------------------------------------------------------
        // LAYER 10 (OPTIONAL AI VISION): Gemini 2.5 Flash Visual Forensic Inspection
        // ------------------------------------------------------------------
        String geminiKey = resolveGeminiKey();
        if (allowNetworkCheck && !geminiKey.isBlank() && !isPdf && img != null && file.length() <= 6 * 1024 * 1024) {
            ForensicCheck aiCheck = runGeminiVisionInspection(file, cert, geminiKey);
            if (aiCheck != null) {
                checks.add(aiCheck);
                if ("FAIL".equals(aiCheck.status())) {
                    boolean notCert = aiCheck.detail().toUpperCase(Locale.ROOT).contains("SERTIFIKAT EMAS");
                    hardScoreCap = Math.min(hardScoreCap, notCert ? 0 : 15);
                    redFlagsUz.add("AI Vision: " + aiCheck.detail());
                } else if ("PASS".equals(aiCheck.status())) {
                    earnedScore += 15;
                }
            }
        }

        // ------------------------------------------------------------------
        // LAYER 8: SSRF-Safe Live Official Server Verification (HTML + Official PDF!)
        // ------------------------------------------------------------------
        if (allowNetworkCheck && qr.detected() && !qrReplay && "OFFICIAL".equals(dom.status())
                && qr.content().toLowerCase(Locale.ROOT).startsWith("https://")) {
            ForensicCheck liveCheck = verifyOfficialUrlLive(qr.content(), cert);
            checks.add(liveCheck);
            if ("PASS".equals(liveCheck.status())) {
                earnedScore += 15;
            } else if ("FAIL".equals(liveCheck.status())) {
                hardScoreCap = Math.min(hardScoreCap, 10);
                redFlagsUz.add("Rasmiy QR server tasdiqlamadi: " + liveCheck.detail());
            } else {
                earnedScore += 8;
            }
        } else {
            String reason = qrReplay
                    ? "QR-kod takrorlangani uchun jonli tekshiruv bloklandi"
                    : (!qr.detected()
                        ? "QR-kod yo'qligi sababli rasmiy bazadan tasdiqlab bo'lmadi"
                        : ("OFFICIAL".equals(dom.status())
                            ? "Rasmiy domen aniqlandi (jonli ulanish tayyor)"
                            : "Faqat rasmiy tasdiqlangan domenlar jonli tekshiriladi"));
            checks.add(new ForensicCheck("LIVE_URL", "INFO", "8. Jonli rasmiy baza tekshiruvi", reason));
        }

        // ------------------------------------------------------------------
        // LAYER 9: Resolution & Anti-Blur Quality Gate
        // ------------------------------------------------------------------
        if (img != null) {
            int w = img.getWidth();
            int h = img.getHeight();
            int minDim = Math.min(w, h);
            if (minDim < 350) {
                hardScoreCap = Math.min(hardScoreCap, 40);
                checks.add(new ForensicCheck("QUALITY", "FAIL", "9. Rasm sifati va aniqligi",
                        "Juda past sifat (" + w + "×" + h + " px) — tahrir izlari va QR-kodni yashirish uchun kichraytirilgan bo'lishi mumkin!"));
                redFlagsUz.add("Rasm o'lchami juda past (" + w + "×" + h + " px)");
            } else {
                checks.add(new ForensicCheck("QUALITY", "PASS", "9. Rasm sifati va aniqligi",
                        "Sifat yetarli (" + w + "×" + h + " px)"));
            }
        } else {
            long kb = Math.max(1, file.length() / 1024);
            checks.add(new ForensicCheck("QUALITY", "PASS", "9. Hujjat yaxlitligi", "PDF fayl hajmi: " + kb + " KB"));
        }

        int finalScore = Math.max(0, Math.min(hardScoreCap, Math.min(100, earnedScore)));
        return buildReport(finalScore, sha256, phash, qr.detected(), qr.content(), dom.status(),
                qrReplay, editorDetected, editorFound, exactDup || nearDup, dupId,
                whiteout.detected(), whiteout.regionCount(), ocrMatch.scoreContradicted(),
                ocrMatch.extractedSnippet(), elaMax, elaSpike, checks, redFlagsUz);
    }

    public TextCrossMatch crossCheckTextAgainstClaim(String rawText, Certificate cert) {
        if (rawText == null || rawText.trim().length() < 12) {
            return new TextCrossMatch(false, false, false, false, "", "");
        }
        String latinText = FuzzyMatcher.toUzbekLatinIfCyrillic(rawText);
        String upper = latinText.toUpperCase(Locale.ROOT);
        String snippet = latinText.replaceAll("\\s+", " ").trim();
        if (snippet.length() > 300) snippet = snippet.substring(0, 300) + "...";

        // 1. Name match (any surname/first-name token >= 4 chars with <=1 Levenshtein typo tolerance for OCR)
        boolean nameMatched = false;
        if (cert != null && cert.getStudentName() != null && !cert.getStudentName().isBlank()) {
            String[] wordsInText = upper.replaceAll("[^A-Z0-9\\s]", " ").split("\\s+");
            String[] studentTokens = FuzzyMatcher.toUzbekLatinIfCyrillic(cert.getStudentName())
                    .toUpperCase(Locale.ROOT).replaceAll("[^A-Z\\s]", " ").split("\\s+");
            LevenshteinDistance ld = LevenshteinDistance.getDefaultInstance();
            for (String stTok : studentTokens) {
                if (stTok.length() < 4) continue;
                if (upper.contains(stTok)) {
                    nameMatched = true;
                    break;
                }
                for (String w : wordsInText) {
                    if (Math.abs(w.length() - stTok.length()) <= 1 && w.length() >= 4) {
                        Integer d = ld.apply(stTok, w);
                        if (d != null && d <= 1) {
                            nameMatched = true;
                            break;
                        }
                    }
                }
                if (nameMatched) break;
            }
        }

        // 2. Score / Level cross-check & contradiction detection!
        String cat = cert != null && cert.getCategory() != null ? cert.getCategory().toUpperCase(Locale.ROOT) : "";
        String claimedScore = cert != null && cert.getScore() != null ? cert.getScore().trim().toUpperCase(Locale.ROOT) : "";
        String claimedTitle = cert != null && cert.getTitle() != null ? cert.getTitle().trim().toUpperCase(Locale.ROOT) : "";
        String claimedCombined = claimedScore + " " + claimedTitle;

        boolean scoreMatched = false;
        boolean scoreContradicted = false;
        String detectedScore = "";

        if ("CEFR".equals(cat) || claimedCombined.matches(".*\\b(A1|A2|B1|B2|C1|C2)\\b.*")) {
            Matcher claimM = Pattern.compile("\\b(A1|A2|B1|B2|C1|C2)\\b").matcher(claimedCombined);
            String claimedLevel = claimM.find() ? claimM.group(1) : "";
            Set<String> foundLevels = new LinkedHashSet<>();
            Matcher textM = Pattern.compile("\\b(A1|A2|B1|B2|C1|C2)\\b").matcher(upper);
            while (textM.find()) foundLevels.add(textM.group(1));

            if (!foundLevels.isEmpty()) {
                detectedScore = String.join("/", foundLevels);
                if (!claimedLevel.isEmpty()) {
                    if (foundLevels.contains(claimedLevel)) {
                        scoreMatched = true;
                        detectedScore = claimedLevel;
                    } else {
                        scoreContradicted = true;
                        detectedScore = foundLevels.iterator().next();
                    }
                }
            }
        } else if ("IELTS".equals(cat)) {
            Matcher claimM = Pattern.compile("\\b([4-9](?:\\.[05])?)\\b").matcher(claimedCombined);
            String claimedBand = claimM.find() ? claimM.group(1) : "";
            Set<String> foundBands = new LinkedHashSet<>();
            Matcher textM = Pattern.compile("(?:OVERALL|BAND|SCORE)[^0-9]{0,20}([4-9](?:\\.[05])?)").matcher(upper);
            while (textM.find()) foundBands.add(textM.group(1));
            if (!claimedBand.isEmpty()) {
                if (upper.contains(claimedBand)) {
                    scoreMatched = true;
                    detectedScore = claimedBand;
                } else if (!foundBands.isEmpty()) {
                    scoreContradicted = true;
                    detectedScore = foundBands.iterator().next();
                }
            }
        } else if ("SAT".equals(cat)) {
            Matcher claimM = Pattern.compile("\\b(1[0-6]\\d0|[4-9]\\d0)\\b").matcher(claimedCombined);
            String claimedSat = claimM.find() ? claimM.group(1) : "";
            if (!claimedSat.isEmpty() && upper.contains(claimedSat)) {
                scoreMatched = true;
                detectedScore = claimedSat;
            }
        } else if (!claimedScore.isEmpty() && !"-".equals(claimedScore) && claimedScore.length() >= 2) {
            if (upper.contains(claimedScore)) {
                scoreMatched = true;
                detectedScore = claimedScore;
            }
        }

        return new TextCrossMatch(true, nameMatched, scoreMatched, scoreContradicted, detectedScore, snippet);
    }

    /**
     * Detects amateur whiteout / flat brush smudging painted over natural textured/off-white document backgrounds.
     * Works even AFTER Telegram strips EXIF and recompresses JPEG!
     */
    public WhiteoutAnalysis detectWhiteoutSmudges(BufferedImage src) {
        try {
            int w = src.getWidth();
            int h = src.getHeight();
            if (w < 240 || h < 240) return new WhiteoutAnalysis(false, 0, 0, List.of());

            // Resize to standard analysis width (~800px) for consistent tile geometry
            BufferedImage img = src;
            double scale = 1.0;
            if (w > 900 || h > 1200) {
                scale = Math.min(900.0 / w, 1200.0 / h);
                int nw = Math.max(240, (int) (w * scale));
                int nh = Math.max(240, (int) (h * scale));
                img = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = img.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(src, 0, 0, nw, nh, null);
                g.dispose();
            }

            int iw = img.getWidth();
            int ih = img.getHeight();
            int tile = 24;
            int cols = iw / tile;
            int rows = ih / tile;
            if (cols < 6 || rows < 6) return new WhiteoutAnalysis(false, 0, 0, List.of());

            double[][] lumMean = new double[rows][cols];
            double[][] lumStd = new double[rows][cols];
            double[][] chromaDelta = new double[rows][cols]; // max(R,G,B) - min(R,G,B)

            List<Double> interiorPaperLums = new ArrayList<>();
            List<Double> interiorPaperStds = new ArrayList<>();
            List<Double> interiorPaperChromas = new ArrayList<>();

            int cMin = Math.max(1, (int) (cols * 0.12));
            int cMax = Math.min(cols - 2, (int) (cols * 0.88));
            int rMin = Math.max(1, (int) (rows * 0.12));
            int rMax = Math.min(rows - 2, (int) (rows * 0.88));

            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    int x0 = c * tile;
                    int y0 = r * tile;
                    double sumL = 0, sumL2 = 0, sumCh = 0;
                    int cnt = 0;
                    for (int y = y0; y < y0 + tile; y += 2) {
                        for (int x = x0; x < x0 + tile; x += 2) {
                            int rgb = img.getRGB(x, y);
                            int R = (rgb >> 16) & 0xFF;
                            int G = (rgb >> 8) & 0xFF;
                            int B = rgb & 0xFF;
                            double L = 0.299 * R + 0.587 * G + 0.114 * B;
                            int mx = Math.max(R, Math.max(G, B));
                            int mn = Math.min(R, Math.min(G, B));
                            sumL += L;
                            sumL2 += L * L;
                            sumCh += (mx - mn);
                            cnt++;
                        }
                    }
                    double mean = sumL / cnt;
                    double var = Math.max(0.0, (sumL2 / cnt) - mean * mean);
                    lumMean[r][c] = mean;
                    lumStd[r][c] = Math.sqrt(var);
                    chromaDelta[r][c] = sumCh / cnt;

                    if (r >= rMin && r <= rMax && c >= cMin && c <= cMax && mean > 190 && lumStd[r][c] < 18) {
                        interiorPaperLums.add(mean);
                        interiorPaperStds.add(lumStd[r][c]);
                        interiorPaperChromas.add(chromaDelta[r][c]);
                    }
                }
            }

            if (interiorPaperLums.size() < 12) return new WhiteoutAnalysis(false, 0, 0, List.of());
            Collections.sort(interiorPaperLums);
            Collections.sort(interiorPaperStds);
            Collections.sort(interiorPaperChromas);
            double bgLum = interiorPaperLums.get(interiorPaperLums.size() / 2);
            double bgStd = interiorPaperStds.get(interiorPaperStds.size() / 2);
            double bgChroma = interiorPaperChromas.get(interiorPaperChromas.size() / 2);

            boolean[][] flagged = new boolean[rows][cols];
            int flaggedCount = 0;

            for (int r = rMin; r <= rMax; r++) {
                for (int c = cMin; c <= cMax; c++) {
                    double m = lumMean[r][c];
                    double s = lumStd[r][c];
                    double ch = chromaDelta[r][c];

                    // Signal A: Pure flat whiteout brush (#FCFCFC-#FFFFFF) painted onto natural off-white/cream/grainy paper
                    boolean pureWhiteBrush = (m >= 251.5 && s < 1.35) && ((m - bgLum >= 5.5) || (bgChroma >= 5.0 && ch <= 1.2) || (bgStd >= 2.0 && s < 0.7));

                    // Signal B: Artificial zero-noise flat smudge patch inside a noisy/scanned photo (bgStd >= 2.4)
                    boolean flatEraserPatch = (bgStd >= 2.4 && s < 0.45 && m > 180);

                    if (pureWhiteBrush || flatEraserPatch) {
                        flagged[r][c] = true;
                        flaggedCount++;
                    }
                }
            }

            // Connected component clustering (ignore tiny isolated 1-2 tile specs; require >= 4 contiguous tiles)
            boolean[][] visited = new boolean[rows][cols];
            List<TamperRegion> regions = new ArrayList<>();
            int validSuspiciousTiles = 0;

            for (int r = rMin; r <= rMax; r++) {
                for (int c = cMin; c <= cMax; c++) {
                    if (!flagged[r][c] || visited[r][c]) continue;
                    Queue<int[]> q = new ArrayDeque<>();
                    q.add(new int[]{r, c});
                    visited[r][c] = true;
                    int minR = r, maxR = r, minC = c, maxC = c, size = 0;

                    while (!q.isEmpty()) {
                        int[] cur = q.poll();
                        size++;
                        minR = Math.min(minR, cur[0]);
                        maxR = Math.max(maxR, cur[0]);
                        minC = Math.min(minC, cur[1]);
                        maxC = Math.max(maxC, cur[1]);
                        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                        for (int[] d : dirs) {
                            int nr = cur[0] + d[0], nc = cur[1] + d[1];
                            if (nr >= rMin && nr <= rMax && nc >= cMin && nc <= cMax && flagged[nr][nc] && !visited[nr][nc]) {
                                visited[nr][nc] = true;
                                q.add(new int[]{nr, nc});
                            }
                        }
                    }

                    // A real whiteout/smudge covers >= 4 tiles (~2300 px^2) AND less than 55% of the interior (not a blank white page!)
                    int interiorTotal = (rMax - rMin + 1) * (cMax - cMin + 1);
                    if (size >= 4 && size < interiorTotal * 0.55) {
                        validSuspiciousTiles += size;
                        regions.add(new TamperRegion(
                                (int) (minC * tile / scale),
                                (int) (minR * tile / scale),
                                (int) ((maxC - minC + 1) * tile / scale),
                                (int) ((maxR - minR + 1) * tile / scale),
                                "Sun'iy bo'yalgan / o'chirilgan soha (Замазка)"
                        ));
                    }
                }
            }

            return new WhiteoutAnalysis(!regions.isEmpty(), validSuspiciousTiles, regions.size(), regions);
        } catch (Exception e) {
            return new WhiteoutAnalysis(false, 0, 0, List.of());
        }
    }

    public byte[] generateTamperMaskPng(String fileUrl) {
        File file = resolveUploadFile(fileUrl);
        if (file == null || !file.exists()) return null;
        try {
            BufferedImage orig = ImageIO.read(file);
            if (orig == null) return null;

            WhiteoutAnalysis wa = detectWhiteoutSmudges(orig);

            int w = orig.getWidth();
            int h = orig.getHeight();
            double scale = 1.0;
            if (w > 900 || h > 1100) {
                scale = Math.min(900.0 / w, 1100.0 / h);
            }
            int nw = Math.max(120, (int) (w * scale));
            int nh = Math.max(120, (int) (h * scale));

            BufferedImage out = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = out.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(orig, 0, 0, nw, nh, null);

            // Subtle dark overlay so crimson highlights pop dramatically
            g.setColor(new Color(8, 12, 24, 95));
            g.fillRect(0, 0, nw, nh);

            if (wa.detected()) {
                for (int i = 0; i < wa.regions().size(); i++) {
                    TamperRegion r = wa.regions().get(i);
                    int rx = (int) (r.x() * scale);
                    int ry = (int) (r.y() * scale);
                    int rw = Math.max(20, (int) (r.w() * scale));
                    int rh = Math.max(20, (int) (r.h() * scale));

                    g.setColor(new Color(244, 63, 94, 120));
                    g.fillRect(rx, ry, rw, rh);
                    g.setColor(new Color(255, 220, 60));
                    g.setStroke(new BasicStroke(3.0f));
                    g.drawRect(rx, ry, rw, rh);

                    String tag = "ZAMAZKA #" + (i + 1);
                    g.setFont(new Font("SansSerif", Font.BOLD, 13));
                    FontMetrics fm = g.getFontMetrics();
                    int tw = fm.stringWidth(tag) + 10;
                    int ty = Math.max(20, ry - 4);
                    g.setColor(new Color(220, 38, 38));
                    g.fillRect(rx, ty - 16, tw, 20);
                    g.setColor(Color.WHITE);
                    g.drawString(tag, rx + 5, ty - 2);
                }
            } else {
                // Clean green verification banner at top
                g.setColor(new Color(16, 185, 129, 210));
                g.fillRoundRect(16, 16, Math.min(nw - 32, 420), 34, 12, 12);
                g.setColor(Color.WHITE);
                g.setFont(new Font("SansSerif", Font.BOLD, 14));
                g.drawString("OK: Sun'iy oq bo'yash (zamazka) aniqlanmadi", 28, 38);
            }
            g.dispose();

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            ImageIO.write(out, "png", baos);
            return baos.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    public void applyReportToCertificate(Certificate c, ForensicReport rep) {
        if (c == null || rep == null) return;
        c.setQrDetected(rep.qrDetected());
        c.setQrContent(rep.qrContent());
        c.setFileSha256(rep.fileSha256());
        c.setImagePhash(rep.imagePhash());
        c.setTrustScore(rep.trustScore());
        c.setForensicVerdict(rep.verdict());
        c.setForensicSummary(rep.summaryUz());
        c.setForensicDetails(rep.checksJson());
    }

    public byte[] generateElaHeatmapPng(String fileUrl) {
        File file = resolveUploadFile(fileUrl);
        if (file == null || !file.exists()) return null;
        try {
            BufferedImage orig = ImageIO.read(file);
            if (orig == null) return null;

            int w = orig.getWidth();
            int h = orig.getHeight();
            if (w > 900 || h > 900) {
                double scale = Math.min(900.0 / w, 900.0 / h);
                int nw = Math.max(100, (int) (w * scale));
                int nh = Math.max(100, (int) (h * scale));
                BufferedImage scaled = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = scaled.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(orig, 0, 0, nw, nh, null);
                g.dispose();
                orig = scaled;
            } else if (orig.getType() != BufferedImage.TYPE_INT_RGB) {
                BufferedImage rgb = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = rgb.createGraphics();
                g.drawImage(orig, 0, 0, null);
                g.dispose();
                orig = rgb;
            }

            BufferedImage recomp = recompressJpeg(orig, 0.90f);
            if (recomp == null) return null;

            int rw = orig.getWidth();
            int rh = orig.getHeight();
            BufferedImage heatmap = new BufferedImage(rw, rh, BufferedImage.TYPE_INT_RGB);

            for (int y = 0; y < rh; y++) {
                for (int x = 0; x < rw; x++) {
                    int c1 = orig.getRGB(x, y);
                    int c2 = recomp.getRGB(x, y);
                    int dr = Math.abs(((c1 >> 16) & 0xFF) - ((c2 >> 16) & 0xFF));
                    int dg = Math.abs(((c1 >> 8) & 0xFF) - ((c2 >> 8) & 0xFF));
                    int db = Math.abs((c1 & 0xFF) - (c2 & 0xFF));
                    double diff = (dr + dg + db) / 3.0;
                    int intensity = (int) Math.min(255, Math.round(diff * 12.0));
                    heatmap.setRGB(x, y, thermalColor(intensity));
                }
            }

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            ImageIO.write(heatmap, "png", baos);
            return baos.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private String runTesseractOcr(File file) {
        try {
            // Single-threaded eng LSTM runs in ~1.0s on 1-vCPU VM and covers English + Uzbek Latin certificates cleanly
            return execTesseract(file, "eng");
        } catch (Exception e) {
            return "";
        }
    }

    private String execTesseract(File file, String langs) {
        try {
            ProcessBuilder pb = new ProcessBuilder("tesseract", file.getAbsolutePath(), "stdout", "-l", langs, "--psm", "6");
            pb.environment().put("OMP_THREAD_LIMIT", "1");
            pb.redirectErrorStream(false);
            Process p = pb.start();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (InputStream is = p.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) > 0 && baos.size() < 64 * 1024) {
                    baos.write(buf, 0, n);
                }
            }
            boolean finished = p.waitFor(6, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                return "";
            }
            if (p.exitValue() == 0) {
                return baos.toString(StandardCharsets.UTF_8);
            }
            return "";
        } catch (Exception e) {
            return "";
        }
    }

    private String extractPdfText(File file) {
        try (PDDocument doc = Loader.loadPDF(file)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setEndPage(3);
            return stripper.getText(doc);
        } catch (Exception e) {
            return "";
        }
    }

    private String extractPdfTextFromBytes(byte[] bytes) {
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setEndPage(3);
            return stripper.getText(doc);
        } catch (Exception e) {
            return "";
        }
    }

    private ForensicCheck verifyOfficialUrlLive(String url, Certificate cert) {
        try {
            URI uri = URI.create(url.trim());
            String host = uri.getHost();
            if (host == null || !isPublicSafeHost(host)) {
                return new ForensicCheck("LIVE_URL", "WARN", "8. Jonli rasmiy baza tekshiruvi",
                        "Xavfsizlik filtri tufayli manzilga avtomatik ulanilmadi");
            }
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(5))
                    .header("User-Agent", "Mozilla/5.0 (compatible; SergeliTIM-Verifier/2.2)")
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
            int code = resp.statusCode();
            if (code == 404 || code == 410) {
                return new ForensicCheck("LIVE_URL", "FAIL", "8. Jonli rasmiy baza tekshiruvi",
                        "Rasmiy server HTTP " + code + " qaytardi — ushbu havola bo'yicha sertifikat bazada mavjud emas!");
            }
            if (code >= 200 && code < 400) {
                byte[] bytes = resp.body() != null ? resp.body() : new byte[0];
                String contentType = resp.headers().firstValue("content-type").orElse("").toLowerCase(Locale.ROOT);
                boolean isOfficialPdf = contentType.contains("application/pdf")
                        || (bytes.length > 4 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F');

                String officialText;
                if (isOfficialPdf) {
                    officialText = extractPdfTextFromBytes(bytes);
                } else {
                    int len = Math.min(bytes.length, 256 * 1024);
                    officialText = new String(bytes, 0, len, StandardCharsets.UTF_8);
                }

                TextCrossMatch match = crossCheckTextAgainstClaim(officialText, cert);
                if (match.scoreContradicted()) {
                    return new ForensicCheck("LIVE_URL", "FAIL", "8. Jonli rasmiy baza tekshiruvi",
                            "QALBAKILASHTIRILGAN! Rasmiy server hujjatida natija «" + match.detectedScoreInText()
                                    + "», o'quvchi esa «" + safeStr(cert.getScore()) + "» deb ko'rsatgan!");
                }
                if (match.nameMatched() && match.scoreMatched()) {
                    return new ForensicCheck("LIVE_URL", "PASS", "8. Jonli rasmiy baza tekshiruvi",
                            "Rasmiy server (" + (isOfficialPdf ? "PDF" : "HTTP " + code) + ") 100% tasdiqladi: o'quvchi ismi va natijasi («" + match.detectedScoreInText() + "») rasmiy bazada mos keldi!");
                }
                if (match.nameMatched()) {
                    return new ForensicCheck("LIVE_URL", "PASS", "8. Jonli rasmiy baza tekshiruvi",
                            "Rasmiy server (" + (isOfficialPdf ? "PDF" : "HTTP " + code) + ") o'quvchi ismini tasdiqladi!");
                }
                return new ForensicCheck("LIVE_URL", "INFO", "8. Jonli rasmiy baza tekshiruvi",
                        "Rasmiy havola faol (HTTP " + code + "), dinamik/CAPTCHA sahifa — tugma orqali ochib solishtiring");
            }
            return new ForensicCheck("LIVE_URL", "INFO", "8. Jonli rasmiy baza tekshiruvi",
                    "Rasmiy server HTTP " + code + " qaytardi — havolani brauzerda tekshiring");
        } catch (Exception e) {
            return new ForensicCheck("LIVE_URL", "INFO", "8. Jonli rasmiy baza tekshiruvi",
                    "Rasmiy serverga tezkor ulanib bo'lmadi — havolani qo'lda ochib tekshiring");
        }
    }

    private int thermalColor(int v) {
        int r, g, b;
        if (v < 64) {
            r = (int) (v * 0.4);
            g = (int) (v * 0.6);
            b = 30 + v * 2;
        } else if (v < 140) {
            int t = v - 64;
            r = Math.min(255, 25 + t * 3);
            g = Math.min(255, 40 + (int) (t * 2.2));
            b = Math.max(0, 158 - t * 2);
        } else {
            int t = v - 140;
            r = 255;
            g = Math.min(255, 200 + t / 2);
            b = Math.min(255, t * 2);
        }
        return (r << 16) | (g << 8) | b;
    }

    private ForensicReport buildReport(int score, String sha256, String phash,
                                       boolean qrDetected, String qrContent, String qrDomStatus,
                                       boolean qrReplay, boolean editorDetected, String editorName,
                                       boolean dupDetected, Long dupId,
                                       boolean whiteoutDetected, int whiteoutRegions,
                                       boolean ocrScoreContradicted, String ocrSnippet,
                                       double elaMax, double elaSpike,
                                       List<ForensicCheck> checks, List<String> redFlagsUz) {
        String verdict;
        if (score >= 75) verdict = "ISHONCHLI";
        else if (score >= 45) verdict = "SHUBHALI";
        else verdict = "SOXTA_XAVFI";

        String summaryUz;
        if (redFlagsUz.isEmpty()) {
            summaryUz = "Zero-Trust tekshiruvdan o'tdi (" + score + "%): soxtalashtirish belgilari aniqlanmadi.";
        } else {
            summaryUz = String.join("; ", redFlagsUz) + ".";
        }

        String json = "[]";
        try {
            json = objectMapper.writeValueAsString(checks);
        } catch (Exception ignored) {}

        return new ForensicReport(score, verdict, summaryUz, sha256, phash,
                qrDetected, qrContent, qrDomStatus, qrReplay, editorDetected, editorName,
                dupDetected, dupId, whiteoutDetected, whiteoutRegions, ocrScoreContradicted,
                ocrSnippet, elaMax, elaSpike, checks, json);
    }

    private String safeStr(String s) {
        return s != null && !s.isBlank() ? s.trim() : "-";
    }

    private String resolveGeminiKey() {
        try {
            if (db != null) {
                String k = db.getSetting("gemini_api_key");
                if (k != null && !k.isBlank()) return k.trim();
            }
        } catch (Exception ignored) {}
        String env = System.getenv("GEMINI_API_KEY");
        return env != null ? env.trim() : "";
    }

    private ForensicCheck runGeminiVisionInspection(File file, Certificate cert, String apiKey) {
        try {
            byte[] imgBytes = Files.readAllBytes(file.toPath());
            String b64 = Base64.getEncoder().encodeToString(imgBytes);
            String lowerName = file.getName().toLowerCase(Locale.ROOT);
            String mime = lowerName.endsWith(".png") ? "image/png" : (lowerName.endsWith(".webp") ? "image/webp" : "image/jpeg");

            String prompt = "You are a strict forensic document authenticity examiner. Inspect this uploaded image.\n"
                    + "Student claimed: Name='" + safeStr(cert.getStudentName()) + "', Category='" + safeStr(cert.getCategory())
                    + "', Title='" + safeStr(cert.getTitle()) + "', Score='" + safeStr(cert.getScore()) + "'.\n"
                    + "Check ruthlessly:\n"
                    + "1. Is this actually a real academic/exam certificate (not a random screenshot, meme, or blank page)?\n"
                    + "2. Are there ANY visual signs of forgery, Photoshop/Canva editing, font mismatch, whiteout brush smudge, crooked text, altered score/level, fake seal/signature, or blurred/missing QR?\n"
                    + "3. Does the printed name and score/level match the student's claim?\n"
                    + "Reply ONLY with valid minified JSON (no markdown fences): "
                    + "{\"isCertificate\":true/false,\"tamperingDetected\":true/false,\"nameMatches\":true/false,\"scoreMatches\":true/false,\"reasonUz\":\"short clear Uzbek explanation\"}";

            Map<String, Object> payload = Map.of(
                    "contents", List.of(Map.of("parts", List.of(
                            Map.of("text", prompt),
                            Map.of("inline_data", Map.of("mime_type", mime, "data", b64))
                    ))),
                    "generationConfig", Map.of("temperature", 0.1, "responseMimeType", "application/json")
            );
            String jsonBody = objectMapper.writeValueAsString(payload);
            URI uri = URI.create("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=" + apiKey);
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(12))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) return null;

            JsonNode root = objectMapper.readTree(resp.body());
            String text = root.path("candidates").path(0).path("content").path("parts").path(0).path("text").asText("");
            text = text.replaceAll("(?s)^```json\\s*", "").replaceAll("(?s)```\\s*$", "").trim();
            if (text.isEmpty()) return null;

            JsonNode res = objectMapper.readTree(text);
            boolean isCert = res.path("isCertificate").asBoolean(true);
            boolean tampered = res.path("tamperingDetected").asBoolean(false);
            boolean nameOk = res.path("nameMatches").asBoolean(true);
            boolean scoreOk = res.path("scoreMatches").asBoolean(true);
            String reasonUz = res.path("reasonUz").asText("Vizual tekshiruv yakunlandi");

            if (!isCert) {
                return new ForensicCheck("AI_VISION", "FAIL", "10. AI Vision (Gemini) tahlili", "BU SERTIFIKAT EMAS: " + reasonUz);
            }
            if (tampered || !scoreOk || !nameOk) {
                return new ForensicCheck("AI_VISION", "FAIL", "10. AI Vision (Gemini) tahlili", reasonUz);
            }
            return new ForensicCheck("AI_VISION", "PASS", "10. AI Vision (Gemini) tahlili", "AI vizual tasdiqladi: " + reasonUz);
        } catch (Exception e) {
            return null;
        }
    }

    private boolean isPublicSafeHost(String host) {
        try {
            InetAddress[] addrs = InetAddress.getAllByName(host);
            if (addrs.length == 0) return false;
            for (InetAddress a : addrs) {
                if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                        || a.isSiteLocalAddress() || a.isMulticastAddress()) {
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String computeSha256(File file) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream is = Files.newInputStream(file.toPath())) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) md.update(buf, 0, n);
            }
            byte[] dig = md.digest();
            StringBuilder sb = new StringBuilder(64);
            for (byte b : dig) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private String computeDHash(BufferedImage src) {
        BufferedImage small = new BufferedImage(9, 8, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = small.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src, 0, 0, 9, 8, null);
        g.dispose();

        long hash = 0L;
        int bit = 0;
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                int left = small.getRaster().getSample(x, y, 0);
                int right = small.getRaster().getSample(x + 1, y, 0);
                if (left > right) hash |= (1L << bit);
                bit++;
            }
        }
        return String.format("%016x", hash);
    }

    private int hammingDistance(String hex1, String hex2) {
        try {
            long a = Long.parseUnsignedLong(hex1, 16);
            long b = Long.parseUnsignedLong(hex2, 16);
            return Long.bitCount(a ^ b);
        } catch (Exception e) {
            return 64;
        }
    }

    private String detectEditorMetadata(File file, boolean isPdf) {
        StringBuilder meta = new StringBuilder();
        if (isPdf) {
            try (PDDocument doc = Loader.loadPDF(file)) {
                PDDocumentInformation info = doc.getDocumentInformation();
                if (info != null) {
                    if (info.getProducer() != null) meta.append(info.getProducer()).append("\n");
                    if (info.getCreator() != null) meta.append(info.getCreator()).append("\n");
                    if (info.getAuthor() != null) meta.append(info.getAuthor()).append("\n");
                }
            } catch (Exception ignored) {}
        }
        try {
            long size = file.length();
            byte[] head;
            byte[] tail = new byte[0];
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                int headLen = (int) Math.min(size, 256 * 1024);
                head = new byte[headLen];
                raf.readFully(head);
                if (size > headLen) {
                    int tailLen = (int) Math.min(size - headLen, 64 * 1024);
                    raf.seek(size - tailLen);
                    tail = new byte[tailLen];
                    raf.readFully(tail);
                }
            }
            meta.append(new String(head, StandardCharsets.ISO_8859_1)).append("\n");
            meta.append(new String(tail, StandardCharsets.ISO_8859_1));
            String combined = meta.toString().toLowerCase(Locale.ROOT);
            for (Map.Entry<String, String> e : EDITOR_SIGNATURES.entrySet()) {
                if (combined.contains(e.getKey())) {
                    return e.getValue();
                }
            }
            return "";
        } catch (Exception e) {
            return "";
        }
    }

    private BufferedImage recompressJpeg(BufferedImage rgb, float quality) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
            if (!writers.hasNext()) return null;
            ImageWriter writer = writers.next();
            try (ImageOutputStream ios = ImageIO.createImageOutputStream(baos)) {
                writer.setOutput(ios);
                ImageWriteParam param = writer.getDefaultWriteParam();
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(quality);
                writer.write(null, new IIOImage(rgb, null, null), param);
            } finally {
                writer.dispose();
            }
            return ImageIO.read(new ByteArrayInputStream(baos.toByteArray()));
        } catch (Exception e) {
            return null;
        }
    }

    private double[] computeElaMetrics(BufferedImage orig) {
        try {
            int w = orig.getWidth();
            int h = orig.getHeight();
            BufferedImage rgb = orig;
            if (w > 1000 || h > 1000) {
                double scale = Math.min(1000.0 / w, 1000.0 / h);
                int nw = Math.max(80, (int) (w * scale));
                int nh = Math.max(80, (int) (h * scale));
                rgb = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = rgb.createGraphics();
                g.drawImage(orig, 0, 0, nw, nh, null);
                g.dispose();
            } else if (orig.getType() != BufferedImage.TYPE_INT_RGB) {
                rgb = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = rgb.createGraphics();
                g.drawImage(orig, 0, 0, null);
                g.dispose();
            }

            BufferedImage recomp = recompressJpeg(rgb, 0.90f);
            if (recomp == null) return new double[]{0.0, 1.0};

            int rw = rgb.getWidth();
            int rh = rgb.getHeight();
            int grid = 8;
            int bw = Math.max(1, rw / grid);
            int bh = Math.max(1, rh / grid);
            List<Double> blockMeans = new ArrayList<>(grid * grid);

            for (int gy = 0; gy < grid; gy++) {
                for (int gx = 0; gx < grid; gx++) {
                    int x0 = gx * bw;
                    int y0 = gy * bh;
                    int x1 = (gx == grid - 1) ? rw : Math.min(rw, x0 + bw);
                    int y1 = (gy == grid - 1) ? rh : Math.min(rh, y0 + bh);
                    double sum = 0;
                    int count = 0;
                    for (int y = y0; y < y1; y += 2) {
                        for (int x = x0; x < x1; x += 2) {
                            int c1 = rgb.getRGB(x, y);
                            int c2 = recomp.getRGB(x, y);
                            int dr = Math.abs(((c1 >> 16) & 0xFF) - ((c2 >> 16) & 0xFF));
                            int dg = Math.abs(((c1 >> 8) & 0xFF) - ((c2 >> 8) & 0xFF));
                            int db = Math.abs((c1 & 0xFF) - (c2 & 0xFF));
                            sum += (dr + dg + db) / 3.0;
                            count++;
                        }
                    }
                    if (count > 0) blockMeans.add(sum / count);
                }
            }
            if (blockMeans.isEmpty()) return new double[]{0.0, 1.0};
            Collections.sort(blockMeans);
            double median = blockMeans.get(blockMeans.size() / 2);
            double maxVal = blockMeans.get(blockMeans.size() - 1);
            double ratio = maxVal / Math.max(1.5, median);
            return new double[]{maxVal, ratio};
        } catch (Exception e) {
            return new double[]{0.0, 1.0};
        }
    }
}
