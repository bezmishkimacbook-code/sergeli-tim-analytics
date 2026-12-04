package uz.sergelitim.analytics.service;

import com.pengrad.telegrambot.TelegramBot;
import com.pengrad.telegrambot.UpdatesListener;
import com.pengrad.telegrambot.model.BotCommand;
import com.pengrad.telegrambot.model.CallbackQuery;
import com.pengrad.telegrambot.model.Document;
import com.pengrad.telegrambot.model.File;
import com.pengrad.telegrambot.model.PhotoSize;
import com.pengrad.telegrambot.model.Update;
import com.pengrad.telegrambot.model.request.*;
import com.pengrad.telegrambot.request.AnswerCallbackQuery;
import com.pengrad.telegrambot.request.DeleteWebhook;
import com.pengrad.telegrambot.request.GetFile;
import com.pengrad.telegrambot.request.GetUpdates;
import com.pengrad.telegrambot.request.SendMessage;
import com.pengrad.telegrambot.request.SendPhoto;
import com.pengrad.telegrambot.request.SetMyCommands;
import com.pengrad.telegrambot.response.GetFileResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import uz.sergelitim.analytics.model.Certificate;
import uz.sergelitim.analytics.model.SchoolClass;
import uz.sergelitim.analytics.model.Student;
import uz.sergelitim.analytics.util.FuzzyMatcher;

import jakarta.annotation.PostConstruct;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import uz.sergelitim.analytics.repository.DatabaseService;

@Service
public class TelegramBotService {

    @Value("${telegram.bot.token}")
    private String botToken;

    @Value("${telegram.bot.username}")
    private String botUsername;

    @Value("${app.upload.dir:uploads}")
    private String uploadDir;

    private final ClassService classService;
    private final StudentService studentService;
    private final CertificateService certificateService;
    private final DatabaseService db;
    private final QrScannerService qrScannerService;
    private final CertificateForensicsService forensicsService;

    private TelegramBot bot;

    // Session state for interactive wizard (chatId -> state)
    private final Map<Long, UserSession> sessions = new ConcurrentHashMap<>();
    private final Map<Long, List<Long>> lastCertsPerUser = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, SchoolClass> boundClassByChat = new ConcurrentHashMap<>();
    private final Map<Long, SchoolClass> lastWizardClassByChat = new ConcurrentHashMap<>();
    private final Map<Long, Student> lastWizardStudentByChat = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, ScheduledFuture<?>> collectPromptDebouncers = new ConcurrentHashMap<>();
    private final Set<Long> cancelKbActiveChats = ConcurrentHashMap.newKeySet();

    private static class PendingClassRetry {
        String text;
        List<String> fileUrls;
        String sender;
        long updatedAt = System.currentTimeMillis();
    }
    private final Map<Long, PendingClassRetry> pendingClassRetryByChat = new ConcurrentHashMap<>();

    /**
     * Converts lightweight markdown (**bold**, *italic*, `code`) into safe Telegram HTML
     * so underscores in usernames (@Sergeli_TIM_Analitika_bot), class codes (10-04_T), and apostrophes NEVER break formatting.
     */
    public static String markdownToTelegramHtml(String text) {
        if (text == null || text.isEmpty()) return "";
        String escaped = text
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");

        // Protect inline `code` spans first so ** or * inside code aren't touched
        List<String> codeTokens = new ArrayList<>();
        java.util.regex.Matcher cm = java.util.regex.Pattern.compile("`([^`\\n]+)`").matcher(escaped);
        StringBuffer sbCode = new StringBuffer();
        while (cm.find()) {
            int idx = codeTokens.size();
            codeTokens.add("<code>" + cm.group(1) + "</code>");
            cm.appendReplacement(sbCode, "§§CODE" + idx + "§§");
        }
        cm.appendTail(sbCode);
        String out = sbCode.toString();

        // **bold** -> <b>bold</b>
        out = out.replaceAll("\\*\\*([^*\\n]+?)\\*\\*", "<b>$1</b>");
        // *italic* -> <i>italic</i> (only matched pairs on same line, not bullet asterisks)
        out = out.replaceAll("(?<![\\w*])\\*([^\\s*][^*\\n]*?[^\\s*]|[^\\s*])\\*(?![\\w*])", "<i>$1</i>");

        for (int i = 0; i < codeTokens.size(); i++) {
            out = out.replace("§§CODE" + i + "§§", codeTokens.get(i));
        }
        return out;
    }

    // Safe message sender: chunks > 3800 chars, renders crisp Telegram HTML (tap-to-copy <code>, never breaks on '_'), falls back cleanly to plain text
    private void sendMd(long chatId, String text, Keyboard replyMarkup) {
        if (bot == null || text == null || text.isEmpty()) return;
        if (replyMarkup instanceof ReplyKeyboardMarkup) {
            if (isCancelKeyboardMarkup((ReplyKeyboardMarkup) replyMarkup)) {
                cancelKbActiveChats.add(chatId);
            } else {
                cancelKbActiveChats.remove(chatId);
            }
        }
        List<String> chunks = splitTelegramMessage(text, 3800);
        for (int i = 0; i < chunks.size(); i++) {
            String chunk = chunks.get(i);
            Keyboard kb = (i == chunks.size() - 1) ? replyMarkup : null;
            String htmlText = markdownToTelegramHtml(chunk);
            SendMessage req = new SendMessage(chatId, htmlText).parseMode(ParseMode.HTML);
            if (kb != null) req.replyMarkup(kb);
            var resp = bot.execute(req);
            if (resp == null || !resp.isOk()) {
                String plain = chunk.replace("**", "").replace("`", "");
                SendMessage fallback = new SendMessage(chatId, plain);
                if (kb != null) fallback.replyMarkup(kb);
                bot.execute(fallback);
            }
        }
    }

    private boolean isCancelKeyboardMarkup(ReplyKeyboardMarkup kb) {
        // Simple marker check: cancel keyboard is only created via getCancelKeyboard()
        return kb == cancelKeyboardSingleton;
    }

    private void restoreMainMenuIfCancelActive(long chatId) {
        if (bot != null && cancelKbActiveChats.remove(chatId)) {
            bot.execute(new SendMessage(chatId, "👇 Asosiy menyu tayyor:").replyMarkup(getMainMenuKeyboard()));
        }
    }

    private List<String> splitTelegramMessage(String text, int maxLen) {
        if (text.length() <= maxLen) return List.of(text);
        List<String> chunks = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        StringBuilder cur = new StringBuilder();
        for (String line : lines) {
            if (cur.length() + line.length() + 1 > maxLen) {
                if (cur.length() > 0) {
                    chunks.add(cur.toString());
                    cur.setLength(0);
                }
                while (line.length() > maxLen) {
                    chunks.add(line.substring(0, maxLen));
                    line = line.substring(maxLen);
                }
            }
            if (cur.length() > 0) cur.append("\n");
            cur.append(line);
        }
        if (cur.length() > 0) chunks.add(cur.toString());
        return chunks;
    }

    private void sendMd(long chatId, String text) {
        sendMd(chatId, text, null);
    }

    // Multi-photo album buffering and sessions
    private static class MediaGroupBuffer {
        String mediaGroupId;
        long chatId;
        String sender;
        String caption;
        List<Update> updates = new ArrayList<>();
        ScheduledFuture<?> debounceFuture;
    }
    private final ConcurrentHashMap<String, MediaGroupBuffer> mediaGroupBuffers = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final ExecutorService workerPool = Executors.newVirtualThreadPerTaskExecutor();

    public static class MultiPhotoSession {
        public long chatId;
        public String sender;
        public List<String> fileUrls = Collections.synchronizedList(new ArrayList<>());
        public List<Long> savedCertIds = Collections.synchronizedList(new ArrayList<>());
        public int currentIndex = 0;
        public String mode = "COLLECTING"; // "COLLECTING", "ONE_STUDENT", "EACH_STUDENT"
        public Student selectedStudent;    // Optional clicked student in ONE_STUDENT or EACH_STUDENT mode
        public SchoolClass selectedClass;  // Optional class for selectedStudent
        public long updatedAt = System.currentTimeMillis();
    }
    private final Map<Long, MultiPhotoSession> multiPhotoSessions = new ConcurrentHashMap<>();

    MultiPhotoSession getMultiPhotoSessionForTest(long chatId) {
        return multiPhotoSessions.get(chatId);
    }

    public static class PendingTextSession {
        public String text;
        public String sender;
        public long updatedAt = System.currentTimeMillis();
    }
    private final Map<Long, PendingTextSession> pendingTextSessions = new ConcurrentHashMap<>();

    public static class ParsedCertInfo {
        public boolean valid = false;
        public SchoolClass schoolClass;
        public Student student;
        public String certTitle = "Sertifikat";
        public String score = "-";
        public String category = "BOSHQA";
        public String issuer = "Sergeli TIM";
        public String errorMsg;
    }

    public TelegramBotService(ClassService classService,
                              StudentService studentService,
                              CertificateService certificateService,
                              DatabaseService db,
                              QrScannerService qrScannerService,
                              CertificateForensicsService forensicsService) {
        this.classService = classService;
        this.studentService = studentService;
        this.certificateService = certificateService;
        this.db = db;
        this.qrScannerService = qrScannerService;
        this.forensicsService = forensicsService;
    }

    private void prepareBotSubmittedCert(Certificate c, long chatId) {
        c.setVerified(false);
        c.setStatus("KUTILMOQDA");
        c.setSubmittedChatId(chatId);
        if (c.getFileUrl() != null && !c.getFileUrl().isBlank()) {
            try {
                List<Certificate> existing = certificateService.getAllCertificates();
                CertificateForensicsService.ForensicReport rep = forensicsService.analyzeCertificate(c, existing, true);
                forensicsService.applyReportToCertificate(c, rep);
            } catch (Exception e) {
                QrScannerService.QrScanResult qr = qrScannerService.scanFromUploadUrl(c.getFileUrl());
                c.setQrDetected(qr.detected());
                c.setQrContent(qr.content());
            }
        } else {
            c.setQrDetected(false);
            c.setQrContent("");
        }
    }

    public void notifyCertReview(Certificate cert) {
        if (bot == null || cert == null || cert.getSubmittedChatId() == null) return;
        long chatId = cert.getSubmittedChatId();
        String st = cert.getStatus() != null ? cert.getStatus().toUpperCase(Locale.ROOT) : "";
        String studentName = cert.getStudentName() != null ? cert.getStudentName() : "O'quvchi";
        String cls = cert.getClassCode() != null ? cert.getClassCode() : "-";
        String title = cert.getTitle() != null ? cert.getTitle() : "Sertifikat";
        String score = (cert.getScore() != null && !cert.getScore().isBlank() && !"-".equals(cert.getScore()))
                ? " (" + cert.getScore() + ")" : "";
        String note = (cert.getReviewNote() != null && !cert.getReviewNote().isBlank())
                ? cert.getReviewNote().trim() : "";

        if ("TASDIQLANGAN".equals(st)) {
            String noteLine = !note.isEmpty() ? "\n• **Izoh:** " + note : "";
            String msg = String.format("""
                ✅ **Sertifikatingiz TASDIQLANDI!**

                • **O'quvchi:** %s (%s)
                • **Sertifikat:** %s%s%s
                • **Holati:** Rasmiy reyting va hisobotlarga qo'shildi 🏆
                """, studentName, cls, title, score, noteLine);
            sendMd(chatId, msg);
        } else if ("RAD_ETILGAN".equals(st)) {
            String reason = !note.isEmpty() ? note : "Ma'lumotlar yoki QR-kod tasdiqlanmadi.";
            String msg = String.format("""
                ❌ **Sertifikatingiz RAD ETILDI!**

                • **O'quvchi:** %s (%s)
                • **Sertifikat:** %s%s
                • **Izoh (Sabab):** %s

                💡 *Iltimos, haqiqiy va QR-kodi tiniq ko'rinadigan sertifikat rasmini qayta yuboring.*
                """, studentName, cls, title, score, reason);
            sendMd(chatId, msg);
        }
    }

    public static class UserSession {
        public String step; // AWAIT_CLASS, AWAIT_STUDENT, AWAIT_CATEGORY, AWAIT_TITLE, AWAIT_SCORE, AWAIT_PHOTO, AWAIT_STUDENT_PHOTO
        public SchoolClass schoolClass;
        public Student student;
        public String category;
        public String title;
        public String score;
        public String mode; // "CERT" or "STUDENT_PHOTO"
    }

    @PostConstruct
    public void start() {
        if (botToken == null || botToken.isBlank()) {
            System.err.println("Telegram bot token is not configured.");
            return;
        }

        try {
            bot = new TelegramBot(botToken);
            // Clear any stale webhook & explicitly subscribe to callback_query + message + edited_message!
            try {
                bot.execute(new DeleteWebhook().dropPendingUpdates(false));
            } catch (Exception ignored) {}

            GetUpdates updatesRequest = new GetUpdates()
                    .limit(100)
                    .timeout(30)
                    .allowedUpdates("message", "callback_query", "edited_message");

            bot.setUpdatesListener(updates -> {
                for (Update u : updates) {
                    try {
                        handleUpdate(u);
                    } catch (Exception e) {
                        System.err.println("Telegram update error: " + e.getMessage());
                        e.printStackTrace();
                    }
                }
                return UpdatesListener.CONFIRMED_UPDATES_ALL;
            }, e -> {
                System.err.println("Telegram bot update listener error: " + e.getMessage());
            }, updatesRequest);
            loadBoundClasses();
            registerBotCommands();
            System.out.println("Telegram Bot @" + botUsername + " successfully started (allowed_updates: message, callback_query, edited_message)!");
        } catch (Exception e) {
            System.err.println("Could not start Telegram bot: " + e.getMessage());
        }
    }

    private void registerBotCommands() {
        try {
            bot.execute(new SetMyCommands(
                    new BotCommand("start", "Bosh menyu"),
                    new BotCommand("cert", "Sertifikat yuborish shablonlari"),
                    new BotCommand("myclass", "Mening sinfimni tanlash (Starosta)"),
                    new BotCommand("mycerts", "Men yuborgan sertifikatlar holati"),
                    new BotCommand("stats", "Sinfim statistikasi va sertifikatlari"),
                    new BotCommand("top", "Top o'quvchilar reytingi"),
                    new BotCommand("cancel", "Oxirgi sertifikatni bekor qilish"),
                    new BotCommand("help", "To'liq yo'riqnoma (barcha usullar)")
            ));
        } catch (Exception e) {
            System.err.println("Failed to register Telegram bot commands: " + e.getMessage());
        }
    }

    private InlineKeyboardMarkup buildClassInlineKeyboard(String callbackPrefix, SchoolClass highlight, InlineKeyboardButton[] extraFooterRow) {
        List<SchoolClass> all = classService.getAllClasses();
        Map<Integer, List<SchoolClass>> byGrade = all.stream().collect(Collectors.groupingBy(SchoolClass::getGrade));
        List<InlineKeyboardButton[]> rows = new ArrayList<>();
        for (int grade = 5; grade <= 11; grade++) {
            List<SchoolClass> list = byGrade.get(grade);
            if (list != null && !list.isEmpty()) {
                List<InlineKeyboardButton> row = new ArrayList<>();
                for (SchoolClass c : list) {
                    String label = (highlight != null && highlight.getId().equals(c.getId())) ? "✅ " + c.getLegacyCode() : c.getLegacyCode();
                    row.add(new InlineKeyboardButton(label).callbackData(callbackPrefix + c.getCode()));
                }
                rows.add(row.toArray(new InlineKeyboardButton[0]));
            }
        }
        if (extraFooterRow != null && extraFooterRow.length > 0) {
            rows.add(extraFooterRow);
        }
        return new InlineKeyboardMarkup(rows.toArray(new InlineKeyboardButton[0][]));
    }

