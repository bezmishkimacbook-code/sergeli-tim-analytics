package uz.sergelitim.analytics.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import uz.sergelitim.analytics.model.Certificate;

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

@Service
public class CertificateForensicsService {

    @Value("${app.upload.dir:uploads}")
    private String uploadDir;

    private final QrScannerService qrScannerService;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public record ForensicCheck(String layer, String status, String title, String detail) {}

    public record QrDomainClassification(String status, String host, String labelUz) {}

    public record ForensicReport(
            int trustScore,
            String verdict,
            String summaryUz,
            String fileSha256,
            String imagePhash,
            boolean qrDetected,
            String qrContent,
            String qrDomainStatus,
            boolean editorDetected,
            String editorName,
            boolean duplicateDetected,
            Long duplicateOfCertId,
            double elaMaxBlock,
            double elaSpikeRatio,
            List<ForensicCheck> checks,
            String checksJson
    ) {}

    private static final List<String> OFFICIAL_DOMAINS = List.of(
            // Uzbekistan national / government / DTM / UZBMB / CEFR
            "my.gov.uz", "uzbmb.uz", "dtm.uz", "gov.uz", "edu.uz", "lex.uz", "uzedu.uz", "piima.uz",
            // IELTS / English
            "ielts.org", "britishcouncil.org", "idp.com", "cambridgeenglish.org", "ieltsessentials.com",
            "ets.org", "duolingo.com",
            // SAT / AP
            "collegeboard.org",
            // IT & International courses/certifications
            "coursera.org", "credly.com", "udemy.com", "certiport.com", "microsoft.com",
            "google.com", "cloudskillsboost.google", "aws.amazon.com", "cisco.com", "oracle.com",
            "it-park.uz", "uzbekcoders.uz", "one-million.uz", "astral.uz", "edx.org", "udacity.com",
            "kaggle.com", "freecodecamp.org", "hackerrank.com", "codeforces.com", "github.com",
            // Olympiads & Foreign languages
            "olympiad.uz", "goethe.de", "delfdalf.fr", "topik.go.kr", "jlpt.jp", "sergelitim.uz"
    );

    private static final List<String> SUSPICIOUS_DOMAINS = List.of(
            "bit.ly", "tinyurl.com", "t.co", "rb.gy", "is.gd", "cutt.ly", "shorturl.at",
            "t.me", "telegram.me", "instagram.com", "tiktok.com", "youtube.com", "youtu.be", "vk.com"
    );

    private static final Map<String, String> EDITOR_SIGNATURES = new LinkedHashMap<>();
    static {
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
        EDITOR_SIGNATURES.put("midjourney", "Midjourney AI");
        EDITOR_SIGNATURES.put("dall-e", "DALL-E AI");
        EDITOR_SIGNATURES.put("stable diffusion", "Stable Diffusion AI");
    }

    public CertificateForensicsService(QrScannerService qrScannerService) {
        this.qrScannerService = qrScannerService;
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
        int score = 85;

        File file = resolveUploadFile(cert.getFileUrl());
        if (file == null || !file.exists() || !file.isFile()) {
            checks.add(new ForensicCheck("FILE", "FAIL", "Fayl mavjudligi", "Sertifikat rasmi yoki PDF fayli biriktirilmagan"));
            redFlagsUz.add("Sertifikat fayli biriktirilmagan");
            return buildReport(15, "", "", false, "", "MISSING", false, "", false, null, 0, 0, checks, redFlagsUz);
        }

        // LAYER 1: Cryptographic SHA-256 Exact Duplicate Check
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
            score -= 40;
            String msg = "Aynan bir xil fayl (SHA-256) bazada mavjud: ID #" + dupId + " — " + dupOwner;
            checks.add(new ForensicCheck("SHA256", "FAIL", "1. Dublikat fayl (SHA-256)", msg));
            redFlagsUz.add("Dublikat fayl (ID #" + dupId + " bilan aynan bir xil)");
        } else {
            checks.add(new ForensicCheck("SHA256", "PASS", "1. Dublikat fayl (SHA-256)", "Noyob fayl — bazada aynan nusxasi yo'q"));
        }

        boolean isPdf = file.getName().toLowerCase(Locale.ROOT).endsWith(".pdf");
        BufferedImage img = null;
        if (!isPdf) {
            try { img = ImageIO.read(file); } catch (Exception ignored) {}
        }