    private boolean hasDuplicateCert(Long studentId, String title, String score) {
        if (studentId == null || title == null) return false;
        String normTitle = FuzzyMatcher.normalize(title);
        String normScore = FuzzyMatcher.normalize(score != null ? score : "");
        try {
            for (Certificate existing : certificateService.getCertificatesByStudent(studentId)) {
                String exTitle = FuzzyMatcher.normalize(existing.getTitle() != null ? existing.getTitle() : "");
                String exScore = FuzzyMatcher.normalize(existing.getScore() != null ? existing.getScore() : "");
                if (exTitle.equals(normTitle) && exScore.equals(normScore)) {
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    private void loadBoundClasses() {
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT chat_id, class_code FROM bot_user_classes")) {
            try (ResultSet rs = ps.executeQuery()) {
                List<SchoolClass> all = classService.getAllClasses();
                while (rs.next()) {
                    long cId = rs.getLong("chat_id");
                    String code = rs.getString("class_code");
                    SchoolClass sc = FuzzyMatcher.matchClass(code, all);
                    if (sc != null) {
                        boundClassByChat.put(cId, sc);
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("Failed to load bot_user_classes: " + e.getMessage());
        }
    }

    public SchoolClass getBoundClassForUser(long chatId, String sender) {
        SchoolClass sc = boundClassByChat.get(chatId);
        if (sc != null) return sc;

        // Auto-match by starasta telegram username from classes table
        if (sender != null && sender.startsWith("@")) {
            String cleanSender = sender.trim().toLowerCase(Locale.ROOT);
            for (SchoolClass c : classService.getAllClasses()) {
                if (c.getStarastaContact() != null) {
                    String contact = c.getStarastaContact().trim().toLowerCase(Locale.ROOT);
                    if (contact.equals(cleanSender)) {
                        bindClassToUser(chatId, c, sender);
                        return c;
                    }
                }
            }
        }
        return null;
    }

    private void bindClassToUser(long chatId, SchoolClass sc, String username) {
        boundClassByChat.put(chatId, sc);
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                 "INSERT OR REPLACE INTO bot_user_classes (chat_id, class_code, telegram_username, updated_at) VALUES (?, ?, ?, ?)")) {
            ps.setLong(1, chatId);
            ps.setString(2, sc.getCode());
            ps.setString(3, username != null ? username : "");
            ps.setString(4, java.time.LocalDateTime.now().toString());
            ps.executeUpdate();
        } catch (Exception e) {
            System.err.println("Failed to save bot_user_classes for chat " + chatId + ": " + e.getMessage());
        }
    }

    private void sendMyClassMenu(long chatId, String sender) {
        SchoolClass current = getBoundClassForUser(chatId, sender);
        String header = current != null
            ? String.format("🏫 **Mening sinfim (Starosta burchagi)**\n\n✅ Hozirda biriktirilgan sinf: **%s** (%s)\n\n💡 *Endi fotosurat tashlab, izohiga sinfni yozmasdan to'g'ridan-to'g'ri o'quvchi ismi va natijasini yozishingiz kifoya!*\n\nBoshqa sinfni tanlash uchun quyidagilardan birini bosing:", current.getCode(), current.getLegacyCode())
            : "🏫 **Mening sinfim (Starosta burchagi)**\n\nℹ️ Sizda hali sinf belgilanmagan.\nO'z sinfingizni bir marta tanlang va keyin har gal sinf kodini yozib o'tirmasdan to'g'ridan-to'g'ri sertifikatlarni yuboring:";

        List<SchoolClass> all = classService.getAllClasses();
        Map<Integer, List<SchoolClass>> byGrade = all.stream().collect(Collectors.groupingBy(SchoolClass::getGrade));
        List<InlineKeyboardButton[]> rows = new ArrayList<>();

        for (int grade = 5; grade <= 11; grade++) {
            List<SchoolClass> list = byGrade.get(grade);
            if (list != null && !list.isEmpty()) {
                List<InlineKeyboardButton> row = new ArrayList<>();
                for (SchoolClass c : list) {
                    String label = (current != null && current.getId().equals(c.getId())) ? "✅ " + c.getLegacyCode() : c.getLegacyCode();
                    row.add(new InlineKeyboardButton(label).callbackData("set_my_class_" + c.getCode()));
                }
                rows.add(row.toArray(new InlineKeyboardButton[0]));
            }
        }

        InlineKeyboardMarkup markup = new InlineKeyboardMarkup(rows.toArray(new InlineKeyboardButton[0][]));
        sendMd(chatId, header, markup);
    }

    private void handleUpdate(Update u) {
        if (u.callbackQuery() != null) {
            handleCallbackQuery(u.callbackQuery());
            return;
        }

        if (u.message() == null) return;
        long chatId = u.message().chat().id();
        String text = u.message().text();
        String caption = u.message().caption();
        String sender = "User";
        if (u.message().from() != null) {
            sender = u.message().from().username() != null
                    ? "@" + u.message().from().username()
                    : (u.message().from().firstName() != null ? u.message().from().firstName() : "User");
        }

        // 1. Check for command /start or /help
        if (text != null) {
            String t = text.trim();
            if (t.startsWith("/start")) {
                cancelCollectDebounce(chatId);
                sessions.remove(chatId);
                multiPhotoSessions.remove(chatId);
                pendingTextSessions.remove(chatId);
                sendWelcome(chatId, sender);
                return;
            }
            if (t.startsWith("/help")) {
                sendHelp(chatId);
                return;
            }
            if (t.equalsIgnoreCase("/top")) {
                sendTopStudents(chatId);
                return;
            }
            if (t.equalsIgnoreCase("/stats") || t.equalsIgnoreCase("/classes")) {
                sendSmartStats(chatId, sender);
                return;
            }
            if (t.equalsIgnoreCase("/myclass") || t.equalsIgnoreCase("/sinfim")) {
                sendMyClassMenu(chatId, sender);
                return;
            }
            if (t.equalsIgnoreCase("/mycerts") || t.equalsIgnoreCase("/yuborganlarim")) {
                sendMySubmittedCerts(chatId);
                return;
            }
            if (t.equalsIgnoreCase("/cancel_last") || t.equalsIgnoreCase("/cancel")) {
                handleCancelLastCert(chatId);
                return;
            }
        }

        // 2. Menu buttons handling
        if (text != null) {
            switch (text) {
                case "📑 Sertifikat yuborish" -> {
                    cancelCollectDebounce(chatId);
                    multiPhotoSessions.remove(chatId);
                    pendingTextSessions.remove(chatId);
                    startCertWizard(chatId, sender);
                    return;
                }
                case "📦 Ko'p sertifikat (Albom)" -> {
                    cancelCollectDebounce(chatId);
                    sessions.remove(chatId);
                    pendingTextSessions.remove(chatId);
                    startBatchUploadGuide(chatId, sender);
                    return;
                }
                case "👤 O'quvchi rasmini yuklash", "👤 O'quvchi rasmi" -> {
                    cancelCollectDebounce(chatId);
                    multiPhotoSessions.remove(chatId);
                    pendingTextSessions.remove(chatId);
                    startPhotoWizard(chatId, sender);
                    return;
                }
                case "🏫 Mening sinfim" -> {
                    sendMyClassMenu(chatId, sender);
                    return;
                }
                case "📋 Yuborganlarim" -> {
                    sendMySubmittedCerts(chatId);
                    return;
                }
                case "📊 Sinfim statistikasi" -> {
                    sendSmartStats(chatId, sender);
                    return;
                }
                case "🏆 Top o'quvchilar" -> {
                    sendTopStudents(chatId);
                    return;
                }
                case "ℹ️ Yordam", "ℹ️ Yo'riqnoma" -> {
                    sendHelp(chatId);
                    return;
                }
                case "❌ Bekor qilish" -> {
                    cancelCollectDebounce(chatId);
                    sessions.remove(chatId);
                    multiPhotoSessions.remove(chatId);
                    pendingTextSessions.remove(chatId);
                    bot.execute(new SendMessage(chatId, "Jarayon bekor qilindi.").replyMarkup(getMainMenuKeyboard()));
                    return;
                }
            }
        }

        // 2.0 MediaGroup (Album) MUST be buffered BEFORE wizard single-photo handler so multi-photo albums never shatter!
        if (u.message().mediaGroupId() != null) {
            handleMediaGroupUpdate(u, chatId, sender);
            return;
        }

        // 2.05 Active Interactive Wizard Session takes precedence over quick-class lookup & standalone photo handler
        UserSession activeWizard = sessions.get(chatId);
        if (activeWizard != null) {
            if ("AWAIT_CLASS".equals(activeWizard.step) && "CERT".equals(activeWizard.mode)
                    && (u.message().photo() != null || u.message().document() != null)) {
                sessions.remove(chatId);
            } else {
                handleWizardStep(chatId, text, u, activeWizard, sender);
                return;
            }
        }

        // 2.1 Expire stale multi-photo & pending-text sessions
        MultiPhotoSession existingMs = multiPhotoSessions.get(chatId);
        if (existingMs != null && (System.currentTimeMillis() - existingMs.updatedAt) > 30 * 60 * 1000L) {
            multiPhotoSessions.remove(chatId);
            existingMs = null;
        }
        PendingTextSession pendingTxt = pendingTextSessions.get(chatId);
        if (pendingTxt != null && (System.currentTimeMillis() - pendingTxt.updatedAt) > 15 * 60 * 1000L) {
            pendingTextSessions.remove(chatId);
            pendingTxt = null;
        }

        // 2.2 Template check: /cert alone
        if (text != null && text.trim().matches("(?i)^/certs?(@[a-zA-Z0-9_]+)?$")) {
            sendCertGuide(chatId, sender);
            return;
        }

        // 4. Multi-photo / pending-photo active session handling (when user responds with text)
        if (existingMs != null && text != null) {
            cancelCollectDebounce(chatId);
            handleMultiPhotoStep(chatId, text, existingMs, sender);
            return;
        }

        // 5. Quick single class code lookup (e.g. "9-B", "9b", "10-A") — only when NOT in wizard or photo session
        if (text != null && text.trim().length() <= 8 && !text.startsWith("/")
                && text.trim().matches("^(?i)(5|6|7|8|9|10|11)\\s*[-_ ]?\\s*([0-9]{2}\\s*[-_ ]?\\s*)?[a-zA-Zа-яА-ЯёЁ]$")) {
            SchoolClass quickClass = FuzzyMatcher.matchClass(text.trim(), classService.getAllClasses());
            if (quickClass != null) {
                sendClassStudentsDetails(chatId, quickClass);
                return;
            }
        }

        // 6. Fast Photo submission format: /photo [sinf] [Familiya Ism] (with photo attached)
        String msgContent = text != null ? text : caption;
        if (msgContent != null && msgContent.toLowerCase().startsWith("/photo") && (u.message().photo() != null || u.message().document() != null)) {
            handleFastPhotoSubmission(chatId, msgContent, u, sender);
            return;
        }

        // 7. Single photo/document sent with caption or without caption (auto-pairs with pending text OR merges into COLLECTING/ONE_STUDENT session!)
        if (u.message().photo() != null || u.message().document() != null) {
            if (u.message().document() != null && !isSupportedCertDocument(u.message().document())) {
                sendMd(chatId, "⚠️ **Noto'g'ri fayl formati!**\nIltimos, sertifikatni faqat **rasm (JPG, PNG, WEBP)** yoki **PDF** formatida yuboring.", getMainMenuKeyboard());
                return;
            }
            String fileUrl = downloadPhotoOrDoc(u);
            if (fileUrl != null) {
                if (caption != null && !caption.isBlank()) {
                    cancelCollectDebounce(chatId);
                    pendingTextSessions.remove(chatId);
                    List<String> urls = new ArrayList<>();
                    if (existingMs != null && ("COLLECTING".equals(existingMs.mode) || "ONE_STUDENT".equals(existingMs.mode))) {
                        urls.addAll(existingMs.fileUrls);
                    }
                    urls.add(fileUrl);
                    boolean ok = handleFastCertSubmission(chatId, caption, urls, sender);
                    if (ok && multiPhotoSessions.get(chatId) == existingMs) {
                        multiPhotoSessions.remove(chatId);
                    } else if (!ok) {
                        storeCollectedPhotos(chatId, sender, urls, false);
                        sendMd(chatId, "💡 *Rasmingiz saqlab qo'yildi!* Qayta yuklashingiz shart emas — faqat yuqoridagi xatoni to'g'rilab matnni yuboring.", getCancelKeyboard());
                    }
                    return;
                }
                // Check if user sent certificate text FIRST and now followed up with a photo!
                if (pendingTxt != null && pendingTxt.text != null && !pendingTxt.text.isBlank()) {
                    long nonEmptyLineCnt = Arrays.stream(pendingTxt.text.split("\r?\n")).filter(l -> !l.trim().isBlank()).count();
                    if (nonEmptyLineCnt >= 2) {
                        // User sent a multi-line list FIRST and is now forwarding separate photos -> collect for 1.2s so ALL forwarded photos pair 1:1!
                        appendPhotoForPendingText(chatId, sender, fileUrl);
                        return;
                    }
                    cancelCollectDebounce(chatId);
                    pendingTextSessions.remove(chatId);
                    List<String> urls = List.of(fileUrl);
                    boolean ok = handleFastCertSubmission(chatId, pendingTxt.text, urls, sender);
                    if (!ok) {
                        storeCollectedPhotos(chatId, sender, urls, false);
                        sendMd(chatId, "💡 *Rasmingiz saqlab qo'yildi!* Endi yuqoridagi xatoni to'g'rilab matnni qayta yuboring.", getCancelKeyboard());
                    }
                    return;
                }
                // No caption & no pending text -> append to COLLECTING/ONE_STUDENT session (debounced so forwarding 5 photos sends 1 clean message!)
                appendCollectedPhotos(chatId, sender, List.of(fileUrl));
                return;
            }
        }

        // 8. Text-based certificate submission BEFORE photo -> Save text seamlessly & ask for photo!
        SchoolClass boundClass = getBoundClassForUser(chatId, sender);
        if (text != null && looksLikeCertText(text, boundClass)) {
            PendingTextSession pts = new PendingTextSession();
            pts.text = text.trim();
            pts.sender = sender;
            pts.updatedAt = System.currentTimeMillis();
            pendingTextSessions.put(chatId, pts);

            InlineKeyboardMarkup clearKb = new InlineKeyboardMarkup(
                    new InlineKeyboardButton("🗑 Matnni bekor qilish").callbackData("clear_pending_text")
            );
            sendMd(chatId, """
                📝 **Ma'lumotlar qabul qilindi!**
                
                📸 Endi sertifikat rasmini (yoki rasmlarini albom qilib) yuboring — ular yuqoridagi matningizga **avtomatik biriktirilib** darhol saqlanadi!
                
                💡 *Izoh (caption) yozishingiz shart emas, shunchaki rasmni tashlang.*
                """, clearKb);
            return;
        }

        // If nothing matched, only send guide in private chat (to avoid spam in groups)
        boolean isPrivate = u.message().chat().type() == com.pengrad.telegrambot.model.Chat.Type.Private;
        if (isPrivate) {
            bot.execute(new SendMessage(chatId, "Buyruq tushunilmadi. Marhamat, quyidagi tugmalardan birini tanlang yoki /help ni bosing:")
                    .replyMarkup(getMainMenuKeyboard()));
        }
    }

    private void cancelCollectDebounce(long chatId) {
        ScheduledFuture<?> prev = collectPromptDebouncers.remove(chatId);
        if (prev != null) prev.cancel(false);
    }

    private void storeCollectedPhotos(long chatId, String sender, List<String> fileUrls, boolean sendPrompt) {
        cancelCollectDebounce(chatId);
        MultiPhotoSession ms = new MultiPhotoSession();
        ms.chatId = chatId;
        ms.sender = sender;
        ms.fileUrls.addAll(fileUrls);
        ms.mode = "COLLECTING";
        ms.updatedAt = System.currentTimeMillis();
        multiPhotoSessions.put(chatId, ms);
        if (sendPrompt) sendCollectedPhotosPrompt(chatId, sender, ms);
    }

    private void appendCollectedPhotos(long chatId, String sender, List<String> newUrls) {
        MultiPhotoSession existingNow = multiPhotoSessions.get(chatId);
        // Never wipe an active EACH_STUDENT queue if user forwards extra photos mid-queue!
        if (existingNow != null && "EACH_STUDENT".equals(existingNow.mode)
                && (System.currentTimeMillis() - existingNow.updatedAt) < 30 * 60 * 1000L) {
            existingNow.fileUrls.addAll(newUrls);
            existingNow.updatedAt = System.currentTimeMillis();
            sendMd(chatId, "📸 Navbatga yana **" + newUrls.size() + " ta** rasm qo'shildi (jami **" + existingNow.fileUrls.size() + " ta**).\nHozirgi rasm egasini yozib davom eting!");
            return;
        }

        MultiPhotoSession ms = multiPhotoSessions.compute(chatId, (k, existing) -> {
            if (existing != null && ("COLLECTING".equals(existing.mode) || "ONE_STUDENT".equals(existing.mode))
                    && (System.currentTimeMillis() - existing.updatedAt) < 30 * 60 * 1000L) {
                existing.fileUrls.addAll(newUrls);
                existing.updatedAt = System.currentTimeMillis();
                return existing;
            }
            MultiPhotoSession fresh = new MultiPhotoSession();
            fresh.chatId = chatId;
            fresh.sender = sender;
            fresh.fileUrls.addAll(newUrls);
            fresh.mode = "COLLECTING";
            fresh.updatedAt = System.currentTimeMillis();
            return fresh;
        });

        // Debounce prompt by 900ms so forwarding 5 separate photos sends ONE clean message instead of 5!
        ScheduledFuture<?> prev = collectPromptDebouncers.get(chatId);
        if (prev != null) prev.cancel(false);
        ScheduledFuture<?> next = scheduler.schedule(() -> {
            collectPromptDebouncers.remove(chatId);
            MultiPhotoSession current = multiPhotoSessions.get(chatId);
            if (current != null && ("COLLECTING".equals(current.mode) || "ONE_STUDENT".equals(current.mode))) {
                workerPool.submit(() -> {
                    if ("ONE_STUDENT".equals(current.mode)) {
                        sendOneStudentAlbumPrompt(chatId, sender, current);
                    } else {
                        sendCollectedPhotosPrompt(chatId, sender, current);
                    }
                });
            }
        }, 900, TimeUnit.MILLISECONDS);
        collectPromptDebouncers.put(chatId, next);
    }

    private void appendPhotoForPendingText(long chatId, String sender, String fileUrl) {
        MultiPhotoSession ms = multiPhotoSessions.compute(chatId, (k, existing) -> {
            if (existing != null && "PENDING_TXT_PHOTOS".equals(existing.mode)) {
                existing.fileUrls.add(fileUrl);
                existing.updatedAt = System.currentTimeMillis();
                return existing;
            }
            MultiPhotoSession fresh = new MultiPhotoSession();
            fresh.chatId = chatId;
            fresh.sender = sender;
            fresh.fileUrls.add(fileUrl);
            fresh.mode = "PENDING_TXT_PHOTOS";
            fresh.updatedAt = System.currentTimeMillis();
            return fresh;
        });

        ScheduledFuture<?> prev = collectPromptDebouncers.get(chatId);
        if (prev != null) prev.cancel(false);
        ScheduledFuture<?> next = scheduler.schedule(() -> {
            collectPromptDebouncers.remove(chatId);
            MultiPhotoSession collected = multiPhotoSessions.remove(chatId);
            PendingTextSession pts = pendingTextSessions.remove(chatId);
            if (collected != null && pts != null && pts.text != null && !pts.text.isBlank()) {
                workerPool.submit(() -> {
                    List<String> urls = new ArrayList<>(collected.fileUrls);
                    boolean ok = handleFastCertSubmission(chatId, pts.text, urls, sender);
                    if (!ok) {
                        storeCollectedPhotos(chatId, sender, urls, false);
                        sendMd(chatId, "💡 *Barcha " + urls.size() + " ta rasmingiz saqlab qo'yildi!* Xatoni to'g'rilab matnni qayta yuboring.", getCancelKeyboard());
                    }
                });
            }
        }, 1200, TimeUnit.MILLISECONDS);
        collectPromptDebouncers.put(chatId, next);
    }

    private void promptClassPickerAndRetry(long chatId, String text, List<String> fileUrls, String sender) {
        PendingClassRetry retry = new PendingClassRetry();
        retry.text = text;
        retry.fileUrls = new ArrayList<>(fileUrls);
        retry.sender = sender;
        retry.updatedAt = System.currentTimeMillis();
        pendingClassRetryByChat.put(chatId, retry);
        InlineKeyboardMarkup kb = buildClassInlineKeyboard("bind_and_save_", null, null);
        sendMd(chatId, "🏫 **Qaysi sinfdan yuboryapsiz?**\n\nSinfingizni pastdan **1 marta bosing** — rasm va matningizni qayta yuborishingiz shart emas, bot darhol avtomatik saqlaydi! 👇", kb);
    }

    private void sendOneStudentAlbumPrompt(long chatId, String sender, MultiPhotoSession ms) {
        SchoolClass bound = getBoundClassForUser(chatId, sender);
        if (ms.selectedStudent != null) {
            String prompt = String.format("""
                👤 **Tanlangan o'quvchi:** %s (%s)
                📸 **Rasmlar soni:** %d ta

                📌 Endi faqat **sertifikat nomlari va ballarini** yozib yuboring (1-rasm → 1-nom, 2-rasm → 2-nom):
                `IELTS 7.5, SAT 1450`
                yoki har qatorda bittadan:
                `1. IELTS 7.5`
                `2. SAT 1450`

                👇 *Yoki pastdagi **«⚡ Avto-saqlash»** tugmasini bosing — bot rasmlarning o'zidan aniqlab saqlaydi!*
                """, ms.selectedStudent.getFullName(),
                    ms.selectedClass != null ? ms.selectedClass.getLegacyCode() : (bound != null ? bound.getLegacyCode() : "-"),
                    ms.fileUrls.size());
            InlineKeyboardMarkup kb = new InlineKeyboardMarkup(
                    new InlineKeyboardButton[]{
                            new InlineKeyboardButton("⚡ Avto-saqlash (" + ms.fileUrls.size() + " ta rasm)").callbackData("album_one_auto")
                    },
                    new InlineKeyboardButton[]{
                            new InlineKeyboardButton("🔄 Boshqa o'quvchi").callbackData("album_one_student"),
                            new InlineKeyboardButton("🗑 Bekor qilish").callbackData("album_clear")
                    }
            );
            sendMd(chatId, prompt, kb);
            return;
        }

        String ex1 = bound != null
                ? "`Jasur Karimov - IELTS 7.5, SAT 1400`"
                : "`9-B Jasur Karimov - IELTS 7.5, SAT 1400`";
        String ex2 = bound != null
                ? "`Jasur Karimov`\n`1. IELTS 7.5`\n`2. SAT 1400`"
                : "`9-B Jasur Karimov`\n`1. IELTS 7.5`\n`2. SAT 1400`";

        List<InlineKeyboardButton[]> rows = new ArrayList<>();
        if (bound != null) {
            List<Student> sts = studentService.getStudentsByClassId(bound.getId());
            int maxB = Math.min(sts.size(), 16);
            for (int i = 0; i < maxB; i += 2) {
                if (i + 1 < maxB) {
                    rows.add(new InlineKeyboardButton[]{
                            new InlineKeyboardButton("👤 " + sts.get(i).getFullName()).callbackData("album_pick_st_" + sts.get(i).getId()),
                            new InlineKeyboardButton("👤 " + sts.get(i + 1).getFullName()).callbackData("album_pick_st_" + sts.get(i + 1).getId())
                    });
                } else {
                    rows.add(new InlineKeyboardButton[]{
                            new InlineKeyboardButton("👤 " + sts.get(i).getFullName()).callbackData("album_pick_st_" + sts.get(i).getId())
                    });
                }
            }
        }
        rows.add(new InlineKeyboardButton[]{new InlineKeyboardButton("🗑 Bekor qilish").callbackData("album_clear")});

        String pickHint = rows.size() > 1
                ? "👇 **Eng osoni:** Pastdan o'quvchini bosing (yoki ism-familiyasini yozing):\n\n"
                : "";
        String prompt = String.format("""
            👤 **Bitta o'quvchi rejimi (%d ta rasm yig'ildi)**

            %s📌 **Yoki matn ko'rinishida yuboring:**
            • Bitta qatorda: %s
            • Ro'yxatda:
            %s
            """, ms.fileUrls.size(), pickHint, ex1, ex2);
        sendMd(chatId, prompt, new InlineKeyboardMarkup(rows.toArray(new InlineKeyboardButton[0][])));
    }

    private void sendCollectedPhotosPrompt(long chatId, String sender, MultiPhotoSession ms) {
        int total = ms.fileUrls.size();
        SchoolClass bound = getBoundClassForUser(chatId, sender);
        String boundLine = bound != null
                ? String.format("🏫 Biriktirilgan sinfingiz: **%s** (%s)\n", bound.getCode(), bound.getLegacyCode())
                : "";

        if (total == 1) {
            String prompt;
            if (bound != null) {
                prompt = String.format("""
                    📸 **1 ta sertifikat rasmi qabul qilindi!**
                    %s
                    📌 Endi o'quvchi va natijasini yuboring (yoki yana rasm qo'shavering):
                    `Jasur Karimov IELTS 7.5`

                    👥 **Yoki bir nechta o'quvchi bo'lsa:**
                    `1. Jasur Karimov - IELTS 7.5`
                    `2. Malika Olimova - SAT 1400`
                    """, boundLine);
            } else {
                prompt = """
                    📸 **1 ta sertifikat rasmi qabul qilindi!**

                    📌 Endi ma'lumotlarni yuboring (yoki yana rasm qo'shavering):
                    **Qisqa ko'rinishda:**
                    `9-B Jasur Karimov IELTS 7.5`

                    **Yoki bir nechta o'quvchi:**
                    `/certs 9-B`
                    `1. Jasur Karimov - IELTS 7.5`
                    `2. Malika Olimova - SAT 1400`

                    💡 *Keyingi safar sinfni yozmaslik uchun «🏫 Mening sinfim» tugmasini bosing.*
                    """;
            }
            sendMd(chatId, prompt, getCancelKeyboard());
        } else {
            InlineKeyboardMarkup ikm = new InlineKeyboardMarkup(
                    new InlineKeyboardButton[]{
                            new InlineKeyboardButton("👤 Bitta o'quvchiga").callbackData("album_one_student"),
                            new InlineKeyboardButton("👥 Har birini alohida").callbackData("album_multi_students")
                    },
                    new InlineKeyboardButton[]{
                            new InlineKeyboardButton("🗑 Rasmlarni bekor qilish").callbackData("album_clear")
                    }
            );
            String exampleMulti = bound != null
                    ? "`1. Jasur Karimov - IELTS 7.5`\n`2. Malika Olimova - SAT 1400`"
                    : "`/certs 9-B`\n`1. Jasur Karimov - IELTS 7.5`\n`2. Malika Olimova - SAT 1400`";
            String exampleOne = bound != null
                    ? "`Jasur Karimov - IELTS 7.5, SAT 1400`"
                    : "`9-B Jasur Karimov - IELTS 7.5, SAT 1400`";
            String prompt = String.format("""
                📸 Jami **%d ta** sertifikat rasmi yig'ildi!
                %s
                👥 **Ko'p o'quvchi bo'lsa** (1-rasm → 1-qator, 2-rasm → 2-qator):
                %s

                👤 **1 ta o'quvchining %d ta sertifikati bo'lsa:**
                %s

                👇 *Yoki yana rasm tashlashda davom eting, yoxud pastdagi tugmalardan birini tanlang:*
                """, total, boundLine, exampleMulti, total, exampleOne);
            sendMd(chatId, prompt, ikm);
        }
    }

    private void handleMediaGroupUpdate(Update u, long chatId, String sender) {
        String mgId = u.message().mediaGroupId();
        MediaGroupBuffer buf = mediaGroupBuffers.computeIfAbsent(mgId, id -> {
            MediaGroupBuffer b = new MediaGroupBuffer();
            b.mediaGroupId = id;
            b.chatId = chatId;
            b.sender = sender;
            return b;
        });

        synchronized (buf) {
            buf.updates.add(u);
            if (u.message().caption() != null && !u.message().caption().isBlank()) {
                buf.caption = u.message().caption();
            }
            if (buf.debounceFuture != null) {
                buf.debounceFuture.cancel(false);
            }
            // Offload heavy album processing to Java 21 virtual-thread workerPool so scheduler never blocks!
            buf.debounceFuture = scheduler.schedule(() -> workerPool.submit(() -> processMediaGroup(buf)), 1400, TimeUnit.MILLISECONDS);
        }
    }

    private void processMediaGroup(MediaGroupBuffer buf) {
        try {
            List<Update> sortedUpdates;
            String albumCaption;
            synchronized (buf) {
                mediaGroupBuffers.remove(buf.mediaGroupId);
                sortedUpdates = new ArrayList<>(buf.updates);
                albumCaption = buf.caption;
            }
            sortedUpdates.sort(Comparator.comparingInt(up -> up.message() != null && up.message().messageId() != null ? up.message().messageId() : 0));

            List<String> fileUrls = new ArrayList<>();
            for (Update up : sortedUpdates) {
                if (up.message() != null && up.message().document() != null && !isSupportedCertDocument(up.message().document())) {
                    continue;
                }
                String f = downloadPhotoOrDoc(up);
                if (f != null) fileUrls.add(f);
            }

            if (fileUrls.isEmpty()) {
                sendMd(buf.chatId, "⚠️ Albomdagi rasmlar yuklab olinmadi. Faqat **JPG, PNG, WEBP** yoki **PDF** formatdagi rasmlarni yuboring.", getMainMenuKeyboard());
                return;
            }

            cancelCollectDebounce(buf.chatId);

            // 0. If user is inside the interactive wizard -> handle cleanly so stale wizard NEVER hijacks album text!
            UserSession activeWizard = sessions.get(buf.chatId);
            if (activeWizard != null) {
                if ("AWAIT_PHOTO".equals(activeWizard.step) && activeWizard.student != null) {
                    saveWizardMultiplePhotos(buf.chatId, activeWizard, fileUrls, buf.sender);
                    return;
                } else if ("AWAIT_STUDENT_PHOTO".equals(activeWizard.step) && activeWizard.student != null) {
                    studentService.updateStudentPhoto(activeWizard.student.getId(), fileUrls.get(0));
                    sessions.remove(buf.chatId);
                    sendMd(buf.chatId, "✅ **" + activeWizard.student.getFullName() + "** ning shaxsiy rasmi yangilandi!", getMainMenuKeyboard());
                    return;
                } else {
                    // User abandoned mid-wizard text step and dropped an album directly -> clear wizard cleanly!
                    sessions.remove(buf.chatId);
                }
            }

            // 1. If caption was provided
            if (albumCaption != null && !albumCaption.isBlank()) {
                pendingTextSessions.remove(buf.chatId);
                List<String> allUrls = new ArrayList<>();
                MultiPhotoSession existing = multiPhotoSessions.get(buf.chatId);
                if (existing != null && ("COLLECTING".equals(existing.mode) || "ONE_STUDENT".equals(existing.mode))
                        && (System.currentTimeMillis() - existing.updatedAt) < 30 * 60 * 1000L) {
                    allUrls.addAll(existing.fileUrls);
                }
                allUrls.addAll(fileUrls);

                boolean ok = handleFastCertSubmission(buf.chatId, albumCaption.trim(), allUrls, buf.sender);
                if (ok && multiPhotoSessions.get(buf.chatId) == existing) {
                    multiPhotoSessions.remove(buf.chatId);
                } else if (!ok) {
                    storeCollectedPhotos(buf.chatId, buf.sender, allUrls, false);
                    sendMd(buf.chatId, "💡 **Barcha " + allUrls.size() + " ta rasmingiz saqlab qo'yildi!** Rasmlarni qayta yuklash shart emas — faqat matnni to'g'rilab yuboring.", getCancelKeyboard());
                }
                return;
            }

            // 1.5 If user sent certificate text FIRST and now sent an album without caption -> auto-pair!
            PendingTextSession pendingTxt = pendingTextSessions.get(buf.chatId);
            if (pendingTxt != null && (System.currentTimeMillis() - pendingTxt.updatedAt) <= 15 * 60 * 1000L
                    && pendingTxt.text != null && !pendingTxt.text.isBlank()) {
                pendingTextSessions.remove(buf.chatId);
                boolean ok = handleFastCertSubmission(buf.chatId, pendingTxt.text, fileUrls, buf.sender);
                if (!ok) {
                    storeCollectedPhotos(buf.chatId, buf.sender, fileUrls, false);
                    sendMd(buf.chatId, "💡 **Barcha " + fileUrls.size() + " ta rasmingiz saqlab qo'yildi!** Xatoni to'g'rilab matnni qayta yuboring.", getCancelKeyboard());
                }
                return;
            }

            // 2. If NO caption was provided -> append to COLLECTING / ONE_STUDENT session (merges >10 photo batches seamlessly!)
            appendCollectedPhotos(buf.chatId, buf.sender, fileUrls);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void handleCallbackQuery(CallbackQuery cb) {
        if (cb.message() == null) {
            bot.execute(new AnswerCallbackQuery(cb.id()));
            return;
        }
        long chatId = cb.message().chat().id();
        String data = cb.data();
        String sender = cb.from() != null && cb.from().username() != null
                ? "@" + cb.from().username()
                : (cb.from() != null && cb.from().firstName() != null ? cb.from().firstName() : "User");
        bot.execute(new AnswerCallbackQuery(cb.id()));

        if (data == null) return;

        if ("cancel_last_cert".equals(data)) {
            handleCancelLastCert(chatId);
            return;
        }

        if ("clear_pending_text".equals(data)) {
            pendingTextSessions.remove(chatId);
            bot.execute(new SendMessage(chatId, "🗑 Saqlangan matn bekor qilindi.").replyMarkup(getMainMenuKeyboard()));
            return;
        }

        if ("show_cert_templates".equals(data)) {
            sessions.remove(chatId);
            sendCertGuide(chatId, sender);
            return;
        }

        if ("start_batch_guide".equals(data)) {
            sessions.remove(chatId);
            startBatchUploadGuide(chatId, sender);
            return;
        }

        if (data.startsWith("help_")) {
            handleHelpCallback(chatId, data, sender);
            return;
        }

        if ("open_my_class".equals(data)) {
            sendMyClassMenu(chatId, sender);
            return;
        }

        if ("open_my_certs".equals(data)) {
            sendMySubmittedCerts(chatId);
            return;
        }

        if ("pick_stats_class".equals(data)) {
            sendClassSelectMenu(chatId, sender);
            return;
        }

        if (data.startsWith("view_cls_certs_")) {
            String code = data.substring("view_cls_certs_".length());
            SchoolClass sc = FuzzyMatcher.matchClass(code, classService.getAllClasses());
            if (sc != null) sendClassCertificatesList(chatId, sc);
            return;
        }

        if (data.startsWith("view_cls_")) {
            String code = data.substring("view_cls_".length());
            SchoolClass sc = FuzzyMatcher.matchClass(code, classService.getAllClasses());
            if (sc != null) sendClassStudentsDetails(chatId, sc);
            return;
        }

        if ("wiz_restart".equals(data)) {
            cancelCollectDebounce(chatId);
            multiPhotoSessions.remove(chatId);
            pendingTextSessions.remove(chatId);
            startCertWizard(chatId, sender);
            return;
        }

        if ("wiz_same_student".equals(data)) {
            SchoolClass sc = lastWizardClassByChat.get(chatId);
            Student st = lastWizardStudentByChat.get(chatId);
            if (sc != null && st != null) {
                cancelCollectDebounce(chatId);
                multiPhotoSessions.remove(chatId);
                UserSession ns = new UserSession();
                ns.mode = "CERT";
                ns.schoolClass = sc;
                sessions.put(chatId, ns);
                proceedWizardAfterStudentSelected(chatId, st, ns);
            } else {
                startCertWizard(chatId, sender);
            }
            return;
        }

        if ("wiz_same_class".equals(data)) {
            SchoolClass sc = lastWizardClassByChat.get(chatId);
            if (sc != null) {
                cancelCollectDebounce(chatId);
                multiPhotoSessions.remove(chatId);
                UserSession ns = new UserSession();
                ns.mode = "CERT";
                sessions.put(chatId, ns);
                proceedWizardAfterClassSelected(chatId, sc, ns);
            } else {
                startCertWizard(chatId, sender);
            }
            return;
        }

        if ("wiz_pick_class".equals(data)) {
            UserSession s = sessions.computeIfAbsent(chatId, k -> {
                UserSession ns = new UserSession();
                ns.mode = "CERT";
                return ns;
            });
            s.step = "AWAIT_CLASS";
            SchoolClass bound = getBoundClassForUser(chatId, sender);
            InlineKeyboardMarkup kb = buildClassInlineKeyboard("wiz_cls_", bound, null);
            sendMd(chatId, "🏫 **Qaysi sinf uchun sertifikat kiritamiz?**\nPastdan sinfni bosing (yoki sinf kodini yozing):", kb);
            return;
        }

        if (data.startsWith("wiz_cls_")) {
            String code = data.substring("wiz_cls_".length());
            SchoolClass sc = FuzzyMatcher.matchClass(code, classService.getAllClasses());
            if (sc != null) {
                UserSession s = sessions.computeIfAbsent(chatId, k -> {
                    UserSession ns = new UserSession();
                    ns.mode = "CERT";
                    return ns;
                });
                proceedWizardAfterClassSelected(chatId, sc, s);
            }
            return;
        }

        if (data.startsWith("wiz_st_")) {
            UserSession s = sessions.get(chatId);
            if (s != null && s.schoolClass != null) {
                try {
                    long stId = Long.parseLong(data.substring("wiz_st_".length()));
                    Student st = studentService.getStudentById(stId);
                    if (st != null) {
                        proceedWizardAfterStudentSelected(chatId, st, s);
                        return;
                    }
                } catch (NumberFormatException ignored) {}
            }
            bot.execute(new SendMessage(chatId, "⚠️ Sessiya vaqti tugagan. Qaytadan boshlang.").replyMarkup(getMainMenuKeyboard()));
            return;
        }

        if (data.startsWith("wiz_cat_")) {
            UserSession s = sessions.get(chatId);
            if (s != null && s.student != null) {
                String cat = data.substring("wiz_cat_".length());
                proceedWizardAfterCategorySelected(chatId, cat, s);
            } else {
                bot.execute(new SendMessage(chatId, "⚠️ Sessiya vaqti tugagan. Qaytadan boshlang.").replyMarkup(getMainMenuKeyboard()));
            }
            return;
        }

        if (data.startsWith("wiz_title_")) {
            UserSession s = sessions.get(chatId);
            if (s != null && s.student != null) {
                String title = data.substring("wiz_title_".length());
                proceedWizardAfterTitleSelected(chatId, title, s);
            } else {
                bot.execute(new SendMessage(chatId, "⚠️ Sessiya vaqti tugagan. Qaytadan boshlang.").replyMarkup(getMainMenuKeyboard()));
            }
            return;
        }

        if (data.startsWith("wiz_score_")) {
            UserSession s = sessions.get(chatId);
            if (s != null && s.student != null) {
                String score = data.substring("wiz_score_".length());
                s.score = score;
                s.step = "AWAIT_PHOTO";
                sendMd(chatId, "📸 **Oxirgi qadam!** Endi **" + s.student.getFullName() + "** ning *" + s.title + " (" + s.score + ")* sertifikat rasmini (yoki bir nechta sahifasini albom qilib) yuboring:", getCancelKeyboard());
            } else {
                bot.execute(new SendMessage(chatId, "⚠️ Sessiya vaqti tugagan. Qaytadan boshlang.").replyMarkup(getMainMenuKeyboard()));
            }
            return;
        }

        if (data.startsWith("set_my_class_")) {
            String classCode = data.substring("set_my_class_".length());
            SchoolClass matched = FuzzyMatcher.matchClass(classCode, classService.getAllClasses());
            if (matched != null) {
                bindClassToUser(chatId, matched, sender);
                sendMd(chatId, String.format("""
                    ✅ **Sinfingiz muvaffaqiyatli belgilandi!**
                    
                    🏫 Sinf: **%s** (%s)
                    
                    💡 **Endi sertifikat yuborish juda oson:**
                    Sertifikat fotosuratini biriktirib, izohiga sinfni yozmasdan to'g'ridan-to'g'ri o'quvchi ismi va natijasini yozishingiz mumkin!
                    
                    📌 **Yakkalik namuna:**
                    `Jasur Karimov IELTS 7.5`
                    
                    👥 **Ommaviy namuna (bir nechta o'quvchi):**
                    `1. Jasur Karimov - IELTS 7.5`
                    `2. Malika Olimova - SAT 1400`
                    """, matched.getCode(), matched.getLegacyCode()), getMainMenuKeyboard());
            }
            return;
        }

        if ("album_clear".equals(data)) {
            cancelCollectDebounce(chatId);
            multiPhotoSessions.remove(chatId);
            pendingClassRetryByChat.remove(chatId);
            bot.execute(new SendMessage(chatId, "🗑 Yig'ilgan rasmlar bekor qilindi.").replyMarkup(getMainMenuKeyboard()));
            cancelKbActiveChats.remove(chatId);
            return;
        }

        if (data.startsWith("bind_and_save_")) {
            String classCode = data.substring("bind_and_save_".length());
            SchoolClass matched = FuzzyMatcher.matchClass(classCode, classService.getAllClasses());
            if (matched != null) {
                bindClassToUser(chatId, matched, sender);
                PendingClassRetry retry = pendingClassRetryByChat.remove(chatId);
                if (retry != null && retry.text != null && retry.fileUrls != null && !retry.fileUrls.isEmpty()) {
                    sendMd(chatId, "✅ Sinfingiz **" + matched.getCode() + " (" + matched.getLegacyCode() + ")** biriktirildi! Endi kutayotgan sertifikat(lar) avtomatik saqlanmoqda...");
                    workerPool.submit(() -> {
                        boolean ok = handleFastCertSubmission(chatId, retry.text, retry.fileUrls, retry.sender);
                        if (ok) multiPhotoSessions.remove(chatId);
                    });
                    return;
                }
                sendMd(chatId, "✅ Sinfingiz **" + matched.getCode() + " (" + matched.getLegacyCode() + ")** muvaffaqiyatli biriktirildi!", getMainMenuKeyboard());
            }
            return;
        }

        MultiPhotoSession ms = multiPhotoSessions.get(chatId);
        if (ms == null) {
            bot.execute(new SendMessage(chatId, "⚠️ Sessiya vaqti tugagan. Rasmlarni qaytadan yuboring.").replyMarkup(getMainMenuKeyboard()));
            cancelKbActiveChats.remove(chatId);
            return;
        }
        ms.updatedAt = System.currentTimeMillis();

        if ("album_one_student".equals(data)) {
            cancelCollectDebounce(chatId);
            ms.mode = "ONE_STUDENT";
            ms.selectedStudent = null;
            ms.selectedClass = null;
            sendOneStudentAlbumPrompt(chatId, sender, ms);
        } else if (data.startsWith("album_pick_st_")) {
            cancelCollectDebounce(chatId);
            try {
                long stId = Long.parseLong(data.substring("album_pick_st_".length()));
                Student st = studentService.getStudentById(stId);
                SchoolClass bound = getBoundClassForUser(chatId, sender);
                if (st != null) {
                    ms.mode = "ONE_STUDENT";
                    ms.selectedStudent = st;
                    ms.selectedClass = bound != null ? bound : FuzzyMatcher.matchClass(st.getClassCode(), classService.getAllClasses());
                    sendOneStudentAlbumPrompt(chatId, sender, ms);
                }
            } catch (NumberFormatException ignored) {}
        } else if ("album_one_auto".equals(data)) {
            cancelCollectDebounce(chatId);
            if (ms.selectedStudent != null && ms.selectedClass != null) {
                List<String> urls = new ArrayList<>(ms.fileUrls);
                SchoolClass sc = ms.selectedClass;
                Student st = ms.selectedStudent;
                multiPhotoSessions.remove(chatId);
                workerPool.submit(() -> saveAutoDetectedCertsForStudent(chatId, sc, st, urls, sender));
            }
        } else if ("album_multi_students".equals(data)) {
            cancelCollectDebounce(chatId);
            ms.mode = "EACH_STUDENT";
            ms.selectedStudent = null;
            ms.selectedClass = null;
            ms.currentIndex = 0;
            ms.savedCertIds.clear();
            askNextPhotoInQueue(chatId, ms);
        } else if ("album_each_pick_list".equals(data)) {
            SchoolClass bound = getBoundClassForUser(chatId, sender);
            if (bound != null) {
                List<Student> sts = studentService.getStudentsByClassId(bound.getId());
                if (sts.isEmpty()) {
                    sendMd(chatId, "ℹ️ Sinfingizda hali o'quvchilar yo'q — ism-familiya va sertifikatni yozing (masalan: `Jasur Karimov IELTS 7.5`).");
                } else {
                    List<InlineKeyboardButton[]> rows = new ArrayList<>();
                    int maxB = Math.min(sts.size(), 20);
                    for (int i = 0; i < maxB; i += 2) {
                        if (i + 1 < maxB) {
                            rows.add(new InlineKeyboardButton[]{
                                    new InlineKeyboardButton("👤 " + sts.get(i).getFullName()).callbackData("album_each_st_" + sts.get(i).getId()),
                                    new InlineKeyboardButton("👤 " + sts.get(i + 1).getFullName()).callbackData("album_each_st_" + sts.get(i + 1).getId())
                            });
                        } else {
                            rows.add(new InlineKeyboardButton[]{
                                    new InlineKeyboardButton("👤 " + sts.get(i).getFullName()).callbackData("album_each_st_" + sts.get(i).getId())
                            });
                        }
                    }
                    sendMd(chatId, "👇 **" + (ms.currentIndex + 1) + "-rasm** qaysi o'quvchiniki? Pastdan tanlang:", new InlineKeyboardMarkup(rows.toArray(new InlineKeyboardButton[0][])));
                }
            }
        } else if (data.startsWith("album_each_st_")) {
            try {
                long stId = Long.parseLong(data.substring("album_each_st_".length()));
                Student st = studentService.getStudentById(stId);
                SchoolClass bound = getBoundClassForUser(chatId, sender);
                if (st != null && "EACH_STUDENT".equals(ms.mode)) {
                    ms.selectedStudent = st;
                    ms.selectedClass = bound != null ? bound : FuzzyMatcher.matchClass(st.getClassCode(), classService.getAllClasses());
                    sendMd(chatId, "✅ Tanlandi: **" + st.getFullName() + "**\nEndi faqat ushbu rasmning sertifikat nomi va ballini yozing (masalan: `IELTS 7.5`, `SAT 1450`, `Matematika 1-o'rin`):", getCancelKeyboard());
                }
            } catch (NumberFormatException ignored) {}
        } else if ("album_skip_photo".equals(data)) {
            if ("EACH_STUDENT".equals(ms.mode)) {
                ms.selectedStudent = null;
                ms.currentIndex++;
                askNextPhotoInQueue(chatId, ms);
            }
        } else if ("album_finish_now".equals(data)) {
            if ("EACH_STUDENT".equals(ms.mode)) {
                ms.selectedStudent = null;
                ms.currentIndex = ms.fileUrls.size();
                askNextPhotoInQueue(chatId, ms);
            }
        }
    }

    private void saveAutoDetectedCertsForStudent(long chatId, SchoolClass sc, Student st, List<String> fileUrls, String sender) {
        sendMd(chatId, "⏳ **" + st.getFullName() + "** uchun **" + fileUrls.size() + " ta rasm** tahlil qilinmoqda va saqlanmoqda...");
        List<Long> savedIds = new ArrayList<>();
        int qrCnt = 0;
        StringBuilder sb = new StringBuilder();
        sb.append("⏳ **Sertifikatlar tekshiruvga yuborildi!**\n");
        sb.append("• **O'quvchi:** ").append(st.getFullName()).append(" (").append(sc.getLegacyCode()).append(")\n\n");

        for (int i = 0; i < fileUrls.size(); i++) {
            String fUrl = fileUrls.get(i);
            Certificate c = new Certificate();
            c.setStudentId(st.getId());
            c.setCategory("BOSHQA");
            c.setTitle("Sertifikat #" + (i + 1));
            c.setScore("-");
            c.setIssuer("Sergeli TIM");
            c.setIssueDate(java.time.LocalDate.now().toString());
            c.setFileUrl(fUrl);
            c.setSubmittedBy(sender);
            prepareBotSubmittedCert(c, chatId);

            // Auto-enrich title/category from forensic OCR snippet if available!
            String snip = c.getForensicSummary() != null ? c.getForensicSummary() : "";
            String qr = c.getQrContent() != null ? c.getQrContent().toLowerCase(Locale.ROOT) : "";
            if (qr.contains("ielts") || snip.toLowerCase(Locale.ROOT).contains("ielts")) {
                c.setCategory("IELTS");
                c.setTitle("IELTS Sertifikati #" + (i + 1));
                c.setIssuer("British Council / IDP");
            } else if (qr.contains("uzbmb") || qr.contains("dtm") || qr.contains("my.gov.uz")) {
                c.setCategory("CEFR");
                c.setTitle("Milliy / CEFR Sertifikati #" + (i + 1));
                c.setIssuer("Bilim va malakalarni baholash agentligi (DTM)");
            } else if (qr.contains("collegeboard")) {
                c.setCategory("SAT");
                c.setTitle("SAT Sertifikati #" + (i + 1));
                c.setIssuer("College Board");
            }

            if (c.isQrDetected()) qrCnt++;
            certificateService.saveCertificate(c);
            if (c.getId() != null) savedIds.add(c.getId());
            sb.append(i + 1).append(". ").append(c.getTitle())
              .append(c.isQrDetected() ? " [QR ✅]" : " [QR ⚠️]").append("\n");
        }
        if (!savedIds.isEmpty()) lastCertsPerUser.put(chatId, savedIds);
        lastWizardClassByChat.put(chatId, sc);
        lastWizardStudentByChat.put(chatId, st);

        sb.append("\n• **Jami:** ").append(fileUrls.size()).append(" ta rasm (QR: ").append(qrCnt).append("/").append(fileUrls.size()).append(") ⏳\n• *Admin tekshirib tasdiqlagach xabar keladi.*");
        InlineKeyboardMarkup kb = new InlineKeyboardMarkup(
                new InlineKeyboardButton[]{
                        new InlineKeyboardButton("➕ Shu o'quvchiga yana").callbackData("wiz_same_student"),
                        new InlineKeyboardButton("❌ Bekor qilish (" + fileUrls.size() + ")").callbackData("cancel_last_cert")
                }
        );
        sendMd(chatId, sb.toString(), kb);
        restoreMainMenuIfCancelActive(chatId);
    }

    private void askNextPhotoInQueue(long chatId, MultiPhotoSession ms) {
        if (ms.currentIndex >= ms.fileUrls.size()) {
            int savedCnt = ms.savedCertIds.size();
            if (savedCnt > 0) {
                lastCertsPerUser.put(chatId, new ArrayList<>(ms.savedCertIds));
            }
            multiPhotoSessions.remove(chatId);
            InlineKeyboardMarkup markup = savedCnt > 0
                    ? new InlineKeyboardMarkup(new InlineKeyboardButton("❌ Xatolik ketdi (Oxirgi " + savedCnt + " tasini bekor qilish)").callbackData("cancel_last_cert"))
                    : null;
            sendMd(chatId, "🎉 Jarayon yakunlandi! Jami **" + savedCnt + " ta** sertifikat muvaffaqiyatli tekshiruvga yuborildi ⏳",
                    markup != null ? markup : getMainMenuKeyboard());
            restoreMainMenuIfCancelActive(chatId);
            return;
        }

        ms.selectedStudent = null;
        String fileUrl = ms.fileUrls.get(ms.currentIndex);
        SchoolClass bound = getBoundClassForUser(chatId, ms.sender);
        String ex = bound != null ? "`Jasur Karimov IELTS 7.5`" : "`9-B Jasur Karimov IELTS 7.5`";
        String prompt = String.format("📌 **%d / %d rasm**:\nUshbu sertifikat kimniki? (O'quvchi va natijasi)\nNamuna: %s",
                (ms.currentIndex + 1), ms.fileUrls.size(), ex);

        List<InlineKeyboardButton[]> btnRows = new ArrayList<>();
        if (bound != null && !studentService.getStudentsByClassId(bound.getId()).isEmpty()) {
            btnRows.add(new InlineKeyboardButton[]{
                    new InlineKeyboardButton("👤 Sinfim o'quvchisidan tanlash").callbackData("album_each_pick_list")
            });
        }
        if (ms.savedCertIds.isEmpty()) {
            btnRows.add(new InlineKeyboardButton[]{
                    new InlineKeyboardButton("⏭ O'tkazib yuborish").callbackData("album_skip_photo")
            });
        } else {
            btnRows.add(new InlineKeyboardButton[]{
                    new InlineKeyboardButton("⏭ O'tkazib yuborish").callbackData("album_skip_photo"),
                    new InlineKeyboardButton("✅ Shu yerda yakunlash (" + ms.savedCertIds.size() + ")").callbackData("album_finish_now")
            });
        }
        InlineKeyboardMarkup skipMarkup = new InlineKeyboardMarkup(btnRows.toArray(new InlineKeyboardButton[0][]));

        try {
            java.io.File diskFile = getDiskFileFromUrl(fileUrl);
            if (diskFile != null && diskFile.exists()) {
                var resp = bot.execute(new SendPhoto(chatId, diskFile).caption(markdownToTelegramHtml(prompt)).parseMode(ParseMode.HTML).replyMarkup(skipMarkup));
                if (resp != null && resp.isOk()) return;
            }
        } catch (Exception ignored) {}

        sendMd(chatId, prompt, skipMarkup);
    }

    private void handleMultiPhotoStep(long chatId, String text, MultiPhotoSession ms, String sender) {
        if ("❌ Bekor qilish".equalsIgnoreCase(text.trim())) {
            cancelCollectDebounce(chatId);
            multiPhotoSessions.remove(chatId);
            pendingClassRetryByChat.remove(chatId);
            cancelKbActiveChats.remove(chatId);
            bot.execute(new SendMessage(chatId, "Jarayon bekor qilindi.").replyMarkup(getMainMenuKeyboard()));
            return;
        }
        ms.updatedAt = System.currentTimeMillis();

        if ("COLLECTING".equals(ms.mode)) {
            boolean saved = handleFastCertSubmission(chatId, text, new ArrayList<>(ms.fileUrls), sender);
            if (saved && multiPhotoSessions.get(chatId) == ms) {
                multiPhotoSessions.remove(chatId);
            }
            return;
        }

        if ("ONE_STUDENT".equals(ms.mode)) {
            boolean saved;
            if (ms.selectedStudent != null && ms.selectedClass != null) {
                // User already clicked the student button -> entire text is just the cert titles!
                List<String> lines = Arrays.stream(text.trim().split("\r?\n"))
                        .map(String::trim).filter(l -> !l.isBlank()).toList();
                saved = saveMultipleCertsForSingleStudent(chatId, ms.selectedClass, ms.selectedStudent.getFullName(),
                        lines, new ArrayList<>(ms.fileUrls), sender);
            } else {
                saved = saveAllCertsToOneStudent(chatId, text, new ArrayList<>(ms.fileUrls), sender);
            }
            if (saved && multiPhotoSessions.get(chatId) == ms) {
                multiPhotoSessions.remove(chatId);
            }
        } else if ("EACH_STUDENT".equals(ms.mode)) {
            String currentFileUrl = ms.fileUrls.get(ms.currentIndex);
            String effectiveText = text;
            if (ms.selectedStudent != null && ms.selectedClass != null) {
                effectiveText = ms.selectedClass.getCode() + " " + ms.selectedStudent.getFullName() + " - " + text.trim();
            }
            Long savedId = saveSingleCertFromText(chatId, effectiveText, currentFileUrl, sender);
            if (savedId != null) {
                ms.selectedStudent = null;
                ms.savedCertIds.add(savedId);
                ms.currentIndex++;
                askNextPhotoInQueue(chatId, ms);
            }
        }
    }

    private java.io.File getDiskFileFromUrl(String fileUrl) {
        if (fileUrl == null || fileUrl.isBlank()) return null;
        String fileName = fileUrl.replace("/uploads/", "");
        return new java.io.File(uploadDir, fileName);
    }

    /**
     * Strips leading list numbering ("1. ", "2) ", "3: ", "1 - ", "- ", "• ") WITHOUT ever stripping class codes ("9-B", "10-A") or places ("1-o'rin").
     */
    public static String stripListPrefix(String line) {
        if (line == null) return "";
        String s = line.trim();
        s = s.replaceFirst("^(?:[0-9]{1,2}[.):]\\s*|[0-9]{1,2}\\s*[-–—]\\s+)", "");
        s = s.replaceFirst("^[-–—*•]\\s+", "");
        return s.trim();
    }

    private boolean looksLikeCertText(String text, SchoolClass boundClass) {
        if (text == null || text.isBlank()) return false;
        String t = text.trim();
        String lower = t.toLowerCase(Locale.ROOT).replace('‘', '\'').replace('’', '\'').replace('ʻ', '\'').replace('ʼ', '\'');
        if (lower.startsWith("/cert") || lower.contains("sinf:") || lower.contains("o'quvchi:") || lower.contains("oquvchi:") || lower.contains("sertifikat:")) {
            return true;
        }
        if (t.matches("(?s)^(?i)(5|6|7|8|9|10|11)\\s*[-_ ]?\\s*([0-9]{2}\\s*[-_ ]?\\s*)?[a-zA-Zа-яА-ЯёЁ].*")) {
            return true;
        }
        // Also recognize student + cert text without class prefix (e.g. "Jasur Karimov IELTS 7.5" or "1. Jasur Karimov - SAT 1400")
        String firstLine = stripListPrefix(t.split("\r?\n")[0]);
        String[] scParts = splitStudentAndCert(firstLine);
        if (!scParts[1].isBlank() && isValidStudentName(scParts[0])) {
            return true;
        }
        return false;
    }

    private void sendCertGuide(long chatId, String sender) {
        SchoolClass bound = getBoundClassForUser(chatId, sender);
        String clsPrefix = bound != null ? "" : "9-B ";
        String clsHeader = bound != null ? "" : "/certs 9-B\n";
        String boundNote = bound != null
                ? "🏫 *Sinfingiz avtomatik tanlangan:* **" + bound.getCode() + " (" + bound.getLegacyCode() + ")**\n\n"
                : "";
        String msg = boundNote + String.format("""
            📋 **Sertifikat yuborishning eng qulay usullari:**

            1️⃣ **Eng tez (1 qator — rasm bilan yoki rasmdan oldin/keyin):**
            `%sJasur Karimov IELTS 7.5`

            2️⃣ **👥 Ko'p o'quvchi bir martada (Albom + Ro'yxat):**
            `%s1. Jasur Karimov - IELTS 7.5`
            `2. Malika Olimova - SAT 1400`
            `3. Ali Valiyev - Milliy B2`

            3️⃣ **Ustun shaklida (1 ta yoki bir nechta blok):**
            `Sinf: %s`
            `O'quvchi: Jasur Karimov`
            `Sertifikat: IELTS 7.5`
            `Ball: 7.5`

            💡 *Xohlasangiz avval rasmlarni tashlang, xohlasangiz avval matnni yuboring — bot o'zi avtomatik bog'lab saqlaydi!*
            """, clsPrefix, clsHeader, bound != null ? bound.getLegacyCode() : "9-B");
        sendMd(chatId, msg, getMainMenuKeyboard());
    }

    private Long saveParsedCert(long chatId, ParsedCertInfo info, String fileUrl, String sender) {
        return saveParsedCert(chatId, info, fileUrl, sender, true);
    }

    private Long saveParsedCert(long chatId, ParsedCertInfo info, String fileUrl, String sender, boolean sendReply) {
        boolean possibleDup = hasDuplicateCert(info.student.getId(), info.certTitle, info.score);

        Certificate c = new Certificate();
        c.setStudentId(info.student.getId());
        c.setCategory(info.category);
        c.setTitle(info.certTitle);
        c.setScore(info.score);
        c.setIssuer(info.issuer);
        c.setIssueDate(java.time.LocalDate.now().toString());
        c.setFileUrl(fileUrl != null ? fileUrl : "");
        c.setSubmittedBy(sender);
        prepareBotSubmittedCert(c, chatId);
        certificateService.saveCertificate(c);

        if (c.getId() != null) {
            lastCertsPerUser.put(chatId, List.of(c.getId()));
        }

        if (sendReply) {
            String dupNote = possibleDup
                    ? "\n⚠️ *Diqqat: ushbu o'quvchida xuddi shunday sertifikat bazada avval ham bor edi. Agar tasodifan ikki marta yuborilgan bo'lsa, quyidagi tugma bilan bekor qiling.*"
                    : "";
            String qrStatus = c.isQrDetected()
                    ? "Aniqlangan ✅"
                    : "Topilmadi ⚠️ (rasm tiniqligini tekshiring)";
            String msg = String.format("""
                ⏳ **Sertifikat tekshiruvga yuborildi!**

                • **O'quvchi:** %s
                • **Sinf:** %s (%s)
                • **Sertifikat:** %s
                • **Ball / Natija:** %s
                • **Tashkilot:** %s
                • **Rasm:** %s
                • **QR-kod tekshiruvi:** %s
                • **Holati:** Admin tekshiruvida ⏳ *(tasdiqlangach sizga xabar keladi)*%s
                """,
                info.student.getFullName(),
                info.schoolClass.getCode(),
                info.schoolClass.getLegacyCode(),
                info.certTitle,
                info.score,
                info.issuer,
                (fileUrl != null && !fileUrl.isBlank()) ? "Biriktirildi 📸" : "Biriktirilmadi (faqat matn)",
                qrStatus,
                dupNote
            );

            InlineKeyboardMarkup cancelMarkup = new InlineKeyboardMarkup(
                new InlineKeyboardButton[]{
                    new InlineKeyboardButton("❌ Xatolik ketdi (Bekor qilish)").callbackData("cancel_last_cert"),
                    new InlineKeyboardButton("➕ Yana qo'shish").callbackData("wiz_restart")
                }
            );
            sendMd(chatId, msg, cancelMarkup);
            restoreMainMenuIfCancelActive(chatId);
        }
        return c.getId();
    }

    private void handleCancelLastCert(long chatId) {
        List<Long> lastIds = lastCertsPerUser.remove(chatId);
        if (lastIds == null || lastIds.isEmpty()) {
            bot.execute(new SendMessage(chatId, "ℹ️ Bekor qilish uchun yaqinda kiritilgan sertifikat topilmadi.\nAgar saytdagi ma'lumotni o'zgartirmoqchi bo'lsangiz, tizim administratori (Mr_Life) uni boshqaruv portalida to'g'ridan-to'g'ri tahrirlashi mumkin:\n🌐 http://sergeli-analytics.duckdns.org")
                    .replyMarkup(getMainMenuKeyboard()));
            return;
        }

        int deleted = 0;
        for (Long id : lastIds) {
            if (certificateService.deleteCertificate(id)) {
                deleted++;
            }
        }
        if (deleted > 0) {
            sendMd(chatId, "🗑 **Oxirgi yuborilgan " + deleted + " ta sertifikat muvaffaqiyatli bekor qilindi va tizimdan o'chirildi!**\n\nEndi to'g'ri ma'lumotlar bilan qaytadan rasm va izoh yuborishingiz mumkin.", getMainMenuKeyboard());
        } else {
            bot.execute(new SendMessage(chatId, "⚠️ Sertifikatni o'chirishda xatolik yuz berdi yoki u allaqachon o'chirilgan.")
                    .replyMarkup(getMainMenuKeyboard()));
        }
    }

    private static final Set<String> NON_NAME_TOKENS = Set.of(
            "ielts", "sat", "act", "cefr", "dtm", "milliy", "cambridge", "toefl", "duolingo",
            "goethe", "testdaf", "topik", "hsk", "dele", "delf", "academic", "general",
            "python", "java", "javascript", "frontend", "backend", "cyber", "cybersecurity",
            "cs50", "dasturlash", "coding", "robototexnika", "google", "meta", "aws", "cisco", "microsoft",
            "olimpiada", "olimpiadasi", "olympiad", "diplom", "diplomi", "faxriy", "yorliq",
            "matematika", "fizika", "kimyo", "biologiya", "informatika", "ingliz", "rus", "nemis",
            "tarix", "geografiya", "adabiyot", "ona", "tili", "tuman", "shahar", "viloyat", "respublika",
            "taekvondo", "futbol", "shaxmat", "zakovat", "sport", "medali", "medal", "kubogi", "sertifikati"
    );

    public static boolean isValidStudentName(String name) {
        if (name == null) return false;
        String clean = name.trim().replaceAll("\\s+", " ");
        if (clean.length() < 4) return false;

        String lower = clean.toLowerCase(Locale.ROOT);
        if (lower.contains("f.i.sh") || lower.contains("fish") || lower.contains("o'quvchi")
                || lower.contains("oquvchi") || lower.contains("namuna") || lower.contains("example")
                || lower.contains("admin") || lower.contains("talaba")
                || lower.contains("sertifikat") || lower.contains("ball")
                || lower.contains("sinf") || lower.contains("familiya")) {
            return false;
        }

        if (clean.matches(".*\\d.*")) {
            return false;
        }

        // Allow Latin, Cyrillic (incl. Uzbek ў қ ғ ҳ), Uzbek apostrophes (straight ', backtick `, modifier ʻ ʼ, and curly ‘ ’ from iOS/Android)
        if (!clean.matches("^[a-zA-Zа-яА-ЯёЁўЎқҚғҒҳҲoʻoʼgʻgʼʻʼ'‘’`\\.\\-\\s]+$")) {
            return false;
        }

        // Require at least 2 words (surname + first name), each having >= 2 letters, and reject certificate/subject phrases!
        String[] parts = clean.split("\\s+");
        if (parts.length < 2) {
            return false;
        }
        int validWords = 0;
        for (String p : parts) {
            String normWord = FuzzyMatcher.normalize(p).replaceAll("[^a-z]", "");
            if (NON_NAME_TOKENS.contains(normWord)) {
                return false;
            }
            String lettersOnly = p.replaceAll("[^a-zA-Zа-яА-ЯёЁўЎқҚғҒҳҲ]", "");
            if (lettersOnly.length() >= 2) {
                validWords++;
            }
        }
        return validWords >= 2;
    }

    /**
     * Splits inline multi-certificate strings like "IELTS 7.5, SAT 1400, CEFR B2" or "IELTS 7.5; Python 95%"
     * without breaking decimal commas like "IELTS 7,5".
     */
    public static List<String> splitMultipleCertTitles(String certDetails) {
        if (certDetails == null || certDetails.isBlank()) return List.of();
        String trimmed = certDetails.trim();
        // Split on semicolon, OR comma NOT between two digits (so "7,5" stays intact while "IELTS 7.5,SAT 1400" and "IELTS 7.5, SAT 1400" both split!)
        String[] raw = trimmed.split("\\s*;\\s*|(?<!\\d)\\s*,\\s*(?!\\d)|(?<=\\d)\\s*,\\s*(?=[a-zA-Zа-яА-ЯёЁўЎқҚғҒҳҲ])");
        List<String> out = new ArrayList<>();
        for (String piece : raw) {
            String clean = piece.trim();
            if (clean.length() >= 2) out.add(clean);
        }
        return out.isEmpty() ? List.of(trimmed) : out;
    }

    // Known certificate keywords used to split student name from certificate title when user omits "-"
    private static final java.util.regex.Pattern CERT_KEYWORD_START_PATTERN = java.util.regex.Pattern.compile(
            "(?i)(?:^|\\s)(ielts|sat|act|cefr|dtm|milliy|cambridge|toefl|duolingo|goethe|testdaf|topik|hsk|dele|delf|"
            + "it|python|java|javascript|js|frontend|front-end|backend|back-end|cyber|cybersecurity|cs50|dasturlash|coding|robototexnika|"
            + "olimpiada|olympiad|matematika|fizika|kimyo|biologiya|informatika|ingliz|rus|nemis|tarix|geografiya|"
            + "sertifikat|certificate|diplom|faxriy|google|meta|aws|microsoft|cisco|"
            + "a1|a2|b1|b2\\+?|c1\\+?|c2|1-o['‘’ʻʼ]?rin|2-o['‘’ʻʼ]?rin|3-o['‘’ʻʼ]?rin)(?=\\s|$|\\d|[+\\-.,:])"
    );

    private static final java.util.regex.Pattern CLASS_TOKEN_PATTERN = java.util.regex.Pattern.compile(
            "(?i)(?:^|\\s)((?:5|6|7|8|9|10|11)\\s*[-_ ]?\\s*(?:[0-9]{2}\\s*[-_ ]?\\s*)?[aAbBvVgGdDeEаАбБвВгГдДеЕ])(?![a-zA-Zа-яА-ЯёЁ'‘’ʻʼ0-9])"
    );

    private static final java.util.regex.Pattern SCORE_PATTERN = java.util.regex.Pattern.compile(
            "(?i)(?:(?<=\\s)|^)(100%|\\d{1,2}(?:\\.\\d)?%|1600|1[0-5][0-9]{2}|[4-9]\\.[05]|[4-9]\\.[0-9]|[A-C][1-2]\\+?|1-o['‘’ʻʼ]?rin|2-o['‘’ʻʼ]?rin|3-o['‘’ʻʼ]?rin|100|[1-9][0-9]{1,2}|[4-9])(?=\\s|$|[,.)])"
    );

    public static String extractScore(String text) {
        if (text == null || text.isBlank()) return "-";
        java.util.regex.Matcher m = SCORE_PATTERN.matcher(text.trim());
        String found = null;
        while (m.find()) {
            found = m.group(1);
        }
        return found != null ? found : "-";
    }

    public static String inferIssuer(String category, String certText) {
        String n = FuzzyMatcher.normalize(certText != null ? certText : "");
        if ("IELTS".equals(category) || n.contains("ielts")) return "British Council / IDP";
        if (n.contains("milliy") || n.contains("dtm") || "CEFR".equals(category)) return "Bilim va malakalarni baholash agentligi (DTM)";
        if ("SAT".equals(category) || n.matches(".*\\bsat\\b.*")) return "College Board";
        if (n.contains("toefl")) return "ETS (TOEFL)";
        if (n.contains("duolingo")) return "Duolingo English Test";
        if (n.contains("goethe")) return "Goethe-Institut";
        if (n.contains("google")) return "Google";
        if ("IT".equals(category)) return "IT Park / IT Academy";
        if ("OLIMPIADA".equals(category)) return "Ixtisoslashtirilgan ta'lim muassasalari agentligi";
        return "Sergeli TIM";
    }

    /**
     * Splits a single certificate entry line (after optional class code removal) into [studentName, certDetails].
     * Never splits inside hyphenated tokens like "9-B", "1-o'rin", or "Front-End".
     */
    public static String[] splitStudentAndCert(String rawLine) {
        if (rawLine == null || rawLine.isBlank()) return new String[]{"", ""};
        String line = rawLine.trim();

        // 1. Explicit spaced separator: " - ", " – ", " — ", " | ", or ":"
        java.util.regex.Matcher sep = java.util.regex.Pattern.compile("\\s+[-–—|]\\s+|\\s*:\\s*").matcher(line);
        if (sep.find()) {
            String left = line.substring(0, sep.start()).trim();
            String right = line.substring(sep.end()).trim();
            if (!left.isBlank() && !right.isBlank()) {
                return new String[]{left, right};
            }
        }

        // 1.5 Comma separator when left side is a valid student name (e.g. "Hayot Hayotov, IELTS 7.5")
        int commaIdx = line.indexOf(',');
        if (commaIdx > 0) {
            String left = line.substring(0, commaIdx).trim();
            String right = line.substring(commaIdx + 1).trim();
            if (!right.isBlank() && isValidStudentName(left)) {
                return new String[]{left, right};
            }
        }

        // 2. Known certificate keyword boundary (IELTS, SAT, CEFR, IT, Olimpiada, Matematika, TOEFL, Diplom, B2, etc.)
        java.util.regex.Matcher kw = CERT_KEYWORD_START_PATTERN.matcher(line);
        if (kw.find() && kw.start() > 0) {
            int splitPos = kw.start(1);
            String left = line.substring(0, splitPos).replaceAll("[-–—:,•]+$", "").trim();
            String right = line.substring(splitPos).trim();
            if (!left.isBlank() && !right.isBlank()) {
                return new String[]{left, right};
            }
        }

        // 3. Fallback: if trailing score token exists (e.g. "Jasur Karimov Matematika 95%"), keep first 2 words as name if valid
        java.util.regex.Matcher sc = SCORE_PATTERN.matcher(line);
        if (sc.find() && sc.start() > 0) {
            String beforeScore = line.substring(0, sc.start()).trim();
            String[] words = beforeScore.split("\\s+");
            if (words.length >= 3) {
                String candidateName = words[0] + " " + words[1];
                if (isValidStudentName(candidateName)) {
                    String rest = line.substring(candidateName.length()).trim();
                    return new String[]{candidateName, rest};
                }
            } else if (words.length == 2 && isValidStudentName(beforeScore)) {
                return new String[]{beforeScore, line.substring(sc.start()).trim()};
            }
        }

        return new String[]{line, ""};
    }

    /**
     * Extracts leading/embedded class code from a line and returns [rawClassOrNull, remainingLine].
     */
    public static String[] extractClassFromLine(String line) {
        if (line == null || line.isBlank()) return new String[]{null, ""};
        java.util.regex.Matcher m = CLASS_TOKEN_PATTERN.matcher(line);
        if (m.find()) {
            String rawClass = m.group(1).trim();
            String remaining = (line.substring(0, m.start(1)) + " " + line.substring(m.end(1))).replaceAll("\\s+", " ").trim();
            return new String[]{rawClass, remaining};
        }
        return new String[]{null, line.trim()};
    }

    public ParsedCertInfo parseCertInfo(String rawText) {
        return parseCertInfo(rawText, null);
    }

    public ParsedCertInfo parseCertInfo(String rawText, SchoolClass fallbackClass) {
        ParsedCertInfo info = new ParsedCertInfo();
        if (rawText == null || rawText.isBlank()) {
            info.errorMsg = "Xabar matni bo'sh.";
            return info;
        }

        String text = rawText.trim();
        // Remove leading commands like /cert or /certs
        text = text.replaceFirst("^(?i)/certs?(@[a-zA-Z0-9_]+)?\\s*", "").trim();

        List<SchoolClass> classes = classService.getAllClasses();
        Map<String, String> labeled = new HashMap<>();

        String[] lines = text.split("\n");
        for (String line : lines) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                String k = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String v = line.substring(colon + 1).trim();
                if (k.equals("sinf") || k.equals("class") || k.equals("o'quvchi") || k.equals("oquvchi")
                        || k.equals("student") || k.equals("ism") || k.equals("sertifikat")
                        || k.equals("nomi") || k.equals("cert") || k.equals("ball")
                        || k.equals("natija") || k.equals("score") || k.equals("tashkilot") || k.equals("kimdan")) {
                    labeled.put(k, v);
                }
            }
        }

        String rawClass = null;
        String rawStudent = null;
        String rawCert = null;
        String rawScore = null;
        String rawIssuer = null;

        if (!labeled.isEmpty()) {
            rawClass = labeled.getOrDefault("sinf", labeled.get("class"));
            rawStudent = labeled.getOrDefault("o'quvchi", labeled.getOrDefault("oquvchi", labeled.getOrDefault("student", labeled.get("ism"))));
            rawCert = labeled.getOrDefault("sertifikat", labeled.getOrDefault("nomi", labeled.get("cert")));
            rawScore = labeled.getOrDefault("ball", labeled.getOrDefault("natija", labeled.get("score")));
            rawIssuer = labeled.getOrDefault("tashkilot", labeled.getOrDefault("kimdan", null));
        }

        if (rawStudent == null) {
            String targetLine = stripListPrefix(lines[0].replaceAll("\r?\n", " "));

            String[] clsSplit = extractClassFromLine(targetLine);
            if (clsSplit[0] != null) {
                rawClass = clsSplit[0];
                targetLine = clsSplit[1];
            }

            // Cleanly split student name and certificate details BEFORE touching keywords/scores!
            String[] scParts = splitStudentAndCert(targetLine);
            String candidateStudent = scParts[0].replaceAll("[,•]+", " ").replaceAll("\\s+", " ").trim();
            String candidateCert = scParts[1].trim();

            if (!candidateStudent.isBlank()) {
                rawStudent = candidateStudent;
            }
            if (!candidateCert.isBlank()) {
                rawScore = extractScore(candidateCert);
                info.category = FuzzyMatcher.matchCategory(candidateCert);
                rawCert = candidateCert;
                rawIssuer = inferIssuer(info.category, candidateCert);
            }
        }

        if (info.schoolClass == null) {
            if (rawClass == null || rawClass.isBlank()) {
                if (fallbackClass != null) {
                    info.schoolClass = fallbackClass;
                } else {
                    info.errorMsg = "Sinf aniqlanmadi. Masalan: `9-B` yoki `9-02-A`.\nYoki pastdagi «🏫 Mening sinfim» tugmasi orqali sinfingizni belgilab oling.";
                    return info;
                }
            } else {
                SchoolClass matchedClass = FuzzyMatcher.matchClass(rawClass, classes);
                if (matchedClass == null) {
                    if (fallbackClass != null) {
                        info.schoolClass = fallbackClass;
                    } else {
                        info.errorMsg = "'" + rawClass + "' nomli sinf maktab bazasidan topilmadi.";
                        return info;
                    }
                } else {
                    info.schoolClass = matchedClass;
                }
            }
        }

        if (rawStudent == null || !isValidStudentName(rawStudent)) {
            info.errorMsg = "O'quvchining haqiqiy F.I.SH. (familiya va ism) noto'g'ri kiritildi yoki aniqlanmadi.\nIltimos, kamida 2 ta so'zdan iborat to'liq ism-familiya yozing (masalan: `Jasur Karimov`).";
            return info;
        }

        List<Student> students = studentService.getStudentsByClassId(info.schoolClass.getId());
        Student matchedStudent = FuzzyMatcher.matchStudent(rawStudent, students);
        if (matchedStudent == null) {
            Student ns = new Student();
            ns.setClassId(info.schoolClass.getId());
            ns.setFullName(FuzzyMatcher.toUzbekLatinIfCyrillic(rawStudent));
            ns.setGender("ERKAK");
            matchedStudent = studentService.saveStudent(ns);
        }
        info.student = matchedStudent;

        if (rawScore == null || rawScore.isBlank() || "-".equals(rawScore)) {
            rawScore = extractScore(rawCert);
        }

        if (rawCert != null && !rawCert.isBlank()) {
            info.certTitle = rawCert.trim();
        } else {
            info.certTitle = "Sertifikat" + (rawScore != null && !"-".equals(rawScore) ? " (" + rawScore + ")" : "");
        }

        if (rawScore != null && !rawScore.isBlank()) {
            info.score = rawScore.trim();
        }
        if (info.category == null || "BOSHQA".equals(info.category)) {
            info.category = FuzzyMatcher.matchCategory(info.certTitle);
        }
        if (rawIssuer != null && !rawIssuer.isBlank()) {
            info.issuer = rawIssuer.trim();
        } else {
            info.issuer = inferIssuer(info.category, info.certTitle);
        }

        info.valid = true;
        return info;
    }

    private void sendWelcome(long chatId, String sender) {
        SchoolClass bound = getBoundClassForUser(chatId, sender);
        String boundLine = bound != null
                ? String.format("\n🏫 **Biriktirilgan sinfingiz:** %s (%s)\n", bound.getCode(), bound.getLegacyCode())
                : "\n🏫 **1-qadam (Starostalar uchun):** Avval pastdagi **«🏫 Mening sinfim»** tugmasini bosib sinfingizni bir marta tanlab oling!\n";
        String sample = bound != null
                ? "`Jasur Karimov IELTS 7.5`"
                : "`9-B Jasur Karimov IELTS 7.5`";
        String msg = String.format("""
            👋 **Assalomu alaykum!**

            Bu **Sergeli TIM** rasmiy analitika va sertifikat yig'ish boti.%s
            🚀 **Qanday yuboriladi? (3 ta qulay usul):**
            1️⃣ **1 ta sertifikat:** Rasm tashlab izohiga yozing → %s
            2️⃣ **👤 1 o'quvchiga ko'p sertifikat:** Barcha rasmlarni albom qilib tashlang → **«👤 Bitta o'quvchiga»** tugmasini bosing
            3️⃣ **👥 Ko'p o'quvchiga bir martada:** 2–20 ta rasmni albom qilib tashlang va ro'yxat yozing

            👇 *Batafsil misollar uchun **«ℹ️ Yo'riqnoma»** tugmasini bosing!*
            """, boundLine, sample);
        sendMd(chatId, msg, getMainMenuKeyboard());
    }

    private InlineKeyboardMarkup getHelpTopicsKeyboard() {
        return new InlineKeyboardMarkup(
                new InlineKeyboardButton[]{
                        new InlineKeyboardButton("1️⃣ 1 ta sertifikat").callbackData("help_single"),
                        new InlineKeyboardButton("2️⃣ 1 o'quvchiga KO'P").callbackData("help_one_multi")
                },
                new InlineKeyboardButton[]{
                        new InlineKeyboardButton("3️⃣ KO'P o'quvchiga (Albom)").callbackData("help_many_students"),
                        new InlineKeyboardButton("4️⃣ Rasm va QR talabi").callbackData("help_photo_qr")
                },
                new InlineKeyboardButton[]{
                        new InlineKeyboardButton("5️⃣ Sinf, Statistika va Holat").callbackData("help_class_stats"),
                        new InlineKeyboardButton("6️⃣ Barcha buyruqlar").callbackData("help_commands")
                }
        );
    }

    private void sendHelp(long chatId) {
        String msg = """
            📖 **Sergeli TIM — Starostalar uchun to'liq yo'riqnoma**

            Quyidagi bo'limlardan keraklisini tanlang — har bir holat uchun tayyor nusxa ko'chirish namunalari berilgan:

            • **1️⃣ 1 ta sertifikat** — eng tez 1 qatorli yoki tugmali usul
            • **2️⃣ 1 o'quvchiga KO'P** — bitta o'quvchining 2–10 ta sertifikatini bir martada yuklash
            • **3️⃣ KO'P o'quvchiga (Albom)** — butun sinf sertifikatlarini 1 ta albomda topshirish
            • **4️⃣ Rasm va QR talabi** — tekshiruvdan 100% o'tish qoidalari
            • **5️⃣ Sinf, Statistika va Holat** — sinfni biriktirish va tasdiq holatini ko'rish
            • **6️⃣ Barcha buyruqlar** — `/start`, `/myclass`, `/mycerts`, `/stats`, `/cancel`
            """;
        sendMd(chatId, msg, getHelpTopicsKeyboard());
    }

    private void handleHelpCallback(long chatId, String data, String sender) {
        SchoolClass bound = getBoundClassForUser(chatId, sender);
        String cls = bound != null ? "" : "9-B ";
        String clsHdr = bound != null ? "" : "/certs 9-B\n";

        String msg = switch (data) {
            case "help_single" -> String.format("""
                1️⃣ **1 ta sertifikat yuborish (2 usul)**

                **A) Eng tez usul (1 soniyada):**
                Sertifikat rasmini (yoki PDF faylini) tanlang va izohiga (caption) yozing:
                `%sJasur Karimov IELTS 7.5`

                *(Xohlasangiz avval rasmni, keyin matnni — yoki avval matnni, keyin rasmni yuboring, bot o'zi bog'laydi!)*

                **B) Tugmalar orqali (xatosiz):**
                Pastdagi **«📑 Sertifikat yuborish»** tugmasini bosing → Sinf → O'quvchi → Yo'nalish → Ball → Rasm.
                Saqlangandan keyin **«➕ Shu o'quvchiga yana sertifikat»** tugmasi bilan davom etishingiz mumkin!
                """, cls);
            case "help_one_multi" -> String.format("""
                2️⃣ **👤 Bitta o'quvchining BIR NECHTA sertifikatini bir martada yuklash**

                **A) Eng oson usul (Albom + Ro'yxat):**
                1. O'quvchining 2, 3 yoki 10 ta sertifikat rasmini **albom qilib** (yoki ketma-ket) botga tashlang.
                2. Chiqqan **«👤 Bitta o'quvchiga»** tugmasini bosing.
                3. Quyidagicha yozib yuboring (1-rasm → 1-qator, 2-rasm → 2-qator):
                `%sJasur Karimov`
                `1. IELTS 7.5`
                `2. SAT 1450`
                `3. Matematika olimpiadasi - 1-o'rin`

                **B) Bitta qatorda (vergul bilan):**
                Rasmlarni albom qilib izohiga yozing:
                `%sJasur Karimov - IELTS 7.5, SAT 1450, CEFR B2`

                **C) Bosqichma-bosqich tugma bilan:**
                1-sertifikatni **«📑 Sertifikat yuborish»** orqali saqlang, so'ng **«➕ Shu o'quvchiga yana sertifikat»** tugmasini bosing!
                """, cls, cls);
            case "help_many_students" -> String.format("""
                3️⃣ **👥 KO'P o'quvchi sertifikatini bir martada yuklash (Starostalar uchun)**

                **A) Albom + Raqamlangan ro'yxat (Eng tez!):**
                1. Barcha sertifikat rasmlarini **albom qilib** tashlang (10 tadan ko'p bo'lsa, 2 ta albom qilib ketma-ket tashlang — bot hammasini yig'adi!).
                2. Keyin 1 ta xabarda ro'yxatni yozing (rasm tartibida):
                `%s1. Jasur Karimov - IELTS 7.5`
                `2. Malika Olimova - SAT 1450`
                `3. Ali Valiyev - CEFR B2, Python 95%%`

                *(Agar bir o'quvchida 2 ta sertifikat bo'lsa, uni 2 qator qilib ham, vergul bilan ham yozishingiz mumkin!)*

                **B) Agar tartibdan adashsangiz («Har birini alohida»):**
                Rasmlarni tashlang → **«👥 Har birini alohida»** tugmasini bosing. Bot har bir rasmni sizga bitta-bitta ko'rsatib *"Bu kimniki?"* deb so'raydi!

                ⚠️ *Agar rasmlar soni ro'yxatdan ko'p bo'lsa, ortiqcha rasmlar yo'qolmaydi — navbatda qoladi!*
                """, clsHdr);
            case "help_photo_qr" -> """
                4️⃣ **📸 Rasm talablari, QR-kod va Admin tekshiruvi**

                ✅ **Qabul qilinadigan formatlar:**
                • Tiniq **JPG / PNG / WEBP** rasm yoki **rasmiy PDF** fayl (15 MB gacha).
                • Sertifikatdagi **QR-kod**, **F.I.Sh.** va **ball/daraja** tiniq ko'rinishi shart.

                ❌ **Rad etiladigan holatlar:**
                • Sertifikat bo'lmagan rasm (ekran skrinshoti, selfi va h.k.).
                • Photoshop / Canva / oq cho'tka (zamazka) bilan o'zgartirilgan rasmlar.
                • Boshqa o'quvchining QR-kodi yoki takroriy fayl.

                🔔 **Tekshiruv qanday ishlaydi?**
                Yuborilgan har bir sertifikat **«⏳ Tekshiruvda»** holatida adminga tushadi. Admin tasdiqlasa yoki rad etsa — **sizga bot orqali darhol xabar va izoh keladi!**
                """;
            case "help_class_stats" -> """
                5️⃣ **🏫 Sinfni biriktirish, Statistika va Yuborganlarim**

                • **«🏫 Mening sinfim»** (`/myclass`) — o'z sinfingizni 1 marta belgilab oling. Shundan so'ng har safar `9-B` deb yozishingiz shart bo'lmaydi!
                • **«📋 Yuborganlarim»** (`/mycerts`) — siz yuborgan barcha sertifikatlar va ularning holati (`✅ Tasdiqlangan`, `⏳ Tekshiruvda`, `❌ Rad etilgan`).
                • **«📊 Sinfim statistikasi»** (`/stats`) — sinfingizdagi o'quvchilar va sertifikatlar ro'yxati.
                • **Tez qidiruv:** Istalgan sinf kodini yozing (masalan `10-A`) — o'sha sinf ro'yxati chiqadi.
                • **«👤 O'quvchi rasmi»** (`/photo Jasur Karimov` + rasm) — o'quvchining profil rasmini saytga qo'shish.
                • **Xato ketsa:** Darhol **«❌ Xatolik ketdi»** tugmasini yoki `/cancel` buyrug'ini bosing — oxirgi yuborilgan partiya o'chiriladi.
                """;
            case "help_commands" -> """
                6️⃣ **⌨️ Barcha buyruqlar ro'yxati**

                • `/start` — Bosh menyuga qaytish va barcha jarayonlarni tozalash
                • `/help` — Ushbu interaktiv yo'riqnomani ochish
                • `/myclass` — O'z sinfingizni biriktirish (Starosta uchun)
                • `/mycerts` — Siz yuborgan sertifikatlar holatini ko'rish
                • `/cert` — Tezkor matn shablonlarini ko'rish
                • `/stats` — Sinfingiz statistikasi va sertifikatlari
                • `/top` — Maktabning Top-10 o'quvchilari reytingi
                • `/photo` — O'quvchi shaxsiy rasmini yuklash
                • `/cancel` — Oxirgi yuborilgan sertifikat(lar)ni bekor qilish
                """;
            default -> "📖 Bo'limni tanlang:";
        };
        sendMd(chatId, msg, getHelpTopicsKeyboard());
    }

    private void startBatchUploadGuide(long chatId, String sender) {
        SchoolClass bound = getBoundClassForUser(chatId, sender);
        String clsLine = bound != null
                ? "🏫 Sinfingiz avtomatik: **" + bound.getCode() + " (" + bound.getLegacyCode() + ")**\n\n"
                : "💡 *Avval «🏫 Mening sinfim» ni tanlasangiz, sinf kodini yozish shart bo'lmaydi.*\n\n";
        String oneEx = bound != null
                ? "`Jasur Karimov`\n`1. IELTS 7.5`\n`2. SAT 1450`"
                : "`9-B Jasur Karimov`\n`1. IELTS 7.5`\n`2. SAT 1450`";
        String multiEx = bound != null
                ? "`1. Jasur Karimov - IELTS 7.5`\n`2. Malika Olimova - SAT 1450`"
                : "`/certs 9-B`\n`1. Jasur Karimov - IELTS 7.5`\n`2. Malika Olimova - SAT 1450`";
        String msg = clsLine + String.format("""
            📦 **Ko'p sertifikat yuklash rejimi (Albom / Ketma-ket)**

            📸 **1-qadam:** Hoziroq barcha sertifikat rasmlarini (2, 5, 10 yoki 20 ta) **albom qilib** yoki **ketma-ket** shu chatga tashlang!

            📝 **2-qadam:** Rasmlar yig'ilgach:
            • **👤 1 ta o'quvchiga ko'p sertifikat** bo'lsa → «👤 Bitta o'quvchiga» tugmasini bosing va yozing:
            %s

            • **👥 Har xil o'quvchilar** bo'lsa → darhol ro'yxat yozing:
            %s

            • Yoki **«👥 Har birini alohida»** tugmasini bosing — bot har bir rasmni bitta-bitta ko'rsatib so'raydi!
            """, oneEx, multiEx);
        sendMd(chatId, msg, getCancelKeyboard());
    }

    private void sendMySubmittedCerts(long chatId) {
        List<Certificate> list = certificateService.getCertificatesByChatId(chatId);
        if (list.isEmpty()) {
            sendMd(chatId, "📋 **Siz hali bot orqali sertifikat yubormagansiz.**\n\nSertifikat yuborish uchun rasm tashlang yoki **«📑 Sertifikat yuborish»** tugmasini bosing.", getMainMenuKeyboard());
            return;
        }
        long approved = list.stream().filter(c -> "TASDIQLANGAN".equalsIgnoreCase(c.getStatus()) || c.isVerified()).count();
        long pending = list.stream().filter(c -> "KUTILMOQDA".equalsIgnoreCase(c.getStatus())).count();
        long rejected = list.stream().filter(c -> "RAD_ETILGAN".equalsIgnoreCase(c.getStatus())).count();

        StringBuilder sb = new StringBuilder();
        sb.append("📋 **Siz yuborgan oxirgi sertifikatlar (").append(list.size()).append(" ta):**\n");
        sb.append("✅ Tasdiqlangan: **").append(approved).append("**  |  ⏳ Tekshiruvda: **").append(pending)
          .append("**  |  ❌ Rad etilgan: **").append(rejected).append("**\n\n");

        int limit = Math.min(list.size(), 25);
        for (int i = 0; i < limit; i++) {
            Certificate c = list.get(i);
            String st = c.getStatus() != null ? c.getStatus().toUpperCase(Locale.ROOT) : (c.isVerified() ? "TASDIQLANGAN" : "KUTILMOQDA");
            String icon = switch (st) {
                case "TASDIQLANGAN" -> "✅";
                case "RAD_ETILGAN" -> "❌";
                default -> "⏳";
            };
            sb.append(i + 1).append(". ").append(icon).append(" **").append(c.getStudentName()).append("** (")
              .append(c.getClassCode() != null ? c.getClassCode() : "-").append(") — ")
              .append(c.getTitle());
            if (c.getScore() != null && !c.getScore().isBlank() && !"-".equals(c.getScore())) {
                sb.append(" [").append(c.getScore()).append("]");
            }
            if ("RAD_ETILGAN".equals(st) && c.getReviewNote() != null && !c.getReviewNote().isBlank()) {
                sb.append("\n   _Sabab: ").append(c.getReviewNote().trim()).append("_");
            }
            sb.append("\n");
        }
        sendMd(chatId, sb.toString(), getMainMenuKeyboard());
    }

    private ReplyKeyboardMarkup getMainMenuKeyboard() {
        return new ReplyKeyboardMarkup(
                new KeyboardButton[]{new KeyboardButton("📑 Sertifikat yuborish"), new KeyboardButton("📦 Ko'p sertifikat (Albom)")},
                new KeyboardButton[]{new KeyboardButton("🏫 Mening sinfim"), new KeyboardButton("📋 Yuborganlarim")},
                new KeyboardButton[]{new KeyboardButton("📊 Sinfim statistikasi"), new KeyboardButton("🏆 Top o'quvchilar")},
                new KeyboardButton[]{new KeyboardButton("👤 O'quvchi rasmi"), new KeyboardButton("ℹ️ Yo'riqnoma")}
        ).resizeKeyboard(true);
    }

    private final ReplyKeyboardMarkup cancelKeyboardSingleton =
            new ReplyKeyboardMarkup(new KeyboardButton("❌ Bekor qilish")).resizeKeyboard(true);

    private ReplyKeyboardMarkup getCancelKeyboard() {
        return cancelKeyboardSingleton;
    }

    private void startCertWizard(long chatId, String sender) {
        UserSession s = new UserSession();
        s.mode = "CERT";
        s.step = "AWAIT_CLASS";
        sessions.put(chatId, s);

        SchoolClass bound = getBoundClassForUser(chatId, sender);
        if (bound != null) {
            InlineKeyboardMarkup kb = new InlineKeyboardMarkup(
                    new InlineKeyboardButton[]{
                            new InlineKeyboardButton("✅ Mening sinfim: " + bound.getLegacyCode()).callbackData("wiz_cls_" + bound.getCode())
                    },
                    new InlineKeyboardButton[]{
                            new InlineKeyboardButton("🏫 Boshqa sinf tanlash").callbackData("wiz_pick_class"),
                            new InlineKeyboardButton("📋 Tezkor shablonlar").callbackData("show_cert_templates")
                    }
            );
            sendMd(chatId, String.format("""
                📑 **Sertifikat kiritish (1-qadam: Sinf)**

                🏫 Biriktirilgan sinfingiz: **%s** (%s)
                👇 Tugmani bosib davom eting, boshqa sinf tanlang yoki to'g'ridan-to'g'ri sertifikat rasmini tashlang:
                """, bound.getCode(), bound.getLegacyCode()), kb);
        } else {
            InlineKeyboardMarkup kb = buildClassInlineKeyboard("wiz_cls_", null,
                    new InlineKeyboardButton[]{new InlineKeyboardButton("📋 Tezkor shablonlar (Ko'p sertifikat)").callbackData("show_cert_templates")});
            sendMd(chatId, """
                📑 **Sertifikat kiritish (1-qadam: Sinfni tanlang)**

                👇 Pastdan sinfni bosing (yoki sinf kodini yozing, yoxud to'g'ridan-to'g'ri rasm tashlang):
                """, kb);
        }
    }

    private void startPhotoWizard(long chatId, String sender) {
        UserSession s = new UserSession();
        s.mode = "STUDENT_PHOTO";
        s.step = "AWAIT_CLASS";
        sessions.put(chatId, s);

        SchoolClass bound = getBoundClassForUser(chatId, sender);
        InlineKeyboardMarkup kb = buildClassInlineKeyboard("wiz_cls_", bound, null);
        sendMd(chatId, "👤 **O'quvchi rasmini biriktirish (1-qadam)**\nO'quvchi qaysi sinfda o'qiydi? Pastdan bosing yoki yozing (masalan: `9-B`):", kb);
    }

    private void proceedWizardAfterClassSelected(long chatId, SchoolClass matched, UserSession session) {
        session.schoolClass = matched;
        session.step = "AWAIT_STUDENT";

        List<Student> students = studentService.getStudentsByClassId(matched.getId());
        List<InlineKeyboardButton[]> rows = new ArrayList<>();
        int maxBtns = Math.min(students.size(), 24);
        for (int i = 0; i < maxBtns; i += 2) {
            if (i + 1 < maxBtns) {
                rows.add(new InlineKeyboardButton[]{
                        new InlineKeyboardButton(students.get(i).getFullName()).callbackData("wiz_st_" + students.get(i).getId()),
                        new InlineKeyboardButton(students.get(i + 1).getFullName()).callbackData("wiz_st_" + students.get(i + 1).getId())
                });
            } else {
                rows.add(new InlineKeyboardButton[]{
                        new InlineKeyboardButton(students.get(i).getFullName()).callbackData("wiz_st_" + students.get(i).getId())
                });
            }
        }

        String msg = String.format("✅ Sinf: **%s (%s)**\n\n📌 **2-qadam:** %s\n*(Yangi o'quvchi bo'lsa, to'liq familiya va ismini yozib yuboring — masalan: `Jasur Karimov`)*",
                matched.getCode(), matched.getLegacyCode(),
                students.isEmpty() ? "O'quvchining familiyasi va ismini yozing:" : "Pastdan o'quvchini bosing yoki yangi ism yozing:");
        if (!rows.isEmpty()) {
            sendMd(chatId, msg, new InlineKeyboardMarkup(rows.toArray(new InlineKeyboardButton[0][])));
        } else {
            sendMd(chatId, msg, getCancelKeyboard());
        }
    }

    private void proceedWizardAfterStudentSelected(long chatId, Student matched, UserSession session) {
        session.student = matched;
        if ("STUDENT_PHOTO".equals(session.mode)) {
            session.step = "AWAIT_STUDENT_PHOTO";
            sendMd(chatId, "📸 Endi **" + matched.getFullName() + "** ning shaxsiy rasmini yuboring (foto yoki fayl):", getCancelKeyboard());
        } else {
            session.step = "AWAIT_CATEGORY";
            InlineKeyboardMarkup kb = new InlineKeyboardMarkup(
                    new InlineKeyboardButton[]{
                            new InlineKeyboardButton("🇬🇧 IELTS").callbackData("wiz_cat_IELTS"),
                            new InlineKeyboardButton("📜 CEFR / Milliy").callbackData("wiz_cat_CEFR")
                    },
                    new InlineKeyboardButton[]{
                            new InlineKeyboardButton("🇺🇸 SAT").callbackData("wiz_cat_SAT"),
                            new InlineKeyboardButton("💻 IT / Dasturlash").callbackData("wiz_cat_IT")
                    },
                    new InlineKeyboardButton[]{
                            new InlineKeyboardButton("🥇 Olimpiada").callbackData("wiz_cat_OLIMPIADA"),
                            new InlineKeyboardButton("📚 Fan / Boshqa").callbackData("wiz_cat_FAN")
                    }
            );
            sendMd(chatId, "✅ O'quvchi: **" + matched.getFullName() + "**\n\n📌 **3-qadam:** Sertifikat yo'nalishini tanlang (yoki yozing):", kb);
        }
    }

    private void proceedWizardAfterCategorySelected(long chatId, String category, UserSession session) {
        session.category = category;
        session.step = "AWAIT_TITLE";

        InlineKeyboardMarkup kb = switch (category) {
            case "IELTS" -> new InlineKeyboardMarkup(new InlineKeyboardButton[]{
                    new InlineKeyboardButton("IELTS Academic").callbackData("wiz_title_IELTS Academic"),
                    new InlineKeyboardButton("IELTS General").callbackData("wiz_title_IELTS General")
            });
            case "CEFR" -> new InlineKeyboardMarkup(
                    new InlineKeyboardButton[]{
                            new InlineKeyboardButton("Milliy sertifikat").callbackData("wiz_title_Milliy sertifikat"),
                            new InlineKeyboardButton("CEFR Ingliz tili").callbackData("wiz_title_CEFR Ingliz tili")
                    },
                    new InlineKeyboardButton[]{
                            new InlineKeyboardButton("Milliy Matematika").callbackData("wiz_title_Milliy sertifikat Matematika"),
                            new InlineKeyboardButton("Milliy Ona tili").callbackData("wiz_title_Milliy sertifikat Ona tili")
                    }
            );
            case "SAT" -> new InlineKeyboardMarkup(new InlineKeyboardButton[]{
                    new InlineKeyboardButton("SAT").callbackData("wiz_title_SAT")
            });
            case "IT" -> new InlineKeyboardMarkup(new InlineKeyboardButton[]{
                    new InlineKeyboardButton("Python").callbackData("wiz_title_Python sertifikati"),
                    new InlineKeyboardButton("Front-End").callbackData("wiz_title_Front-End sertifikati"),
                    new InlineKeyboardButton("IT Park").callbackData("wiz_title_IT Park sertifikati")
            });
            case "OLIMPIADA" -> new InlineKeyboardMarkup(new InlineKeyboardButton[]{
                    new InlineKeyboardButton("Tuman olimpiadasi").callbackData("wiz_title_Tuman fan olimpiadasi"),
                    new InlineKeyboardButton("Shahar olimpiadasi").callbackData("wiz_title_Shahar fan olimpiadasi"),
                    new InlineKeyboardButton("Respublika olimpiadasi").callbackData("wiz_title_Respublika olimpiadasi")
            });
            default -> null;
        };

        String msg = "📌 **4-qadam:** Sertifikat nomini tanlang yoki o'zingiz yozing (masalan: `IELTS Academic`, `Matematika olimpiadasi`):";
        sendMd(chatId, msg, kb != null ? kb : getCancelKeyboard());
    }

    private void proceedWizardAfterTitleSelected(long chatId, String title, UserSession session) {
        session.title = title;
        session.step = "AWAIT_SCORE";

        InlineKeyboardMarkup kb = switch (session.category != null ? session.category : "") {
            case "IELTS" -> new InlineKeyboardMarkup(
                    new InlineKeyboardButton[]{
                            new InlineKeyboardButton("6.0").callbackData("wiz_score_6.0"),
                            new InlineKeyboardButton("6.5").callbackData("wiz_score_6.5"),
                            new InlineKeyboardButton("7.0").callbackData("wiz_score_7.0")
                    },
                    new InlineKeyboardButton[]{
                            new InlineKeyboardButton("7.5").callbackData("wiz_score_7.5"),
                            new InlineKeyboardButton("8.0").callbackData("wiz_score_8.0"),
                            new InlineKeyboardButton("8.5").callbackData("wiz_score_8.5")
                    }
            );
            case "CEFR" -> new InlineKeyboardMarkup(
                    new InlineKeyboardButton[]{
                            new InlineKeyboardButton("B1").callbackData("wiz_score_B1"),
                            new InlineKeyboardButton("B2").callbackData("wiz_score_B2"),
                            new InlineKeyboardButton("B2+").callbackData("wiz_score_B2+")
                    },
                    new InlineKeyboardButton[]{
                            new InlineKeyboardButton("C1").callbackData("wiz_score_C1"),
                            new InlineKeyboardButton("A+").callbackData("wiz_score_A+"),
                            new InlineKeyboardButton("A").callbackData("wiz_score_A")
                    }
            );
            case "OLIMPIADA", "FAN" -> new InlineKeyboardMarkup(new InlineKeyboardButton[]{
                    new InlineKeyboardButton("🥇 1-o'rin").callbackData("wiz_score_1-o'rin"),
                    new InlineKeyboardButton("🥈 2-o'rin").callbackData("wiz_score_2-o'rin"),
                    new InlineKeyboardButton("🥉 3-o'rin").callbackData("wiz_score_3-o'rin")
            });
            default -> null;
        };

        String msg = "📌 **5-qadam:** Olingan ball yoki natijani tanlang yoki yozing (masalan: `7.5`, `1450`, `B2`, `1-o'rin`):";
        sendMd(chatId, msg, kb != null ? kb : getCancelKeyboard());
    }

    private void saveWizardMultiplePhotos(long chatId, UserSession session, List<String> fileUrls, String sender) {
        if (fileUrls == null || fileUrls.isEmpty()) return;
        if (fileUrls.size() >= 2) {
            sendMd(chatId, "⏳ **" + fileUrls.size() + " ta rasm** qabul qilindi, tekshirilmoqda va saqlanmoqda...");
        }
        String cat = session.category != null ? session.category : "BOSHQA";
        String baseTitle = session.title != null ? session.title : "Sertifikat";
        String score = session.score != null ? session.score : "-";
        boolean possibleDup = hasDuplicateCert(session.student.getId(), baseTitle, score);

        List<Long> savedIds = new ArrayList<>();
        int qrCnt = 0;
        for (int i = 0; i < fileUrls.size(); i++) {
            Certificate cert = new Certificate();
            cert.setStudentId(session.student.getId());
            cert.setCategory(cat);
            cert.setTitle(fileUrls.size() > 1 ? baseTitle + " #" + (i + 1) : baseTitle);
            cert.setScore(score);
            cert.setIssuer(inferIssuer(cat, baseTitle));
            cert.setIssueDate(java.time.LocalDate.now().toString());
            cert.setFileUrl(fileUrls.get(i));
            cert.setSubmittedBy(sender);
            prepareBotSubmittedCert(cert, chatId);
            if (cert.isQrDetected()) qrCnt++;
            certificateService.saveCertificate(cert);
            if (cert.getId() != null) savedIds.add(cert.getId());
        }
        if (!savedIds.isEmpty()) {
            lastCertsPerUser.put(chatId, savedIds);
        }
        lastWizardClassByChat.put(chatId, session.schoolClass);
        lastWizardStudentByChat.put(chatId, session.student);
        sessions.remove(chatId);

        String dupNote = possibleDup ? "\n⚠️ *Diqqat: shunga o'xshash sertifikat bazada avval ham bor edi.*" : "";
        String qrLine = fileUrls.size() == 1
                ? (qrCnt == 1 ? "Aniqlangan ✅" : "Topilmadi ⚠️")
                : (qrCnt + " / " + fileUrls.size() + " ta");
        String success = String.format("""
            ⏳ **%s tekshiruvga yuborildi!**

            • **O'quvchi:** %s
            • **Sinf:** %s (%s)
            • **Yo'nalish:** %s
            • **Sertifikat:** %s (%s)
            • **Biriktirilgan rasmlar:** %d ta 📸
            • **QR-kod:** %s
            • **Holati:** Admin tekshiruvida ⏳ *(tasdiqlangach xabar keladi)*%s
            """,
                fileUrls.size() > 1 ? fileUrls.size() + " ta sertifikat" : "Sertifikat",
                session.student.getFullName(),
                session.schoolClass.getCode(),
                session.schoolClass.getLegacyCode(),
                cat,
                baseTitle,
                score,
                fileUrls.size(),
                qrLine,
                dupNote
        );
        InlineKeyboardMarkup afterKb = new InlineKeyboardMarkup(
                new InlineKeyboardButton[]{
                        new InlineKeyboardButton("➕ Shu o'quvchiga yana sertifikat").callbackData("wiz_same_student")
                },
                new InlineKeyboardButton[]{
                        new InlineKeyboardButton("👤 Boshqa o'quvchiga").callbackData("wiz_same_class"),
                        new InlineKeyboardButton("❌ Xatolik ketdi").callbackData("cancel_last_cert")
                }
        );
        sendMd(chatId, success, afterKb);
        restoreMainMenuIfCancelActive(chatId);
    }

    private void handleWizardStep(long chatId, String text, Update u, UserSession session, String sender) {
        List<SchoolClass> allClasses = classService.getAllClasses();

        switch (session.step) {
            case "AWAIT_CLASS" -> {
                if (text == null || text.isBlank()) {
                    sendMd(chatId, "⚠️ Iltimos, sinf kodini matn shaklida yozing yoki yuqoridagi tugmalardan birini bosing (masalan: `9-B`, `10-A`):");
                    return;
                }
                SchoolClass matched = FuzzyMatcher.matchClass(text, allClasses);
                if (matched == null) {
                    sendMd(chatId, "⚠️ Bunday sinf topilmadi. Qaytadan tekshirib kiriting (masalan: `9-B`, `11-G`, `7-01-A`):");
                    return;
                }
                proceedWizardAfterClassSelected(chatId, matched, session);
            }
            case "AWAIT_STUDENT" -> {
                if (text == null || !isValidStudentName(text)) {
                    sendMd(chatId, "⚠️ O'quvchining haqiqiy F.I.SH. (ism va familiyasi) noto'g'ri kiritildi.\nIltimos, kamida 2 ta so'zdan iborat to'liq familiya va ism kiriting (masalan: `Jasur Karimov`):");
                    return;
                }
                List<Student> students = studentService.getStudentsByClassId(session.schoolClass.getId());
                Student matched = FuzzyMatcher.matchStudent(text, students);

                if (matched == null) {
                    Student newS = new Student();
                    newS.setClassId(session.schoolClass.getId());
                    newS.setFullName(FuzzyMatcher.toUzbekLatinIfCyrillic(text.trim()));
                    newS.setGender("ERKAK");
                    matched = studentService.saveStudent(newS);
                }
                proceedWizardAfterStudentSelected(chatId, matched, session);
            }
            case "AWAIT_STUDENT_PHOTO" -> {
                if (u.message().document() != null && !isSupportedCertDocument(u.message().document())) {
                    sendMd(chatId, "⚠️ Iltimos, faqat rasm (JPG, PNG, WEBP) yuboring:");
                    return;
                }
                String photoUrl = downloadPhotoOrDoc(u);
                if (photoUrl == null) {
                    bot.execute(new SendMessage(chatId, "⚠️ Iltimos, o'quvchining rasmini yuboring (foto shaklida):"));
                    return;
                }
                studentService.updateStudentPhoto(session.student.getId(), photoUrl);
                sessions.remove(chatId);
                bot.execute(new SendMessage(chatId, "✅ Rasm muvaffaqiyatli saqlandi! " + session.student.getFullName() + " ning shaxsiy kartasiga biriktirildi.")
                        .replyMarkup(getMainMenuKeyboard()));
            }
            case "AWAIT_CATEGORY" -> {
                if (text == null || text.isBlank()) {
                    sendMd(chatId, "⚠️ Iltimos, yuqoridagi yo'nalish tugmalaridan birini bosing yoki nomini yozing (masalan: `IELTS`, `SAT`, `CEFR`, `Olimpiada`):");
                    return;
                }
                proceedWizardAfterCategorySelected(chatId, FuzzyMatcher.matchCategory(text), session);
            }
            case "AWAIT_TITLE" -> {
                if (text == null || text.isBlank()) {
                    sendMd(chatId, "⚠️ Iltimos, sertifikat nomini yozing yoki yuqoridagi tugmalardan tanlang (masalan: `IELTS Academic`, `Matematika olimpiadasi`):");
                    return;
                }
                proceedWizardAfterTitleSelected(chatId, text.trim(), session);
            }
            case "AWAIT_SCORE" -> {
                if (text == null || text.isBlank()) {
                    sendMd(chatId, "⚠️ Iltimos, ball yoki natijani yozing yoki tugmadan tanlang (masalan: `7.5`, `1450`, `B2`, `1-o'rin`):");
                    return;
                }
                session.score = text.trim();
                session.step = "AWAIT_PHOTO";
                sendMd(chatId, "📸 **6-qadam (Oxirgi):** Endi **" + session.student.getFullName() + "** ning sertifikat rasmini (yoki bir nechta sahifasini albom qilib) yuboring:", getCancelKeyboard());
            }
            case "AWAIT_PHOTO" -> {
                if (u.message().document() != null && !isSupportedCertDocument(u.message().document())) {
                    sendMd(chatId, "⚠️ Faqat **JPG, PNG, WEBP** rasm yoki **PDF** fayl qabul qilinadi! Iltimos, to'g'ri rasm yuboring:");
                    return;
                }
                String fileUrl = downloadPhotoOrDoc(u);
                if (fileUrl == null || fileUrl.isBlank()) {
                    bot.execute(new SendMessage(chatId, "⚠️ Sertifikat fotosuratini biriktirish MAJBURIY!\nIltimos, rasm yoki PDF fayl yuboring:"));
                    return;
                }
                saveWizardMultiplePhotos(chatId, session, List.of(fileUrl), sender);
            }
        }
    }

    private void handleFastCertSubmission(long chatId, String text, Update u, String sender) {
        String fileUrl = downloadPhotoOrDoc(u);
        List<String> fileUrls = (fileUrl != null) ? List.of(fileUrl) : Collections.emptyList();
        handleFastCertSubmission(chatId, text, fileUrls, sender);
    }

    /**
     * Parses one or multiple key-value template blocks ("Sinf: ...", "O'quvchi: ...", "Sertifikat: ...", "Ball: ...").
     * Splits into separate blocks on blank lines OR when a repeated primary key (sinf/student/cert) appears.
     */
    public static List<Map<String, String>> parseKeyValueBlocks(String text) {
        List<Map<String, String>> blocks = new ArrayList<>();
        if (text == null || text.isBlank()) return blocks;

        Map<String, String> current = new LinkedHashMap<>();
        String[] rawLines = text.split("\r?\n");
        for (String raw : rawLines) {
            String line = raw.trim();
            if (line.isBlank()) {
                if (!current.isEmpty()) {
                    blocks.add(current);
                    current = new LinkedHashMap<>();
                }
                continue;
            }
            if (line.matches("(?i)^/certs?(@[a-zA-Z0-9_]+)?$")) continue;
            int colonIdx = line.indexOf(':');
            if (colonIdx > 0) {
                String rawKey = line.substring(0, colonIdx).trim().toLowerCase(Locale.ROOT)
                        .replace('‘', '\'').replace('’', '\'').replace('ʻ', '\'').replace('ʼ', '\'');
                String val = line.substring(colonIdx + 1).trim();
                String normKey = switch (rawKey) {
                    case "sinf", "class" -> "sinf";
                    case "o'quvchi", "oquvchi", "student", "ism", "f.i.sh", "f.i.sh.", "fish" -> "student";
                    case "sertifikat", "nomi", "cert" -> "cert";
                    case "ball", "natija", "score" -> "score";
                    case "tashkilot", "kimdan", "issuer" -> "issuer";
                    default -> rawKey;
                };
                if (current.containsKey(normKey) && ("sinf".equals(normKey) || "student".equals(normKey) || "cert".equals(normKey))) {
                    blocks.add(current);
                    current = new LinkedHashMap<>();
                }
                current.put(normKey, val);
            }
        }
        if (!current.isEmpty()) {
            blocks.add(current);
        }
        return blocks;
    }

    boolean handleFastCertSubmission(long chatId, String text, List<String> fileUrls, String sender) {
        if (fileUrls.isEmpty()) {
            sendMd(chatId, """
                ⚠️ **Sertifikat fotosuratini biriktirish MAJBURIY!**
                
                Sertifikatni ro'yxatdan o'tkazish uchun fotosuratni biriktirish shart. Iltimos, sertifikat rasmini biriktirib, uning izohiga (caption) ma'lumotlarni yozing yoki fotosuratni botga tashlang.
                """, getMainMenuKeyboard());
            return false;
        }

        String trimmed = text.trim();
        String[] rawLines = trimmed.split("\r?\n");
        List<String> nonEmptyLines = new ArrayList<>();
        for (String l : rawLines) {
            if (!l.trim().isBlank()) nonEmptyLines.add(l.trim());
        }
        if (nonEmptyLines.isEmpty()) return false;

        SchoolClass boundClass = getBoundClassForUser(chatId, sender);

        // 1. Single-line format (handles 1 cert, comma/semicolon multi-certs for 1 student, AND multiple photos for 1 student!)
        if (nonEmptyLines.size() == 1) {
            String oneLine = nonEmptyLines.get(0);
            ParsedCertInfo singleInfo = parseCertInfo(oneLine, boundClass);
            if (!singleInfo.valid) {
                if (boundClass == null && singleInfo.errorMsg != null && singleInfo.errorMsg.startsWith("Sinf aniqlanmadi")) {
                    promptClassPickerAndRetry(chatId, oneLine, fileUrls, sender);
                    return true;
                }
                sendMd(chatId, "⚠️ " + (singleInfo.errorMsg != null ? singleInfo.errorMsg : "Ma'lumotlar aniqlanmadi.")
                        + "\n\n📌 Namuna: `" + (boundClass != null ? "Jasur Karimov IELTS 7.5" : "9-B Jasur Karimov IELTS 7.5") + "`");
                return false;
            }
            List<String> splitTitles = splitMultipleCertTitles(singleInfo.certTitle);
            if (splitTitles.size() > 1) {
                return saveMultipleCertsForSingleStudent(chatId, singleInfo.schoolClass, singleInfo.student.getFullName(), splitTitles, fileUrls, sender);
            }
            if (fileUrls.size() > 1) {
                return saveAllCertsToOneStudent(chatId, oneLine, fileUrls, sender);
            }
            saveParsedCert(chatId, singleInfo, fileUrls.get(0), sender);
            return true;
        }

        // 2. Standard template key-value format ("Sinf: 9-B", "O'quvchi: ...", "Sertifikat: ...") — supports 1 OR MULTIPLE blocks!
        String normLower = trimmed.toLowerCase(Locale.ROOT)
                .replace('‘', '\'').replace('’', '\'').replace('ʻ', '\'').replace('ʼ', '\'');
        boolean hasKeyValue = normLower.matches("(?s).*(^|\n)\\s*(sinf|class|o'quvchi|oquvchi|student|sertifikat)\\s*:.*");

        // 3. Multi-line batch (multiple students OR single student with multiple certificates)
        if (!hasKeyValue) {
            return handleBatchCertSubmission(chatId, nonEmptyLines.toArray(new String[0]), fileUrls, sender);
        }

        // 4. Multi-block Key-Value template format (e.g. 2+ copied "Sinf/O'quvchi/Sertifikat/Ball" blocks in one message!)
        List<Map<String, String>> kvBlocks = parseKeyValueBlocks(trimmed);
        if (kvBlocks.size() > 1) {
            List<SchoolClass> classes = classService.getAllClasses();
            SchoolClass lastClass = boundClass;
            Map<Long, List<Student>> studentsCache = new HashMap<>();
            List<Long> savedIds = new ArrayList<>();
            List<String> skipped = new ArrayList<>();
            int added = 0;

            StringBuilder sb = new StringBuilder();
            sb.append("✅ **Ommaviy sertifikatlar muvaffaqiyatli saqlandi!**\n\n");

            for (int bIdx = 0; bIdx < kvBlocks.size(); bIdx++) {
                Map<String, String> blk = kvBlocks.get(bIdx);
                String bClass = blk.get("sinf");
                String bStudent = blk.get("student");
                String bCert = blk.get("cert");
                String bScore = blk.get("score");
                String bIssuer = blk.get("issuer");

                SchoolClass matchedClass = (bClass != null && !bClass.isBlank())
                        ? FuzzyMatcher.matchClass(bClass, classes)
                        : lastClass;
                if (matchedClass != null) lastClass = matchedClass;

                if (matchedClass == null) {
                    skipped.add((bIdx + 1) + "-blok: sinf aniqlanmadi");
                    continue;
                }
                if (bStudent == null || !isValidStudentName(bStudent)) {
                    skipped.add((bIdx + 1) + "-blok (" + (bStudent != null ? bStudent : "bo'sh") + "): o'quvchi F.I.SH. noto'g'ri");
                    continue;
                }
                if (bCert == null || bCert.isBlank()) {
                    skipped.add((bIdx + 1) + "-blok (" + bStudent + "): sertifikat nomi ko'rsatilmagan");
                    continue;
                }

                List<Student> clsStudents = studentsCache.computeIfAbsent(
                        matchedClass.getId(), cid -> new ArrayList<>(studentService.getStudentsByClassId(cid)));
                Student matchedStudent = FuzzyMatcher.matchStudent(bStudent, clsStudents);
                if (matchedStudent == null) {
                    Student ns = new Student();
                    ns.setClassId(matchedClass.getId());
                    ns.setFullName(FuzzyMatcher.toUzbekLatinIfCyrillic(bStudent));
                    ns.setGender("ERKAK");
                    matchedStudent = studentService.saveStudent(ns);
                    if (matchedStudent != null) clsStudents.add(matchedStudent);
                }

                String cat = FuzzyMatcher.matchCategory(bCert);
                String sc = (bScore != null && !bScore.isBlank()) ? bScore : extractScore(bCert);
                String iss = (bIssuer != null && !bIssuer.isBlank()) ? bIssuer : inferIssuer(cat, bCert);
                String fUrl = added < fileUrls.size() ? fileUrls.get(added) : fileUrls.get(0);

                Certificate c = new Certificate();
                c.setStudentId(matchedStudent.getId());
                c.setCategory(cat);
                c.setTitle(bCert);
                c.setScore(sc);
                c.setIssuer(iss);
                c.setIssueDate(java.time.LocalDate.now().toString());
                c.setFileUrl(fUrl != null ? fUrl : "");
                c.setSubmittedBy(sender);
                prepareBotSubmittedCert(c, chatId);
                certificateService.saveCertificate(c);
                if (c.getId() != null) savedIds.add(c.getId());

                added++;
                sb.append(added).append(". **").append(matchedStudent.getFullName()).append("** (")
                        .append(matchedClass.getLegacyCode()).append(") — ")
                        .append(bCert);
                if (!"-".equals(sc)) sb.append(" [").append(sc).append("]");
                sb.append(c.isQrDetected() ? " [QR ✅]" : " [QR ⚠️]");
                sb.append("\n");
            }

            if (added == 0) {
                sendMd(chatId, "⚠️ Hech qanday sertifikat saqlanmadi:\n• " + String.join("\n• ", skipped));
                return false;
            }
            if (!savedIds.isEmpty()) lastCertsPerUser.put(chatId, savedIds);

            sb.append("\n• **Tekshiruvga yuborildi:** ").append(added).append(" ta sertifikat (").append(fileUrls.size()).append(" ta rasm) ⏳\n• *Admin tasdiqlagach sizga xabar keladi.*");
            if (!skipped.isEmpty()) {
                sb.append("\n\n⚠️ **Saqlanmagan bloklar (").append(skipped.size()).append(" ta):**\n• ")
                        .append(String.join("\n• ", skipped));
            }
            InlineKeyboardMarkup cancelMarkup = new InlineKeyboardMarkup(
                new InlineKeyboardButton("❌ Xatolik ketdi (Oxirgi " + added + " tasini bekor qilish)").callbackData("cancel_last_cert")
            );
            sendMd(chatId, sb.toString(), cancelMarkup);
            return true;
        }

        // 5. Single Key-value template block ("Sinf: 9-B", "O'quvchi: ...", etc.)
        Map<String, String> map = kvBlocks.isEmpty() ? new HashMap<>() : kvBlocks.get(0);
        List<String> extraCerts = new ArrayList<>();

        for (String line : nonEmptyLines) {
            if (!line.contains(":") && (line.matches("^[0-9]{1,2}[.)]\\s+.*") || line.matches("^[0-9]{1,2}\\s*[-–—]\\s+.*") || line.startsWith("- ") || line.startsWith("• "))) {
                extraCerts.add(stripListPrefix(line));
            }
        }

        String rawClass = map.get("sinf");
        String rawStudent = map.get("student");
        String rawCert = map.get("cert");
        String rawScore = map.get("score");
        String rawIssuer = map.get("issuer");

        if ((rawClass == null && boundClass == null) || rawStudent == null || (rawCert == null && extraCerts.isEmpty())) {
            sendMd(chatId, """
                ⚠️ **Format bo'yicha yo'riqnoma:**
                
                **1) Bitta sertifikat (Fotosurat ilova qiling):**
                /cert
                Sinf: 9-B
                O'quvchi: [Familiya Ism]
                Sertifikat: IELTS Academic 7.5
                Ball: 7.5
                
                **2) Bitta o'quvchiga bir nechta sertifikat:**
                /cert 9-B [Familiya Ism]
                1. IELTS Academic 7.5
                2. SAT 1400
                3. IT Python sertifikati
                
                **3) Butun sinf bo'yicha bir martada (Ommaviy):**
                /certs 9-B
                1. [Familiya Ism] - IELTS 7.5
                2. [Familiya Ism] - SAT 1400
                3. [Familiya Ism] - Milliy sertifikat B2
                """);
            return false;
        }

        if (!isValidStudentName(rawStudent)) {
            sendMd(chatId, "⚠️ O'quvchining haqiqiy F.I.SH. (familiya va ism) noto'g'ri kiritildi.\nIltimos, kamida 2 ta so'zdan iborat haqiqiy ism-familiya kiriting (masalan: `Jasur Karimov`).");
            return false;
        }

        List<SchoolClass> classes = classService.getAllClasses();
        SchoolClass matchedClass = (rawClass != null && !rawClass.isBlank()) ? FuzzyMatcher.matchClass(rawClass, classes) : boundClass;
        if (matchedClass == null) {
            bot.execute(new SendMessage(chatId, "⚠️ '" + rawClass + "' nomli sinf topilmadi. Qaytadan tekshiring."));
            return false;
        }

        List<Student> students = studentService.getStudentsByClassId(matchedClass.getId());
        Student matchedStudent = FuzzyMatcher.matchStudent(rawStudent, students);
        if (matchedStudent == null) {
            Student ns = new Student();
            ns.setClassId(matchedClass.getId());
            ns.setFullName(FuzzyMatcher.toUzbekLatinIfCyrillic(rawStudent));
            ns.setGender("ERKAK");
            matchedStudent = studentService.saveStudent(ns);
        }

        String mainFileUrl = fileUrls.get(0);
        List<Certificate> savedList = new ArrayList<>();
        if (rawCert != null && !rawCert.isBlank()) {
            String cat = FuzzyMatcher.matchCategory(rawCert);
            String sc = (rawScore != null && !rawScore.isBlank()) ? rawScore : extractScore(rawCert);
            Certificate c = new Certificate();
            c.setStudentId(matchedStudent.getId());
            c.setCategory(cat);
            c.setTitle(rawCert);
            c.setScore(sc);
            c.setIssuer(rawIssuer != null && !rawIssuer.isBlank() ? rawIssuer : inferIssuer(cat, rawCert));
            c.setIssueDate(java.time.LocalDate.now().toString());
            c.setFileUrl(mainFileUrl);
            c.setSubmittedBy(sender);
            prepareBotSubmittedCert(c, chatId);
            certificateService.saveCertificate(c);
            savedList.add(c);
        }

        for (int i = 0; i < extraCerts.size(); i++) {
            String extra = extraCerts.get(i);
            String cTitle = extra;
            String cScore = extractScore(extra);
            if (extra.contains(" - ")) {
                String[] p = extra.split("\\s+[-–—]\\s+", 2);
                cTitle = p[0].trim();
                cScore = p[1].trim();
            }
            int fileIdx = (rawCert != null && !rawCert.isBlank()) ? (i + 1) : i;
            String extraFileUrl = (fileIdx < fileUrls.size()) ? fileUrls.get(fileIdx) : mainFileUrl;
            String cat = FuzzyMatcher.matchCategory(cTitle);

            Certificate c = new Certificate();
            c.setStudentId(matchedStudent.getId());
            c.setCategory(cat);
            c.setTitle(cTitle);
            c.setScore(cScore);
            c.setIssuer(rawIssuer != null && !rawIssuer.isBlank() ? rawIssuer : inferIssuer(cat, cTitle));
            c.setIssueDate(java.time.LocalDate.now().toString());
            c.setFileUrl(extraFileUrl);
            c.setSubmittedBy(sender);
            prepareBotSubmittedCert(c, chatId);
            certificateService.saveCertificate(c);
            savedList.add(c);
        }

        if (extraCerts.isEmpty() && fileUrls.size() > 1) {
            for (int i = 1; i < fileUrls.size(); i++) {
                String cat = FuzzyMatcher.matchCategory(rawCert);
                Certificate c = new Certificate();
                c.setStudentId(matchedStudent.getId());
                c.setCategory(cat);
                c.setTitle((rawCert != null ? rawCert : "Sertifikat") + " #" + (i + 1));
                c.setScore(rawScore != null ? rawScore : "-");
                c.setIssuer(rawIssuer != null && !rawIssuer.isBlank() ? rawIssuer : inferIssuer(cat, rawCert));
                c.setIssueDate(java.time.LocalDate.now().toString());
                c.setFileUrl(fileUrls.get(i));
                c.setSubmittedBy(sender);
                prepareBotSubmittedCert(c, chatId);
                certificateService.saveCertificate(c);
                savedList.add(c);
            }
        }

        List<Long> savedIds = savedList.stream().map(Certificate::getId).filter(Objects::nonNull).toList();
        if (!savedIds.isEmpty()) {
            lastCertsPerUser.put(chatId, savedIds);
        }

        StringBuilder reply = new StringBuilder();
        reply.append("⏳ **Tekshiruvga yuborildi!**\n\n");
        reply.append("• **Sinf:** ").append(matchedClass.getCode()).append(" (").append(matchedClass.getLegacyCode()).append(")\n");
        reply.append("• **O'quvchi:** ").append(matchedStudent.getFullName()).append("\n");
        reply.append("• **Yuborilgan sertifikatlar (").append(savedList.size()).append(" ta):**\n");
        for (int i = 0; i < savedList.size(); i++) {
            Certificate sc = savedList.get(i);
            reply.append("  ").append(i + 1).append(". ").append(sc.getTitle()).append(" (Ball: ").append(sc.getScore()).append(")")
                    .append(sc.isQrDetected() ? " [QR ✅]" : " [QR ⚠️]").append("\n");
        }
        reply.append("• **Fayllar:** ").append(fileUrls.size()).append(" ta rasm biriktirildi 📸\n");
        reply.append("• **Holati:** Admin tekshiruvida ⏳ *(tasdiqlangach sizga xabar keladi)*\n");

        InlineKeyboardMarkup cancelMarkup = new InlineKeyboardMarkup(
            new InlineKeyboardButton("❌ Xatolik ketdi (Oxirgisini bekor qilish)").callbackData("cancel_last_cert")
        );
        sendMd(chatId, reply.toString(), cancelMarkup);
        return true;
    }

    private boolean handleBatchCertSubmission(long chatId, String[] lines, List<String> fileUrls, String sender) {
        if (fileUrls.isEmpty()) {
            sendMd(chatId, """
                ⚠️ **Sertifikat fotosuratini biriktirish MAJBURIY!**
                
                Sertifikatni ro'yxatdan o'tkazish uchun fotosurat(lar)ni biriktirib yuboring.
                """, getMainMenuKeyboard());
            return false;
        }

        List<String> cleanLines = new ArrayList<>();
        for (String l : lines) {
            String tr = l.trim();
            if (!tr.isBlank()) cleanLines.add(tr);
        }
        if (cleanLines.isEmpty()) {
            bot.execute(new SendMessage(chatId, "⚠️ Hech qanday ma'lumot topilmadi.").replyMarkup(getMainMenuKeyboard()));
            return false;
        }

        List<SchoolClass> classes = classService.getAllClasses();
        SchoolClass boundClass = getBoundClassForUser(chatId, sender);

        String firstLine = cleanLines.get(0);
        boolean explicitMultiStudentCmd = firstLine.toLowerCase(Locale.ROOT).startsWith("/certs");
        String firstWithoutCmd = firstLine.replaceFirst("^(?i)/certs?(@[a-zA-Z0-9_]+)?\\s*", "").trim();

        SchoolClass defaultClass = null;
        int contentStartIndex = 0;
        String headerStudentName = null;

        // Inspect line 1 to see if it is a header (class only, OR class + student name, OR just student name with bound class, OR an actual data line!)
        if (firstWithoutCmd.isBlank() && cleanLines.size() > 1) {
            // Line 1 was just "/certs" or "/cert"
            contentStartIndex = 1;
            String line2 = cleanLines.get(1).replaceFirst("^(?i)sinf:\\s*", "").trim();
            String[] cls2 = extractClassFromLine(line2);
            if (cls2[0] != null) {
                defaultClass = FuzzyMatcher.matchClass(cls2[0], classes);
                if (cls2[1].isBlank()) {
                    contentStartIndex = 2;
                } else if (isValidStudentName(cls2[1]) && splitStudentAndCert(cls2[1])[1].isBlank()) {
                    headerStudentName = cls2[1];
                    contentStartIndex = 2;
                }
            }
        } else {
            String line1NoNum = stripListPrefix(firstWithoutCmd);
            String[] cls1 = extractClassFromLine(line1NoNum);
            SchoolClass line1Class = cls1[0] != null ? FuzzyMatcher.matchClass(cls1[0], classes) : null;
            String rem1 = line1Class != null ? cls1[1] : line1NoNum;
            String[] split1 = splitStudentAndCert(rem1);

            if (line1Class != null && rem1.isBlank()) {
                // Header is ONLY a class code, e.g. "/certs 9-B" or "9-B"
                defaultClass = line1Class;
                contentStartIndex = 1;
            } else if (!explicitMultiStudentCmd && split1[1].isBlank() && isValidStudentName(rem1)) {
                // Header is ONLY a student name (with or without class), e.g. "/cert 9-B Jasur Karimov" or "Jasur Karimov"
                defaultClass = line1Class != null ? line1Class : boundClass;
                headerStudentName = rem1;
                contentStartIndex = 1;
            } else {
                // Line 1 is ALREADY a certificate entry (e.g. "1. Jasur Karimov - IELTS 7.5" or "9-B Jasur Karimov - IELTS 7.5")
                defaultClass = line1Class != null ? line1Class : boundClass;
                contentStartIndex = 0;
            }
        }

        if (defaultClass == null) {
            defaultClass = boundClass;
        }

        // Case A: Single student with multiple certificates (header has student name, following lines are cert titles/scores)
        if (headerStudentName != null && contentStartIndex < cleanLines.size()) {
            // Double check that line 2+ does NOT look like "Another Student - Cert"
            String probe = stripListPrefix(cleanLines.get(contentStartIndex));
            String[] probeSplit = splitStudentAndCert(probe);
            boolean probeIsStudentRow = !probeSplit[1].isBlank() && isValidStudentName(probeSplit[0]);

            if (!probeIsStudentRow) {
                if (defaultClass == null) {
                    sendMd(chatId, "⚠️ Sinf aniqlanmadi. Masalan:\n`/cert 9-B " + headerStudentName + "`\n`1. IELTS 7.5`\n`2. SAT 1400`\n\nYoki «🏫 Mening sinfim» tugmasi orqali sinfingizni tanlang.");
                    return false;
                }
                return saveMultipleCertsForSingleStudent(chatId, defaultClass, headerStudentName,
                        cleanLines.subList(contentStartIndex, cleanLines.size()), fileUrls, sender);
            }
        }

        // Case B: Multi-student batch (supports uniform class, bound class, per-line class, repeated student rows, AND inline comma/semicolon multi-certs!)
        record PendingEntry(SchoolClass rowClass, String studentName, String certTitle) {}
        List<PendingEntry> entries = new ArrayList<>();
        List<String> skippedLines = new ArrayList<>();

        for (int i = contentStartIndex; i < cleanLines.size(); i++) {
            String rawLine = cleanLines.get(i).trim();
            String line = stripListPrefix(rawLine);
            if (line.isBlank()) continue;

            // Support per-line class override (e.g. "10-A Malika Olimova - SAT 1400")
            String[] lineClsSplit = extractClassFromLine(line);
            SchoolClass rowClass = defaultClass;
            if (lineClsSplit[0] != null) {
                SchoolClass matchedRowCls = FuzzyMatcher.matchClass(lineClsSplit[0], classes);
                if (matchedRowCls != null) {
                    rowClass = matchedRowCls;
                    line = lineClsSplit[1];
                }
            }

            if (rowClass == null) {
                skippedLines.add("`" + rawLine + "` — sinf ko'rsatilmagan");
                continue;
            }

            String[] parts = splitStudentAndCert(line);
            String studentName = parts[0].replaceAll("[,•]+", " ").replaceAll("\\s+", " ").trim();
            String certDetails = parts[1].trim();

            if (!isValidStudentName(studentName)) {
                skippedLines.add("`" + rawLine + "` — o'quvchi F.I.SH. kamida 2 so'zdan iborat haqiqiy ism-familiya bo'lishi kerak");
                continue;
            }
            if (certDetails.isBlank()) {
                skippedLines.add("`" + rawLine + "` — sertifikat nomi aniqlanmadi (`Ism Familiya - Sertifikat` ko'rinishida yozing)");
                continue;
            }

            // Expand comma/semicolon multiple certificates for the same student row!
            for (String singleCertTitle : splitMultipleCertTitles(certDetails)) {
                entries.add(new PendingEntry(rowClass, studentName, singleCertTitle));
            }
        }

        if (entries.isEmpty()) {
            // If ALL lines failed ONLY because starosta hasn't picked a class yet -> show 1-tap Class Picker & auto-save!
            if (defaultClass == null && !skippedLines.isEmpty() && skippedLines.stream().allMatch(s -> s.contains("sinf ko'rsatilmagan"))) {
                promptClassPickerAndRetry(chatId, String.join("\n", cleanLines), fileUrls, sender);
                return true;
            }
            StringBuilder err = new StringBuilder("⚠️ **Hech qanday sertifikat saqlanmadi.**\n\n");
            if (!skippedLines.isEmpty()) {
                err.append("Sabablar:\n");
                for (int k = 0; k < Math.min(skippedLines.size(), 8); k++) {
                    err.append("• ").append(skippedLines.get(k)).append("\n");
                }
                err.append("\n");
            }
            String ex = boundClass != null
                    ? "`1. Jasur Karimov - IELTS 7.5`\n`2. Malika Olimova - SAT 1400`"
                    : "`/certs 9-B`\n`1. Jasur Karimov - IELTS 7.5`\n`2. Malika Olimova - SAT 1400`";
            err.append("📌 **To'g'ri namuna:**\n").append(ex);
            sendMd(chatId, err.toString());
            return false;
        }

        if (entries.size() >= 2) {
            sendMd(chatId, "⏳ **" + entries.size() + " ta sertifikat** (" + fileUrls.size() + " ta rasm) qabul qilindi, tekshirilmoqda va saqlanmoqda...");
        }

        int addedCount = 0;
        int missingPhotoCount = 0;
        List<Long> savedIds = new ArrayList<>();
        Map<Long, List<Student>> studentsCacheByClass = new HashMap<>();

        StringBuilder sb = new StringBuilder();
        sb.append("⏳ **Ommaviy sertifikatlar tekshiruvga yuborildi!**\n");
        if (defaultClass != null) {
            sb.append("Asosiy sinf: **").append(defaultClass.getCode()).append("** (").append(defaultClass.getLegacyCode()).append(")\n");
        }
        sb.append("\n");

        for (PendingEntry entry : entries) {
            List<Student> classStudents = studentsCacheByClass.computeIfAbsent(
                    entry.rowClass().getId(), cid -> new ArrayList<>(studentService.getStudentsByClassId(cid)));

            Student matchedStudent = FuzzyMatcher.matchStudent(entry.studentName(), classStudents);
            if (matchedStudent == null) {
                Student ns = new Student();
                ns.setClassId(entry.rowClass().getId());
                ns.setFullName(FuzzyMatcher.toUzbekLatinIfCyrillic(entry.studentName()));
                ns.setGender("ERKAK");
                matchedStudent = studentService.saveStudent(ns);
                if (matchedStudent != null) classStudents.add(matchedStudent);
            }

            String score = extractScore(entry.certTitle());
            String category = FuzzyMatcher.matchCategory(entry.certTitle());
            String issuer = inferIssuer(category, entry.certTitle());
            // Match photos strictly 1:1 — NEVER copy another student's photo (which would trigger duplicate forgery flags!)
            String fileUrl = (addedCount < fileUrls.size()) ? fileUrls.get(addedCount) : "";
            if (fileUrl.isBlank()) missingPhotoCount++;

            Certificate c = new Certificate();
            c.setStudentId(matchedStudent.getId());
            c.setCategory(category);
            c.setTitle(entry.certTitle());
            c.setScore(score);
            c.setIssuer(issuer);
            c.setIssueDate(java.time.LocalDate.now().toString());
            c.setFileUrl(fileUrl);
            c.setSubmittedBy(sender);
            prepareBotSubmittedCert(c, chatId);
            certificateService.saveCertificate(c);

            if (c.getId() != null) {
                savedIds.add(c.getId());
            }

            addedCount++;
            sb.append(addedCount).append(". **").append(matchedStudent.getFullName()).append("** (")
                    .append(entry.rowClass().getLegacyCode()).append(") — ")
                    .append(entry.certTitle());
            if (!"-".equals(score)) sb.append(" [").append(score).append("]");
            if (fileUrl.isBlank()) {
                sb.append(" [Rasmsiz ⚠️]");
            } else {
                sb.append(c.isQrDetected() ? " [QR ✅]" : " [QR ⚠️]");
            }
            sb.append("\n");
        }

        if (!savedIds.isEmpty()) {
            lastCertsPerUser.put(chatId, savedIds);
        }

        int usedPhotos = Math.min(addedCount, fileUrls.size());
        sb.append("\n• **Tekshiruvga yuborildi:** ").append(addedCount).append(" ta sertifikat (").append(usedPhotos).append(" ta rasm biriktirildi) ⏳\n• *Admin tasdiqlagach sizga xabar keladi.*");
        if (missingPhotoCount > 0) {
            sb.append("\n⚠️ **Diqqat:** ").append(missingPhotoCount).append(" ta sertifikatga rasm yetishmadi (rasmlar soni ro'yxatdan kam edi).");
        }
        if (!skippedLines.isEmpty()) {
            sb.append("\n\n⚠️ **Saqlanmagan qatorlar (").append(skippedLines.size()).append(" ta):**\n");
            for (String sk : skippedLines) {
                sb.append("• ").append(sk).append("\n");
            }
        }

        InlineKeyboardMarkup cancelMarkup = new InlineKeyboardMarkup(
            new InlineKeyboardButton("❌ Xatolik ketdi (Oxirgi " + addedCount + " tasini bekor qilish)").callbackData("cancel_last_cert")
        );
        sendMd(chatId, sb.toString(), cancelMarkup);

        // Preserve any extra unmatched photos in COLLECTING queue instead of throwing them away!
        if (fileUrls.size() > addedCount) {
            List<String> leftover = new ArrayList<>(fileUrls.subList(addedCount, fileUrls.size()));
            storeCollectedPhotos(chatId, sender, leftover, false);
            sendMd(chatId, "📸 **Yana " + leftover.size() + " ta rasm navbatda qoldi!**\nUlarning egalarini yozib yuboring (yoki bekor qilish uchun «❌ Bekor qilish» tugmasini bosing).", getCancelKeyboard());
        } else {
            restoreMainMenuIfCancelActive(chatId);
        }
        return true;
    }

    private boolean saveMultipleCertsForSingleStudent(long chatId, SchoolClass matchedClass, String studentName,
                                                      List<String> certLines, List<String> fileUrls, String sender) {
        List<String> expandedCerts = new ArrayList<>();
        for (String rawCertLine : certLines) {
            String certLine = stripListPrefix(rawCertLine);
            if (certLine.isBlank()) continue;
            expandedCerts.addAll(splitMultipleCertTitles(certLine));
        }

        if (expandedCerts.isEmpty()) {
            sendMd(chatId, "⚠️ Sertifikatlar ro'yxati topilmadi.");
            return false;
        }

        if (expandedCerts.size() >= 2) {
            sendMd(chatId, "⏳ **" + expandedCerts.size() + " ta sertifikat** (" + fileUrls.size() + " ta rasm) qabul qilindi, tekshirilmoqda va saqlanmoqda...");
        }

        List<Student> students = studentService.getStudentsByClassId(matchedClass.getId());
        Student matchedStudent = FuzzyMatcher.matchStudent(studentName, students);
        if (matchedStudent == null) {
            Student ns = new Student();
            ns.setClassId(matchedClass.getId());
            ns.setFullName(FuzzyMatcher.toUzbekLatinIfCyrillic(studentName));
            ns.setGender("ERKAK");
            matchedStudent = studentService.saveStudent(ns);
        }

        int count = 0;
        List<Long> savedIds = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        sb.append("⏳ **O'quvchiga sertifikatlar tekshiruvga yuborildi!**\n");
        sb.append("O'quvchi: **").append(matchedStudent.getFullName()).append("** (")
                .append(matchedClass.getCode()).append(" / ").append(matchedClass.getLegacyCode()).append(")\n\n");

        for (String certLine : expandedCerts) {
            String score = extractScore(certLine);
            String category = FuzzyMatcher.matchCategory(certLine);
            String issuer = inferIssuer(category, certLine);
            String fileUrl = (count < fileUrls.size()) ? fileUrls.get(count) : (fileUrls.size() == 1 ? fileUrls.get(0) : "");

            Certificate c = new Certificate();
            c.setStudentId(matchedStudent.getId());
            c.setCategory(category);
            c.setTitle(certLine);
            c.setScore(score);
            c.setIssuer(issuer);
            c.setIssueDate(java.time.LocalDate.now().toString());
            c.setFileUrl(fileUrl != null ? fileUrl : "");
            c.setSubmittedBy(sender);
            prepareBotSubmittedCert(c, chatId);
            certificateService.saveCertificate(c);

            if (c.getId() != null) savedIds.add(c.getId());
            count++;
            sb.append(count).append(". ").append(certLine);
            if (!"-".equals(score)) sb.append(" [").append(score).append("]");
            if (fileUrl == null || fileUrl.isBlank()) {
                sb.append(" [Rasmsiz ⚠️]");
            } else {
                sb.append(c.isQrDetected() ? " [QR ✅]" : " [QR ⚠️]");
            }
            sb.append("\n");
        }

        if (!savedIds.isEmpty()) {
            lastCertsPerUser.put(chatId, savedIds);
        }
        lastWizardClassByChat.put(chatId, matchedClass);
        lastWizardStudentByChat.put(chatId, matchedStudent);

        int usedPhotos = fileUrls.size() == 1 ? 1 : Math.min(count, fileUrls.size());
        sb.append("\n• **Tekshiruvga yuborildi:** ").append(count).append(" ta sertifikat (").append(usedPhotos).append(" ta rasm) ⏳\n• *Admin tasdiqlagach sizga xabar keladi.*");
        InlineKeyboardMarkup cancelMarkup = new InlineKeyboardMarkup(
                new InlineKeyboardButton[]{
                        new InlineKeyboardButton("➕ Shu o'quvchiga yana").callbackData("wiz_same_student"),
                        new InlineKeyboardButton("❌ Bekor qilish (" + count + ")").callbackData("cancel_last_cert")
                }
        );
        sendMd(chatId, sb.toString(), cancelMarkup);

        if (fileUrls.size() > count) {
            List<String> leftover = new ArrayList<>(fileUrls.subList(count, fileUrls.size()));
            storeCollectedPhotos(chatId, sender, leftover, false);
            sendMd(chatId, "📸 **Yana " + leftover.size() + " ta rasm navbatda qoldi!**\nUlarning nomini yozib yuboring (yoki «❌ Bekor qilish» tugmasini bosing).", getCancelKeyboard());
        } else {
            restoreMainMenuIfCancelActive(chatId);
        }
        return true;
    }

    private Long saveSingleCertFromText(long chatId, String text, String fileUrl, String sender) {
        SchoolClass bound = getBoundClassForUser(chatId, sender);
        ParsedCertInfo info = parseCertInfo(text, bound);
        if (!info.valid) {
            sendMd(chatId, "⚠️ " + (info.errorMsg != null ? info.errorMsg : "Ma'lumotlar aniqlanmadi.") + "\nMasalan: `" + (bound != null ? "Jasur Karimov IELTS 7.5" : "9-B Jasur Karimov IELTS 7.5") + "`");
            return null;
        }
        return saveParsedCert(chatId, info, fileUrl, sender, true);
    }

    boolean saveAllCertsToOneStudent(long chatId, String text, List<String> fileUrls, String sender) {
        String[] lines = text.trim().split("\r?\n");
        List<String> clean = new ArrayList<>();
        for (String l : lines) if (!l.trim().isBlank()) clean.add(l.trim());
        if (clean.isEmpty()) return false;

        SchoolClass bound = getBoundClassForUser(chatId, sender);
        List<SchoolClass> allClasses = classService.getAllClasses();

        // Explicit ONE_STUDENT multi-line mode: Line 1 = [class] Student Name [optional cert], Lines 2..N = that student's certs!
        if (clean.size() > 1) {
            String header = clean.get(0).replaceFirst("^(?i)/certs?(@[a-zA-Z0-9_]+)?\\s*", "").trim();
            int certsStart = 1;
            if (header.isBlank() && clean.size() > 2) {
                header = clean.get(1);
                certsStart = 2;
            }
            header = header.replaceFirst("^(?i)(o['‘’ʻʼ]?quvchi|oquvchi|student|ism)\\s*:\\s*", "").trim();
            String[] clsSplit = extractClassFromLine(header);
            SchoolClass matchedClass = clsSplit[0] != null ? FuzzyMatcher.matchClass(clsSplit[0], allClasses) : bound;
            String rest = (clsSplit[0] != null && matchedClass != null) ? clsSplit[1] : header;
            if (matchedClass == null) {
                sendMd(chatId, "⚠️ Sinf aniqlanmadi. Masalan:\n`9-B Jasur Karimov`\n`1. IELTS 7.5`\n`2. SAT 1400`\n\nYoki «🏫 Mening sinfim» tugmasini bosib sinfingizni tanlang.");
                return false;
            }
            String[] scParts = splitStudentAndCert(rest);
            String studentName = scParts[0].replaceAll("[,•]+", " ").replaceAll("\\s+", " ").trim();
            if (!isValidStudentName(studentName)) {
                sendMd(chatId, "⚠️ 1-qatorda o'quvchining to'liq ism-familiyasi topilmadi.\n📌 Namuna:\n`" + (bound != null ? "Jasur Karimov" : "9-B Jasur Karimov") + "`\n`1. IELTS 7.5`\n`2. SAT 1400`");
                return false;
            }
            List<String> certLines = new ArrayList<>();
            if (!scParts[1].isBlank()) certLines.add(scParts[1]);
            certLines.addAll(clean.subList(certsStart, clean.size()));
            return saveMultipleCertsForSingleStudent(chatId, matchedClass, studentName, certLines, fileUrls, sender);
        }

        // Single-line in ONE_STUDENT mode: check for comma/semicolon multiple certs first!
        ParsedCertInfo info = parseCertInfo(text, bound);
        if (!info.valid) {
            sendMd(chatId, "⚠️ " + (info.errorMsg != null ? info.errorMsg : "Ma'lumotlar aniqlanmadi.") + "\nMasalan: `" + (bound != null ? "Jasur Karimov - IELTS 7.5, SAT 1400" : "9-B Jasur Karimov - IELTS 7.5, SAT 1400") + "`");
            return false;
        }
        List<String> splitTitles = splitMultipleCertTitles(info.certTitle);
        if (splitTitles.size() > 1) {
            return saveMultipleCertsForSingleStudent(chatId, info.schoolClass, info.student.getFullName(), splitTitles, fileUrls, sender);
        }

        if (fileUrls.size() >= 2) {
            sendMd(chatId, "⏳ **" + fileUrls.size() + " ta rasm** qabul qilindi, tekshirilmoqda va saqlanmoqda...");
        }

        List<Long> savedIds = new ArrayList<>();
        int qrFoundCnt = 0;
        for (int i = 0; i < fileUrls.size(); i++) {
            String fUrl = fileUrls.get(i);
            Certificate c = new Certificate();
            c.setStudentId(info.student.getId());
            c.setCategory(info.category);
            c.setTitle(info.certTitle + (fileUrls.size() > 1 ? " #" + (i + 1) : ""));
            c.setScore(info.score);
            c.setIssuer(info.issuer);
            c.setIssueDate(java.time.LocalDate.now().toString());
            c.setFileUrl(fUrl != null ? fUrl : "");
            c.setSubmittedBy(sender);
            prepareBotSubmittedCert(c, chatId);
            if (c.isQrDetected()) qrFoundCnt++;
            certificateService.saveCertificate(c);
            if (c.getId() != null) savedIds.add(c.getId());
        }
        if (!savedIds.isEmpty()) {
            lastCertsPerUser.put(chatId, savedIds);
        }
        lastWizardClassByChat.put(chatId, info.schoolClass);
        lastWizardStudentByChat.put(chatId, info.student);

        String msg = String.format("""
            ⏳ **Tekshiruvga yuborildi!**

            • **O'quvchi:** %s
            • **Sinf:** %s (%s)
            • **Sertifikat:** %s (%s)
            • **Biriktirilgan rasmlar soni:** %d ta 📸
            • **QR-kod aniqlanganlar:** %d / %d ta
            • **Holati:** Admin tekshiruvida ⏳ *(tasdiqlangach sizga xabar keladi)*
            """,
                info.student.getFullName(),
                info.schoolClass.getCode(),
                info.schoolClass.getLegacyCode(),
                info.certTitle,
                info.score,
                fileUrls.size(),
                qrFoundCnt,
                fileUrls.size()
        );
        InlineKeyboardMarkup cancelMarkup = new InlineKeyboardMarkup(
                new InlineKeyboardButton[]{
                        new InlineKeyboardButton("➕ Shu o'quvchiga yana").callbackData("wiz_same_student"),
                        new InlineKeyboardButton("❌ Bekor qilish (" + fileUrls.size() + ")").callbackData("cancel_last_cert")
                }
        );
        sendMd(chatId, msg, cancelMarkup);
        restoreMainMenuIfCancelActive(chatId);
        return true;
    }

    private void handleFastPhotoSubmission(long chatId, String caption, Update u, String sender) {
        String rest = caption.trim().replaceFirst("^(?i)/photo(@[a-zA-Z0-9_]+)?\\s*", "").trim();
        if (rest.isBlank()) {
            sendMd(chatId, "⚠️ **Foydalanish:** o'quvchi rasmini biriktirib izohiga yozing:\n`/photo 9-B Jasur Karimov`\n*(Agar «🏫 Mening sinfim» tanlangan bo'lsa: `/photo Jasur Karimov`)*");
            return;
        }
        List<SchoolClass> classes = classService.getAllClasses();
        SchoolClass bound = getBoundClassForUser(chatId, sender);
        String[] clsSplit = extractClassFromLine(rest);
        SchoolClass matchedClass = clsSplit[0] != null ? FuzzyMatcher.matchClass(clsSplit[0], classes) : bound;
        String rawStudent = (clsSplit[0] != null && matchedClass != null) ? clsSplit[1] : rest;

        if (matchedClass == null) {
            sendMd(chatId, "⚠️ Sinf aniqlanmadi. Namuna: `/photo 9-B Jasur Karimov` (yoki «🏫 Mening sinfim» tugmasini bosing).");
            return;
        }
        if (!isValidStudentName(rawStudent)) {
            sendMd(chatId, "⚠️ O'quvchining haqiqiy familiya va ismi to'liq aniqlanmadi (kamida 2 so'z). Namuna: `/photo " + matchedClass.getLegacyCode() + " Jasur Karimov`");
            return;
        }

        List<Student> students = studentService.getStudentsByClassId(matchedClass.getId());
        Student matchedStudent = FuzzyMatcher.matchStudent(rawStudent, students);
        if (matchedStudent == null) {
            Student ns = new Student();
            ns.setClassId(matchedClass.getId());
            ns.setFullName(FuzzyMatcher.toUzbekLatinIfCyrillic(rawStudent));
            ns.setGender("ERKAK");
            matchedStudent = studentService.saveStudent(ns);
        }

        String photoUrl = downloadPhotoOrDoc(u);
        if (photoUrl != null) {
            studentService.updateStudentPhoto(matchedStudent.getId(), photoUrl);
            sendMd(chatId, "✅ **" + matchedStudent.getFullName() + "** (" + matchedClass.getLegacyCode() + ") ning shaxsiy rasmi yangilandi!", getMainMenuKeyboard());
        } else {
            bot.execute(new SendMessage(chatId, "⚠️ Rasm yuklanmadi."));
        }
    }

    private void sendSmartStats(long chatId, String sender) {
        SchoolClass bound = getBoundClassForUser(chatId, sender);
        if (bound != null) {
            sendClassStudentsDetails(chatId, bound);
        } else {
            sendClassSelectMenu(chatId, sender);
        }
    }

    private void sendClassSelectMenu(long chatId, String sender) {
        SchoolClass bound = getBoundClassForUser(chatId, sender);
        InlineKeyboardMarkup kb = buildClassInlineKeyboard("view_cls_", bound, null);
        sendMd(chatId, "📊 **Sinflar tahliliy statistikasi**\n\n👇 Qaysi sinf o'quvchilari va sertifikatlarini ko'rmoqchisiz? Pastdan bosing (yoki sinf kodini yozing, masalan `9-B`):", kb);
    }

    private void sendClassStudentsDetails(long chatId, SchoolClass sc) {
        List<Student> students = studentService.getStudentsByClassId(sc.getId());
        int totalCerts = students.stream().mapToInt(Student::getCertCount).sum();
        StringBuilder sb = new StringBuilder();
        sb.append("🏫 **Sinf:** ").append(sc.getCode()).append(" (").append(sc.getLegacyCode()).append(")\n");
        sb.append("👥 **O'quvchilar:** ").append(students.size()).append(" nafar  |  📜 **Sertifikatlar:** ").append(totalCerts).append(" ta\n\n");

        if (students.isEmpty()) {
            sb.append("Ushbu sinfda hozircha o'quvchilar mavjud emas.\n");
        } else {
            sb.append("📋 **O'quvchilar va natijalar:**\n");
            int idx = 1;
            for (Student s : students) {
                sb.append(idx++).append(". **").append(s.getFullName()).append("** — ");
                if (s.getCertCount() > 0) {
                    sb.append("🏅 ").append(s.getCertCount()).append(" ta");
                } else {
                    sb.append("0 ta");
                }
                if (s.getAvgFinal() > 0) {
                    sb.append(" | Ball: ").append(String.format("%.1f", s.getAvgFinal()));
                }
                sb.append("\n");
            }
        }
        InlineKeyboardMarkup kb = new InlineKeyboardMarkup(
                new InlineKeyboardButton[]{
                        new InlineKeyboardButton("📜 Sinf sertifikatlari (" + totalCerts + ")").callbackData("view_cls_certs_" + sc.getCode()),
                        new InlineKeyboardButton("🏫 Boshqa sinf").callbackData("pick_stats_class")
                },
                new InlineKeyboardButton[]{
                        new InlineKeyboardButton("⚙️ Sinfimni o'zgartirish").callbackData("open_my_class")
                }
        );
        sendMd(chatId, sb.toString(), kb);
    }

    private void sendClassCertificatesList(long chatId, SchoolClass sc) {
        List<Certificate> certs = certificateService.getCertificatesByClass(sc.getCode());
        StringBuilder sb = new StringBuilder();
        sb.append("📜 **").append(sc.getCode()).append(" (").append(sc.getLegacyCode()).append(") — Sertifikatlar ro'yxati (").append(certs.size()).append(" ta):**\n\n");
        if (certs.isEmpty()) {
            sb.append("Hozircha bu sinfda sertifikatlar kiritilmagan.");
        } else {
            int limit = Math.min(certs.size(), 40);
            for (int i = 0; i < limit; i++) {
                Certificate c = certs.get(i);
                String st = c.getStatus() != null ? c.getStatus().toUpperCase(Locale.ROOT) : (c.isVerified() ? "TASDIQLANGAN" : "KUTILMOQDA");
                String stIcon = switch (st) {
                    case "TASDIQLANGAN" -> "✅";
                    case "RAD_ETILGAN" -> "❌";
                    default -> "⏳";
                };
                sb.append(i + 1).append(". ").append(stIcon).append(" **").append(c.getStudentName()).append("** — ")
                  .append(c.getTitle());
                if (c.getScore() != null && !c.getScore().isBlank() && !"-".equals(c.getScore())) {
                    sb.append(" [").append(c.getScore()).append("]");
                }
                if (c.getIssueDate() != null && !c.getIssueDate().isBlank()) {
                    sb.append(" _(").append(c.getIssueDate()).append(")_");
                }
                sb.append("\n");
            }
            if (certs.size() > limit) {
                sb.append("\n_...va yana ").append(certs.size() - limit).append(" ta sertifikat portalda mavjud._");
            }
        }
        InlineKeyboardMarkup kb = new InlineKeyboardMarkup(new InlineKeyboardButton[]{
                new InlineKeyboardButton("👥 O'quvchilar ro'yxati").callbackData("view_cls_" + sc.getCode()),
                new InlineKeyboardButton("🏫 Boshqa sinf").callbackData("pick_stats_class")
        });
        sendMd(chatId, sb.toString(), kb);
    }

    private void sendTopStudents(long chatId) {
        List<Student> tops = studentService.getTopStudentsByCerts(10);
        StringBuilder sb = new StringBuilder("🏆 **Sergeli TIM — Eng ko'p sertifikatga ega o'quvchilar Top-10:**\n\n");
        int rank = 1;
        for (Student s : tops) {
            String medal = switch (rank) {
                case 1 -> "🥇";
                case 2 -> "🥈";
                case 3 -> "🥉";
                default -> rank + ".";
            };
            sb.append(medal).append(" **").append(s.getFullName()).append("** (")
              .append(s.getClassCode()).append(")\n")
              .append("   📜 Sertifikatlar: **").append(s.getCertCount()).append(" ta** | 📊 O'rtacha ball: **")
              .append(String.format("%.1f", s.getAvgFinal())).append("**\n\n");
            rank++;
        }
        sendMd(chatId, sb.toString(), getMainMenuKeyboard());
    }

    private boolean isSupportedCertDocument(Document doc) {
        if (doc == null) return false;
        if (doc.fileSize() != null && doc.fileSize() > 15L * 1024 * 1024) return false;
        String mime = doc.mimeType() != null ? doc.mimeType().toLowerCase(Locale.ROOT) : "";
        if (mime.startsWith("image/") || "application/pdf".equals(mime)) return true;
        String name = doc.fileName() != null ? doc.fileName().toLowerCase(Locale.ROOT) : "";
        return name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png")
                || name.endsWith(".webp") || name.endsWith(".pdf");
    }

    private String downloadPhotoOrDoc(Update u) {
        try {
            String fileId = null;
            String fileExt = ".jpg";

            if (u.message().photo() != null && u.message().photo().length > 0) {
                PhotoSize[] photos = u.message().photo();
                fileId = photos[photos.length - 1].fileId();
            } else if (u.message().document() != null) {
                Document doc = u.message().document();
                if (!isSupportedCertDocument(doc)) return null;
                fileId = doc.fileId();
                if (doc.fileName() != null && doc.fileName().contains(".")) {
                    String rawExt = doc.fileName().substring(doc.fileName().lastIndexOf(".")).replaceAll("[^a-zA-Z0-9.]", "");
                    if (rawExt.length() >= 2 && rawExt.length() <= 6) fileExt = rawExt;
                } else if ("application/pdf".equalsIgnoreCase(doc.mimeType())) {
                    fileExt = ".pdf";
                }
            }

            if (fileId == null) return null;

            GetFile getFile = new GetFile(fileId);
            GetFileResponse res = bot.execute(getFile);
            if (!res.isOk()) return null;

            File file = res.file();
            String fullPath = bot.getFullFilePath(file);

            String savedFileName = "tg_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 8) + fileExt;
            Path targetDir = Paths.get(uploadDir);
            if (!Files.exists(targetDir)) Files.createDirectories(targetDir);

            Path targetPath = targetDir.resolve(savedFileName);

            try (InputStream in = URI.create(fullPath).toURL().openStream();
                 FileOutputStream fos = new FileOutputStream(targetPath.toFile())) {
                byte[] buffer = new byte[8192];
                int bytesRead;
                while ((bytesRead = in.read(buffer)) != -1) {
                    fos.write(buffer, 0, bytesRead);
                }
            }

            return "/uploads/" + savedFileName;
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }
}