        // LAYER 2: Perceptual 64-bit dHash Visual Similarity Check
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
                score -= 30;
                String msg = "Vizual o'xshashlik " + similarityPct + "% (ID #" + dupId + " — " + dupOwner + "). Boshqa o'quvchi sertifikatidan tahrirlangan bo'lishi mumkin!";
                checks.add(new ForensicCheck("PHASH", "FAIL", "2. Vizual nusxa (Perceptual dHash)", msg));
                redFlagsUz.add("Boshqa sertifikatga " + similarityPct + "% o'xshash (ID #" + dupId + ")");
            }
        }
        if (!nearDup) {
            checks.add(new ForensicCheck("PHASH", img != null ? "PASS" : "INFO", "2. Vizual nusxa (Perceptual dHash)",
                    img != null ? "Boshqa sertifikatlar bilan vizual takrorlanish topilmadi" : "PDF hujjat (vizual pHash faqat rasmlar uchun)"));
        }

        // LAYER 3: EXIF / XMP / PNG / PDF Editor Metadata Forensics
        String editorFound = detectEditorMetadata(file);
        boolean editorDetected = !editorFound.isEmpty();
        if (editorDetected) {
            score -= 35;
            checks.add(new ForensicCheck("METADATA", "FAIL", "3. Grafik muharrir (Metadata)",
                    "Fayl ichida tahrirlovchi dastur izi topildi: " + editorFound + " — sertifikat tahrirlangan bo'lishi mumkin!"));
            redFlagsUz.add("Grafik muharrir izi aniqlandi (" + editorFound + ")");
        } else {
            checks.add(new ForensicCheck("METADATA", "PASS", "3. Grafik muharrir (Metadata)",
                    "Photoshop, Canva, PicsArt kabi tahrirlovchi dastur izlari aniqlanmadi"));
        }

        // LAYER 4: Error Level Analysis (ELA) — Pixel Tampering Detection
        double elaMax = 0.0;
        double elaSpike = 0.0;
        if (img != null) {
            double[] elaMetrics = computeElaMetrics(img);
            elaMax = Math.round(elaMetrics[0] * 10.0) / 10.0;
            elaSpike = Math.round(elaMetrics[1] * 10.0) / 10.0;
            if (elaMax >= 16.0 && elaSpike >= 4.5) {
                score -= 22;
                checks.add(new ForensicCheck("ELA", "FAIL", "4. Piksellar tahlili (ELA)",
                        "Yuqori mahalliy tahrirlash anomaliyasi aniqlandi (max=" + elaMax + ", koeffitsiyent=" + elaSpike + "x) — matn yoki ball ustidan yozilgan bo'lishi mumkin. ELA xaritasini ochib ko'ring!"));
                redFlagsUz.add("ELA piksel tahrirlash anomaliyasi yuqori (" + elaSpike + "x)");
            } else if (elaMax >= 11.0 && elaSpike >= 3.4) {
                score -= 10;
                checks.add(new ForensicCheck("ELA", "WARN", "4. Piksellar tahlili (ELA)",
                        "O'rtacha mahalliy siqilish farqi kuzatildi (max=" + elaMax + ", " + elaSpike + "x) — ELA xaritasini ko'zdan kechiring"));
            } else {
                checks.add(new ForensicCheck("ELA", "PASS", "4. Piksellar tahlili (ELA)",
                        "Piksellar siqilish darajasi tabiiy va bir tekis (max=" + elaMax + ", " + elaSpike + "x)"));
            }
        } else {
            checks.add(new ForensicCheck("ELA", "INFO", "4. Piksellar tahlili (ELA)", "PDF fayl — piksel ELA tahlili rasmlarga qo'llaniladi"));
        }

        // LAYER 5: ZXing Multi-Pass QR Scan + Official Domain Whitelist
        QrScannerService.QrScanResult qr = isPdf
                ? new QrScannerService.QrScanResult(cert.isQrDetected(), cert.getQrContent() != null ? cert.getQrContent() : "")
                : qrScannerService.scanFile(file);
        QrDomainClassification dom = classifyQrDomain(qr.detected() ? qr.content() : "");
        if (!qr.detected()) {
            score -= 30;
            checks.add(new ForensicCheck("QR", "FAIL", "5. QR-kod va rasmiy domen",
                    "Rasmda QR-kod topilmadi! Haqiqiy sertifikatlarda (CEFR/DTM/IELTS/IT) tekshirish QR-kodi bo'lishi kerak."));
            redFlagsUz.add("QR-kod rasmda ko'rinmagan");
        } else if ("OFFICIAL".equals(dom.status())) {
            score += 12;
            checks.add(new ForensicCheck("QR", "PASS", "5. QR-kod va rasmiy domen", dom.labelUz()));
        } else if ("SUSPICIOUS".equals(dom.status())) {
            score -= 30;
            checks.add(new ForensicCheck("QR", "FAIL", "5. QR-kod va rasmiy domen", dom.labelUz() + " — soxta havola xavfi!"));
            redFlagsUz.add("QR-kod shubhali havolaga olib boradi (" + dom.host() + ")");
        } else if ("UNTRUSTED".equals(dom.status())) {
            score -= 15;
            checks.add(new ForensicCheck("QR", "WARN", "5. QR-kod va rasmiy domen", dom.labelUz() + " — rasmiy ro'yxatda yo'q, havolani ochib tekshiring"));
        } else {
            score -= 10;
            checks.add(new ForensicCheck("QR", "WARN", "5. QR-kod va rasmiy domen", dom.labelUz()));
        }

        // LAYER 6: SSRF-Safe Live Official Verification URL Check
        if (allowNetworkCheck && qr.detected() && "OFFICIAL".equals(dom.status())
                && qr.content().toLowerCase(Locale.ROOT).startsWith("https://")) {
            ForensicCheck liveCheck = verifyOfficialUrlLive(qr.content(), cert);
            checks.add(liveCheck);
            if ("PASS".equals(liveCheck.status())) {
                score += 8;
            } else if ("FAIL".equals(liveCheck.status())) {
                score -= 35;
                redFlagsUz.add("Rasmiy saytda sertifikat topilmadi (HTTP 404/yaroqsiz)");
            }
        } else {
            String reason = !qr.detected()
                    ? "QR-kod yo'qligi sababli jonli server tekshiruvi o'tkazilmadi"
                    : ("OFFICIAL".equals(dom.status())
                        ? "Rasmiy havola aniqlandi (jonli tekshirish tayyor)"
                        : "Faqat rasmiy tasdiqlangan domenlar jonli tekshiriladi");
            checks.add(new ForensicCheck("LIVE_URL", "INFO", "6. Jonli rasmiy baza tekshiruvi", reason));
        }

        // LAYER 7: Resolution & Document Geometry Check
        if (img != null) {
            int w = img.getWidth();
            int h = img.getHeight();
            int minDim = Math.min(w, h);
            if (minDim < 350) {
                score -= 15;
                checks.add(new ForensicCheck("QUALITY", "WARN", "7. Rasm sifati va o'lchami",
                        "Juda past sifatli rasm (" + w + "×" + h + " px) — tahrir izlarini yashirish uchun kichraytirilgan bo'lishi mumkin"));
                redFlagsUz.add("Rasm o'lchami juda past (" + w + "×" + h + " px)");
            } else {
                checks.add(new ForensicCheck("QUALITY", "PASS", "7. Rasm sifati va o'lchami",
                        "Tekshiruv uchun yetarli rasm aniqligi (" + w + "×" + h + " px)"));
            }
        } else {
            long kb = Math.max(1, file.length() / 1024);
            checks.add(new ForensicCheck("QUALITY", "PASS", "7. Fayl hajmi va yaxlitligi", "Hujjat hajmi: " + kb + " KB"));
        }

        int finalScore = Math.max(0, Math.min(100, score));
        return buildReport(finalScore, sha256, phash, qr.detected(), qr.content(), dom.status(),
                editorDetected, editorFound, exactDup || nearDup, dupId, elaMax, elaSpike, checks, redFlagsUz);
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

            // Cap heatmap dimension to 900px max for fast crisp rendering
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
                    // Amplify x12 for thermal visual contrast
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

    private int thermalColor(int v) {
        // Dark indigo (0) -> Cyan/Blue (85) -> Amber/Orange (170) -> Bright White-Red (255)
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
                                       boolean editorDetected, String editorName,
                                       boolean dupDetected, Long dupId,
                                       double elaMax, double elaSpike,
                                       List<ForensicCheck> checks, List<String> redFlagsUz) {
        String verdict;
        if (score >= 75) verdict = "ISHONCHLI";
        else if (score >= 45) verdict = "SHUBHALI";
        else verdict = "SOXTA_XAVFI";

        String summaryUz;
        if (redFlagsUz.isEmpty()) {
            summaryUz = "Barcha 7 bosqichli tekshiruv muvaffaqiyatli o'tdi — soxtalashtirish belgilari aniqlanmadi.";
        } else {
            summaryUz = String.join("; ", redFlagsUz) + ".";
        }

        String json = "[]";
        try {
            json = objectMapper.writeValueAsString(checks);
        } catch (Exception ignored) {}

        return new ForensicReport(score, verdict, summaryUz, sha256, phash,
                qrDetected, qrContent, qrDomStatus, editorDetected, editorName,
                dupDetected, dupId, elaMax, elaSpike, checks, json);
    }

    private ForensicCheck verifyOfficialUrlLive(String url, Certificate cert) {
        try {
            URI uri = URI.create(url.trim());
            String host = uri.getHost();
            if (host == null || !isPublicSafeHost(host)) {
                return new ForensicCheck("LIVE_URL", "WARN", "6. Jonli rasmiy baza tekshiruvi",
                        "Xavfsizlik filtri tufayli manzilga avtomatik ulanilmadi");
            }
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(4))
                    .header("User-Agent", "Mozilla/5.0 (compatible; SergeliTIM-Verifier/2.1)")
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
            int code = resp.statusCode();
            if (code == 404 || code == 410) {
                return new ForensicCheck("LIVE_URL", "FAIL", "6. Jonli rasmiy baza tekshiruvi",
                        "Rasmiy server HTTP " + code + " qaytardi — ushbu havola bo'yicha sertifikat topilmadi!");
            }
            if (code >= 200 && code < 400) {
                byte[] bytes = resp.body() != null ? resp.body() : new byte[0];
                int len = Math.min(bytes.length, 256 * 1024);
                String bodyLower = new String(bytes, 0, len, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                boolean nameHit = false;
                if (cert.getStudentName() != null) {
                    for (String tok : cert.getStudentName().toLowerCase(Locale.ROOT).split("\\s+")) {
                        if (tok.length() >= 4 && bodyLower.contains(tok)) {
                            nameHit = true;
                            break;
                        }
                    }
                }
                boolean scoreHit = cert.getScore() != null && cert.getScore().length() >= 2
                        && !"-".equals(cert.getScore())
                        && bodyLower.contains(cert.getScore().toLowerCase(Locale.ROOT));

                if (nameHit && scoreHit) {
                    return new ForensicCheck("LIVE_URL", "PASS", "6. Jonli rasmiy baza tekshiruvi",
                            "Rasmiy sayt tasdiqladi (HTTP " + code + "): o'quvchi ismi va natijasi rasmiy sahifada topildi!");
                } else if (nameHit) {
                    return new ForensicCheck("LIVE_URL", "PASS", "6. Jonli rasmiy baza tekshiruvi",
                            "Rasmiy sayt tasdiqladi (HTTP " + code + "): o'quvchi ismi rasmiy sahifada mos keldi!");
                } else {
                    return new ForensicCheck("LIVE_URL", "INFO", "6. Jonli rasmiy baza tekshiruvi",
                            "Rasmiy havola faol (HTTP " + code + "), lekin dinamik sahifa — tugma orqali ochib solishtiring");
                }
            }
            return new ForensicCheck("LIVE_URL", "INFO", "6. Jonli rasmiy baza tekshiruvi",
                    "Rasmiy server HTTP " + code + " qaytardi — havolani brauzerda tekshiring");
        } catch (Exception e) {
            return new ForensicCheck("LIVE_URL", "INFO", "6. Jonli rasmiy baza tekshiruvi",
                    "Rasmiy serverga tezkor ulanib bo'lmadi — havolani qo'lda ochib tekshiring");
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
        // 9x8 grayscale difference hash -> 64 bits -> 16 hex chars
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
                if (left > right) {
                    hash |= (1L << bit);
                }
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

    private String detectEditorMetadata(File file) {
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
            String combined = (new String(head, StandardCharsets.ISO_8859_1)
                    + "\n" + new String(tail, StandardCharsets.ISO_8859_1)).toLowerCase(Locale.ROOT);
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
