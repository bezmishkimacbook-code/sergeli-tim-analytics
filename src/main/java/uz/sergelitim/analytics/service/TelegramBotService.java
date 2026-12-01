package uz.sergelitim.analytics.service;

import com.pengrad.telegrambot.TelegramBot;
import com.pengrad.telegrambot.UpdatesListener;
import com.pengrad.telegrambot.model.CallbackQuery;
import com.pengrad.telegrambot.model.Document;
import com.pengrad.telegrambot.model.File;
import com.pengrad.telegrambot.model.PhotoSize;
import com.pengrad.telegrambot.model.Update;
import com.pengrad.telegrambot.model.request.*;
import com.pengrad.telegrambot.request.AnswerCallbackQuery;
import com.pengrad.telegrambot.request.GetFile;
import com.pengrad.telegrambot.request.SendMessage;
import com.pengrad.telegrambot.request.SendPhoto;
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
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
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

    private TelegramBot bot;

    // Session state for interactive wizard (chatId -> state)
    private final Map<Long, UserSession> sessions = new ConcurrentHashMap<>();
    private final Map<Long, List<Long>> lastCertsPerUser = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, SchoolClass> boundClassByChat = new ConcurrentHashMap<>();

    // Safe message sender: converts **bold** to Telegram legacy *bold* and falls back to plain text if Markdown parse fails
    private void sendMd(long chatId, String text, Keyboard replyMarkup) {
        if (bot == null || text == null) return;
        String safeMd = text.replace("**", "*");
        SendMessage req = new SendMessage(chatId, safeMd).parseMode(ParseMode.Markdown);
        if (replyMarkup != null) req.replyMarkup(replyMarkup);
        var resp = bot.execute(req);
        if (resp == null || !resp.isOk()) {
            // Fallback to plain text without Markdown so underscores/special chars NEVER silently drop messages
            String plain = text.replace("**", "").replace("`", "");
            SendMessage fallback = new SendMessage(chatId, plain);
            if (replyMarkup != null) fallback.replyMarkup(replyMarkup);
            bot.execute(fallback);
        }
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

    public static class MultiPhotoSession {
        public long chatId;
        public String sender;
        public List<String> fileUrls = new ArrayList<>();
        public int currentIndex = 0;
        public String mode; // "AWAIT_CHOICE", "ONE_STUDENT", "EACH_STUDENT"
    }
    private final Map<Long, MultiPhotoSession> multiPhotoSessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, String> pendingPhotoByChat = new ConcurrentHashMap<>();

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
                              DatabaseService db) {
        this.classService = classService;
        this.studentService = studentService;
        this.certificateService = certificateService;
        this.db = db;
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
            bot.setUpdatesListener(updates -> {
                for (Update u : updates) {
                    try {
                        handleUpdate(u);
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                }
                return UpdatesListener.CONFIRMED_UPDATES_ALL;
            }, e -> {
                System.err.println("Telegram bot update listener error: " + e.getMessage());
            });
            loadBoundClasses();
            System.out.println("Telegram Bot @" + botUsername + " successfully started!");
        } catch (Exception e) {
            System.err.println("Could not start Telegram bot: " + e.getMessage());
        }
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
        } catch (Exception ignored) {}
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
        } catch (Exception ignored) {}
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
                sessions.remove(chatId);
                multiPhotoSessions.remove(chatId);
                pendingPhotoByChat.remove(chatId);
                sendWelcome(chatId);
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
                sendClassSelectMenu(chatId);
                return;
            }
            if (t.equalsIgnoreCase("/myclass") || t.equalsIgnoreCase("/sinfim")) {
                sendMyClassMenu(chatId, sender);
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
                    multiPhotoSessions.remove(chatId);
                    pendingPhotoByChat.remove(chatId);
                    startCertWizard(chatId);
                    return;
                }
                case "👤 O'quvchi rasmini yuklash" -> {
                    multiPhotoSessions.remove(chatId);
                    pendingPhotoByChat.remove(chatId);
                    startPhotoWizard(chatId);
                    return;
                }
                case "🏫 Mening sinfim" -> {
                    sendMyClassMenu(chatId, sender);
                    return;
                }
                case "📊 Sinfim statistikasi" -> {
                    sendClassSelectMenu(chatId);
                    return;
                }
                case "🏆 Top o'quvchilar" -> {
                    sendTopStudents(chatId);
                    return;
                }
                case "ℹ️ Yordam" -> {
                    sendHelp(chatId);
                    return;
                }
                case "❌ Bekor qilish" -> {
                    sessions.remove(chatId);
                    multiPhotoSessions.remove(chatId);
                    pendingPhotoByChat.remove(chatId);
                    bot.execute(new SendMessage(chatId, "Jarayon bekor qilindi.").replyMarkup(getMainMenuKeyboard()));
                    return;
                }
            }
        }

        // 2.0 Active Interactive Wizard Session MUST take precedence over quick-class lookup & standalone photo handler!
        UserSession activeWizard = sessions.get(chatId);
        if (activeWizard != null) {
            // If user sent a photo with a full caption while in AWAIT_CLASS, let fast cert submission handle it & exit wizard
            if ("AWAIT_CLASS".equals(activeWizard.step) && "CERT".equals(activeWizard.mode)
                    && (u.message().photo() != null || u.message().document() != null)) {
                sessions.remove(chatId);
                // fall through to photo / album handlers below
            } else {
                handleWizardStep(chatId, text, u, activeWizard, sender);
                return;
            }
        }

        // 2.1 Pending photo response: user previously sent a photo without caption
        String pendingPhoto = pendingPhotoByChat.get(chatId);
        if (pendingPhoto != null && text != null) {
            boolean saved = handleFastCertSubmission(chatId, text, List.of(pendingPhoto), sender);
            if (saved) {
                pendingPhotoByChat.remove(chatId);
            }
            return;
        }

        // 2.2 Quick single class code lookup (e.g. "9-B", "9b", "10-A") — only when NOT in wizard/pending-photo/multi-photo session
        if (text != null && !multiPhotoSessions.containsKey(chatId)
                && text.trim().length() <= 8 && !text.startsWith("/")
                && text.trim().matches("^(?i)(5|6|7|8|9|10|11)\\s*[-_ ]?\\s*([0-9]{2}\\s*[-_ ]?\\s*)?[a-zA-Zа-яА-ЯёЁ]$")) {
            SchoolClass quickClass = FuzzyMatcher.matchClass(text.trim(), classService.getAllClasses());
            if (quickClass != null) {
                sendClassStudentsDetails(chatId, quickClass);
                return;
            }
        }

        // 2.3 Template check: /cert alone
        if (text != null && text.trim().matches("(?i)^/certs?(@[a-zA-Z0-9_]+)?$")) {
            sendCertGuide(chatId);
            return;
        }

        // 3. MediaGroup (Album) detection: user sent multiple photos at once
        if (u.message().mediaGroupId() != null) {
            handleMediaGroupUpdate(u, chatId, sender);
            return;
        }

        // 4. Multi-photo active session handling (when user responds to multi-photo prompts)
        MultiPhotoSession multiSession = multiPhotoSessions.get(chatId);
        if (multiSession != null && text != null) {
            handleMultiPhotoStep(chatId, text, multiSession, sender);
            return;
        }

        // 5. Fast Photo submission format: /photo 9-b [Familiya Ism] (with photo attached)
        String msgContent = text != null ? text : caption;
        if (msgContent != null && msgContent.toLowerCase().startsWith("/photo") && (u.message().photo() != null || u.message().document() != null)) {
            handleFastPhotoSubmission(chatId, msgContent, u);
            return;
        }

        // 6. Photo sent with caption or without caption
        if (u.message().photo() != null || u.message().document() != null) {
            String fileUrl = downloadPhotoOrDoc(u);
            if (fileUrl != null) {
                if (caption != null && !caption.isBlank()) {
                    handleFastCertSubmission(chatId, caption, List.of(fileUrl), sender);
                    return;
                }
                pendingPhotoByChat.put(chatId, fileUrl);
                SchoolClass bound = getBoundClassForUser(chatId, sender);
                String prompt;
                if (bound != null) {
                    prompt = String.format("""
                        📸 **Sertifikat rasmi qabul qilindi!**

                        🏫 Biriktirilgan sinfingiz: **%s** (%s)
                        
                        📌 Endi sinf kodini yozmasdan to'g'ridan-to'g'ri o'quvchi va natijasini yuborishingiz mumkin:
                        `[Familiya Ism] IELTS 7.5`
                        
                        Yoki bir nechta o'quvchi bo'lsa:
                        `1. [Familiya Ism] - IELTS 7.5`
                        `2. [Familiya Ism] - SAT 1400`
                        """, bound.getCode(), bound.getLegacyCode());
                } else {
                    prompt = """
                        📸 **Sertifikat rasmi qabul qilindi!**

                        📌 Ushbu sertifikat qaysi sinf va o'quvchiga tegishli?
                        Marhamat, ma'lumotlarni yuboring:

                        **Namuna (ustun shaklida):**
                        `/cert`
                        `Sinf: 9-B`
                        `O'quvchi: [Familiya Ism]`
                        `Sertifikat: IELTS 7.5`
                        `Ball: 7.5`

                        **Yoki qisqa ko'rinishda:**
                        `9-B [Familiya Ism] IELTS 7.5`

                        💡 *Keyingi safar sinfni yozmaslik uchun pastdagi «🏫 Mening sinfim» tugmasi orqali o'z sinfingizni belgilab oling.*
                        """;
                }
                sendMd(chatId, prompt, getCancelKeyboard());
                return;
            }
        }

        // 7. Text-based certificate submission WITHOUT PHOTO -> REJECT
        if (text != null && (text.toLowerCase().startsWith("/cert") || text.toLowerCase().contains("sinf:") || looksLikeCertText(text))) {
            sendMd(chatId, """
                ⚠️ **Sertifikat fotosuratini biriktirish MAJBURIY!**
                
                Sertifikatni ro'yxatdan o'tkazish uchun fotosuratni yuklash shart. Iltimos, sertifikat rasmini biriktirib, uning izohiga (caption) ma'lumotlarni yozing yoki fotosuratni botga tashlang.
                """, getMainMenuKeyboard());
            return;
        }

        // If nothing matched, only send guide in private chat (to avoid spam in groups)
        boolean isPrivate = u.message().chat().type() == com.pengrad.telegrambot.model.Chat.Type.Private;
        if (isPrivate) {
            bot.execute(new SendMessage(chatId, "Buyruq tushunilmadi. Marhamat, quyidagi tugmalardan birini tanlang yoki /help ni bosing:")
                    .replyMarkup(getMainMenuKeyboard()));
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
            buf.debounceFuture = scheduler.schedule(() -> processMediaGroup(buf), 900, TimeUnit.MILLISECONDS);
        }
    }

    private void processMediaGroup(MediaGroupBuffer buf) {
        try {
            mediaGroupBuffers.remove(buf.mediaGroupId);

            List<String> fileUrls = new ArrayList<>();
            for (Update up : buf.updates) {
                String f = downloadPhotoOrDoc(up);
                if (f != null) fileUrls.add(f);
            }

            if (fileUrls.isEmpty()) return;

            // 1. If caption was provided
            if (buf.caption != null && !buf.caption.isBlank()) {
                handleFastCertSubmission(buf.chatId, buf.caption.trim(), fileUrls, buf.sender);
                return;
            }

            // 2. If NO caption was provided (album dropped directly)
            MultiPhotoSession ms = new MultiPhotoSession();
            ms.chatId = buf.chatId;
            ms.sender = buf.sender;
            ms.fileUrls = fileUrls;
            ms.mode = "AWAIT_CHOICE";
            multiPhotoSessions.put(buf.chatId, ms);

            InlineKeyboardMarkup ikm = new InlineKeyboardMarkup(
                    new InlineKeyboardButton("👤 Bitta o'quvchiga").callbackData("album_one_student"),
                    new InlineKeyboardButton("👥 Har xil o'quvchilarga").callbackData("album_multi_students")
            );

            String prompt = String.format("""
                📸 Siz bir vaqtda **%d ta** sertifikat rasmini yubordingiz!
                
                Ushbu sertifikatlarni qanday saqlaymiz?
                """, fileUrls.size());
            sendMd(buf.chatId, prompt, ikm);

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
        bot.execute(new AnswerCallbackQuery(cb.id()));

        if ("cancel_last_cert".equals(data)) {
            handleCancelLastCert(chatId);
            return;
        }

        if (data != null && data.startsWith("set_my_class_")) {
            String classCode = data.substring("set_my_class_".length());
            SchoolClass matched = FuzzyMatcher.matchClass(classCode, classService.getAllClasses());
            if (matched != null) {
                String sender = cb.from() != null && cb.from().username() != null
                        ? "@" + cb.from().username()
                        : (cb.from() != null && cb.from().firstName() != null ? cb.from().firstName() : "User");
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

        MultiPhotoSession ms = multiPhotoSessions.get(chatId);
        if (ms == null) {
            bot.execute(new SendMessage(chatId, "⚠️ Sessiya vaqti tugagan. Rasmlarni qaytadan yuboring."));
            return;
        }

        if ("album_one_student".equals(data)) {
            ms.mode = "ONE_STUDENT";
            String prompt = String.format("📌 Ushbu barcha **%d ta** sertifikat qaysi sinf va o'quvchiga tegishli?\nMasalan: `9-B [Familiya Ism]`", ms.fileUrls.size());
            sendMd(chatId, prompt, getCancelKeyboard());
        } else if ("album_multi_students".equals(data)) {
            ms.mode = "EACH_STUDENT";
            ms.currentIndex = 0;
            askNextPhotoInQueue(chatId, ms);
        }
    }

    private void askNextPhotoInQueue(long chatId, MultiPhotoSession ms) {
        if (ms.currentIndex >= ms.fileUrls.size()) {
            bot.execute(new SendMessage(chatId, "🎉 Barcha " + ms.fileUrls.size() + " ta sertifikat muvaffaqiyatli saqlandi va saytga joylandi!")
                    .replyMarkup(getMainMenuKeyboard()));
            multiPhotoSessions.remove(chatId);
            return;
        }

        String fileUrl = ms.fileUrls.get(ms.currentIndex);
        String prompt = String.format("📌 **%d / %d rasm**:\nUshbu sertifikat kimniki? (Sinf, o'quvchi va yo'nalish)\nMasalan: `9-B [Familiya Ism] - IELTS 7.5`",
                (ms.currentIndex + 1), ms.fileUrls.size());

        try {
            java.io.File diskFile = getDiskFileFromUrl(fileUrl);
            if (diskFile != null && diskFile.exists()) {
                var resp = bot.execute(new SendPhoto(chatId, diskFile).caption(prompt.replace("**", "*")).parseMode(ParseMode.Markdown).replyMarkup(getCancelKeyboard()));
                if (resp != null && resp.isOk()) return;
            }
        } catch (Exception ignored) {}

        sendMd(chatId, prompt, getCancelKeyboard());
    }

    private void handleMultiPhotoStep(long chatId, String text, MultiPhotoSession ms, String sender) {
        if ("❌ Bekor qilish".equalsIgnoreCase(text.trim())) {
            multiPhotoSessions.remove(chatId);
            bot.execute(new SendMessage(chatId, "Jarayon bekor qilindi.").replyMarkup(getMainMenuKeyboard()));
            return;
        }

        if ("ONE_STUDENT".equals(ms.mode)) {
            saveAllCertsToOneStudent(chatId, text, ms.fileUrls, sender);
            multiPhotoSessions.remove(chatId);
        } else if ("EACH_STUDENT".equals(ms.mode)) {
            String currentFileUrl = ms.fileUrls.get(ms.currentIndex);
            boolean saved = saveSingleCertFromText(chatId, text, currentFileUrl, sender);
            if (saved) {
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

    private boolean looksLikeCertText(String text) {
        if (text == null || text.isBlank()) return false;
        String t = text.trim();
        return t.matches("(?i)^(5|6|7|8|9|10|11)\\s*[-_ ]?\\s*([0-9]{2}\\s*[-_ ]?\\s*)?[a-zA-Zа-яА-ЯёЁ].*");
    }

    private void sendCertGuide(long chatId) {
        String msg = """
            📋 **Sertifikat yuborish bo'yicha qulay shablon:**

            1️⃣ **Bitta sertifikat (Ustun shaklida):**
            `/cert`
            `Sinf: 9-B`
            `O'quvchi: [Familiya Ism]`
            `Sertifikat: IELTS 7.5`
            `Ball: 7.5`

            2️⃣ **Bitta sertifikat (Qisqa format):**
            `9-B [Familiya Ism] IELTS 7.5`

            3️⃣ **👥 Bir nechta o'quvchini bir martada yuborish (Starostalar uchun):**
            `/certs 9-B`
            `1. [Familiya Ism] - IELTS 7.5`
            `2. [Familiya Ism] - SAT 1400`
            `3. [Familiya Ism] - Milliy B2`

            💡 *Faqat fotosuratning o'zini yuborsangiz ham, bot sizdan o'quvchi ismini so'rab oladi.*
            """;
        sendMd(chatId, msg, getMainMenuKeyboard());
    }

    private void saveParsedCert(long chatId, ParsedCertInfo info, String fileUrl, String sender) {
        Certificate c = new Certificate();
        c.setStudentId(info.student.getId());
        c.setCategory(info.category);
        c.setTitle(info.certTitle);
        c.setScore(info.score);
        c.setIssuer(info.issuer);
        c.setIssueDate(java.time.LocalDate.now().toString());
        c.setFileUrl(fileUrl != null ? fileUrl : "");
        c.setVerified(true);
        c.setSubmittedBy(sender);
        certificateService.saveCertificate(c);

        if (c.getId() != null) {
            lastCertsPerUser.put(chatId, List.of(c.getId()));
        }

        String msg = String.format("""
            🎉 **Sertifikat muvaffaqiyatli saqlandi!**

            • **O'quvchi:** %s
            • **Sinf:** %s (%s)
            • **Sertifikat:** %s
            • **Ball / Natija:** %s
            • **Tashkilot:** %s
            • **Rasm:** %s
            • **Holati:** Rasmiy monitoring portaliga joylandi ✅

            💡 *Agar biror ma'lumotda xatolik ketgan bo'lsa, uni quyidagi tugma orqali darhol bekor qilishingiz mumkin:*
            """,
            info.student.getFullName(),
            info.schoolClass.getCode(),
            info.schoolClass.getLegacyCode(),
            info.certTitle,
            info.score,
            info.issuer,
            (fileUrl != null && !fileUrl.isBlank()) ? "Biriktirildi 📸" : "Biriktirilmadi (faqat matn)"
        );

        InlineKeyboardMarkup cancelMarkup = new InlineKeyboardMarkup(
            new InlineKeyboardButton("❌ Xatolik ketdi (Oxirgisini bekor qilish)").callbackData("cancel_last_cert")
        );
        sendMd(chatId, msg, cancelMarkup);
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

        // Allow Latin, Cyrillic, Uzbek apostrophes (straight ', backtick `, modifier ʻ ʼ, and curly ‘ ’ from iOS/Android)
        if (!clean.matches("^[a-zA-Zа-яА-ЯёЁoʻoʼgʻgʼʻʼ'‘’`\\.\\-\\s]+$")) {
            return false;
        }

        // Require at least 2 words (surname + first name), each having >= 2 letters
        String[] parts = clean.split("\\s+");
        if (parts.length < 2) {
            return false;
        }
        int validWords = 0;
        for (String p : parts) {
            String lettersOnly = p.replaceAll("[^a-zA-Zа-яА-ЯёЁ]", "");
            if (lettersOnly.length() >= 2) {
                validWords++;
            }
        }
        return validWords >= 2;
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
        if (text.toLowerCase().startsWith("/certs ")) {
            text = text.substring(7).trim();
        } else if (text.toLowerCase().startsWith("/cert ")) {
            text = text.substring(6).trim();
        } else if (text.toLowerCase().startsWith("/cert") && text.length() > 5 && (text.charAt(5) == '\n' || text.charAt(5) == '\r')) {
            text = text.substring(5).trim();
        }

        List<SchoolClass> classes = classService.getAllClasses();
        Map<String, String> labeled = new HashMap<>();

        // Check if there are labeled lines
        String[] lines = text.split("\n");
        for (String line : lines) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                String k = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String v = line.substring(colon + 1).trim();
                labeled.put(k, v);
            }
        }

        String rawClass = null;
        String rawStudent = null;
        String rawCert = null;
        String rawScore = null;
        String rawIssuer = null;

        if (labeled.containsKey("sinf") || labeled.containsKey("class") || labeled.containsKey("o'quvchi") || labeled.containsKey("oquvchi") || labeled.containsKey("student")) {
            rawClass = labeled.getOrDefault("sinf", labeled.get("class"));
            rawStudent = labeled.getOrDefault("o'quvchi", labeled.getOrDefault("oquvchi", labeled.getOrDefault("student", labeled.get("ism"))));
            rawCert = labeled.getOrDefault("sertifikat", labeled.getOrDefault("nomi", labeled.get("cert")));
            rawScore = labeled.getOrDefault("ball", labeled.getOrDefault("natija", labeled.get("score")));
            rawIssuer = labeled.getOrDefault("tashkilot", labeled.getOrDefault("kimdan", null));
        }

        // If not labeled or missing class/student, use regex parser
        if (rawClass == null || rawStudent == null) {
            String targetLine = text;
            if (lines.length > 1 && !labeled.containsKey("sinf")) {
                targetLine = lines[0];
            }
            String cleanSingleLine = targetLine.replaceAll("\r?\n", " ").trim();

            // 1. Find class pattern: e.g. "9-B", "9b", "9-02-a", "9 Б", "10-A", "11-G", "7-01-A"
            java.util.regex.Pattern classPat = java.util.regex.Pattern.compile("\\b(5|6|7|8|9|10|11)\\s*[-_ ]?\\s*([0-9]{2}\\s*[-_ ]?\\s*)?([a-zA-Zа-яА-ЯёЁ])\\b");
            java.util.regex.Matcher mClass = classPat.matcher(cleanSingleLine);

            if (mClass.find()) {
                rawClass = mClass.group(0);
                cleanSingleLine = cleanSingleLine.substring(0, mClass.start()) + " " + cleanSingleLine.substring(mClass.end());
            } else {
                java.util.regex.Pattern numClassPat = java.util.regex.Pattern.compile("\\b(5|6|7|8|9|10|11)\\s*[-_ ]\\s*([0-9]{1,2})\\b");
                java.util.regex.Matcher mNum = numClassPat.matcher(cleanSingleLine);
                if (mNum.find()) {
                    rawClass = mNum.group(0);
                    cleanSingleLine = cleanSingleLine.substring(0, mNum.start()) + " " + cleanSingleLine.substring(mNum.end());
                }
            }

            if (rawClass == null) {
                if (fallbackClass != null) {
                    info.schoolClass = fallbackClass;
                } else {
                    info.errorMsg = "Sinf aniqlanmadi. Masalan: `9-B` yoki `9-02-A`.\nYoki pastdagi «🏫 Mening sinfim» tugmasi orqali sinfingizni belgilab oling.";
                    return info;
                }
            }

            // 2. Score detection: e.g. "7.5", "1400", "B2", "C1", "90", "1-o'rin"
            java.util.regex.Pattern scorePat = java.util.regex.Pattern.compile("\\b(1[0-5][0-9]{2}|[4-9]\\.[0-9]|[4-9]|100|[5-9][0-9]|[A-C][1-2]|1-o'rin|2-o'rin|3-o'rin)\\b", java.util.regex.Pattern.CASE_INSENSITIVE);
            java.util.regex.Matcher mScore = scorePat.matcher(cleanSingleLine);
            if (mScore.find()) {
                rawScore = mScore.group(0);
                cleanSingleLine = cleanSingleLine.substring(0, mScore.start()) + " " + cleanSingleLine.substring(mScore.end());
            }

            // 3. Category & cert detection: use word boundaries so "Xayitov" ("it") or "Sattorov" ("sat") are NEVER corrupted!
            if (cleanSingleLine.matches("(?i).*\\bielts\\b.*")) {
                info.category = "IELTS";
                rawCert = "IELTS Academic" + (rawScore != null ? " " + rawScore : "");
                rawIssuer = "British Council / IDP";
                cleanSingleLine = cleanSingleLine.replaceAll("(?i)\\bielts(\\s+academic)?\\b", "");
            } else if (cleanSingleLine.matches("(?i).*\\b(cefr|dtm|milliy)\\b.*")) {
                info.category = "CEFR";
                rawCert = "Milliy sertifikat (CEFR)" + (rawScore != null ? " " + rawScore : "");
                rawIssuer = "Bilim va malakalarni baholash agentligi (DTM)";
                cleanSingleLine = cleanSingleLine.replaceAll("(?i)\\b(cefr|dtm|milliy(\\s+sertifikat)?)\\b", "");
            } else if (cleanSingleLine.matches("(?i).*\\bsat\\b.*")) {
                info.category = "SAT";
                rawCert = "SAT" + (rawScore != null ? " " + rawScore : "");
                rawIssuer = "College Board";
                cleanSingleLine = cleanSingleLine.replaceAll("(?i)\\bsat\\b", "");
            } else if (cleanSingleLine.matches("(?i).*\\b(python|it|frontend|backend|dasturlash|cyber|cs50)\\b.*")) {
                info.category = "IT";
                rawCert = "IT / Dasturlash sertifikati";
                rawIssuer = "IT Park / IT Academy";
                cleanSingleLine = cleanSingleLine.replaceAll("(?i)\\b(python|it|frontend|backend|dasturlash|cyber|cs50)\\b", "");
            } else if (cleanSingleLine.matches("(?i).*\\b(olimpiada|olympiad)\\b.*")) {
                info.category = "OLIMPIADA";
                rawCert = "Fan olimpiadasi";
                rawIssuer = "Ixtisoslashtirilgan ta'lim muassasalari agentligi";
                cleanSingleLine = cleanSingleLine.replaceAll("(?i)\\b(olimpiada|olympiad)\\b", "");
            }

            // 4. Remaining tokens form student's name
            String studentName = cleanSingleLine.replaceAll("[-:,•]", " ").replaceAll("\\s+", " ").trim();
            if (!studentName.isBlank()) {
                rawStudent = studentName;
            }
        }

        if (info.schoolClass == null) {
            if (rawClass == null || rawClass.isBlank()) {
                if (fallbackClass != null) {
                    info.schoolClass = fallbackClass;
                } else {
                    info.errorMsg = "Sinf aniqlanmadi.";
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
            info.errorMsg = "O'quvchining haqiqiy F.I.SH. (ism va familiyasi) noto'g'ri kiritildi yoki aniqlanmadi.\nIltimos, o'quvchining haqiqiy ism va familiyasini to'liq yozing (masalan: `Jasur Karimov`).";
            return info;
        }

        List<Student> students = studentService.getStudentsByClassId(info.schoolClass.getId());
        Student matchedStudent = FuzzyMatcher.matchStudent(rawStudent, students);
        if (matchedStudent == null) {
            Student ns = new Student();
            ns.setClassId(info.schoolClass.getId());
            ns.setFullName(rawStudent);
            ns.setGender("ERKAK");
            matchedStudent = studentService.saveStudent(ns);
        }
        info.student = matchedStudent;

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
        }

        info.valid = true;
        return info;
    }

    private void sendWelcome(long chatId) {
        String msg = """
            👋 **Assalomu alaykum!**

            Bu **Sergeli TIM (sergelitim.uz)** rasmiy analitika va monitoring Telegram boti.

            📌 **Bot imkoniyatlari:**
            • 📜 Xalqaro va respublika sertifikatlarini yuborish (IELTS, CEFR, SAT, IT, Fan olimpiadalari)
            • 👤 O'quvchining shaxsiy ishi uchun fotosuratini biriktirish
            • 📊 Sinf statistikasi va o'quvchilar ro'yxatini ko'rish
            • 🏆 Maktab bo'yicha eng yaxshi natijalar reytingi

            🚀 **Tezkor boshlash:**
            Sertifikat rasmini tashlang va izohiga yozing:
            `9-B [Familiya Ism] IELTS 7.5`

            *(Yoki quyidagi tugmalardan birini tanlang)*
            """;
        sendMd(chatId, msg, getMainMenuKeyboard());
    }

    private void sendHelp(long chatId) {
        String msg = """
            📖 **Sergeli TIM — Botdan foydalanish yo'riqnomasi:**

            🔹 **1-usul: Ustun ko'rinishida (Tavsiya etiladi):**
            Sertifikat fotosuratini biriktirib, izohiga quyidagicha yozing:
            `/cert`
            `Sinf: 9-B`
            `O'quvchi: [Familiya Ism]`
            `Sertifikat: IELTS 7.5`
            `Ball: 7.5`

            🔹 **2-usul: Bir qatorli qisqa format (Eng tez):**
            `9-B [Familiya Ism] IELTS 7.5`

            🔹 **3-usul: 👥 Butun sinf / Bir nechta o'quvchi (Starostalar uchun):**
            Rasmlarni biriktirib (albom shaklida), izohiga yozing:
            `/certs 9-B`
            `1. [Familiya Ism] - IELTS 7.5`
            `2. [Familiya Ism] - SAT 1400`
            `3. [Familiya Ism] - Milliy B2`

            🔹 **4-usul: 👤 Bitta o'quvchining bir nechta sertifikati:**
            `/cert 9-B [Familiya Ism]`
            `1. IELTS 7.5`
            `2. SAT 1400`

            🔹 **5-usul: Shunchaki rasmni tashlash:**
            Fotosuratni izohsiz tashlasangiz, bot sizdan ma'lumotlarni so'rab oladi.

            🔹 **6-usul: O'quvchining shaxsiy fotosurati:**
            `/photo 9-B [Familiya Ism]`
            """;
        sendMd(chatId, msg, getMainMenuKeyboard());
    }

    private ReplyKeyboardMarkup getMainMenuKeyboard() {
        return new ReplyKeyboardMarkup(
                new KeyboardButton[]{new KeyboardButton("📑 Sertifikat yuborish"), new KeyboardButton("👤 O'quvchi rasmini yuklash")},
                new KeyboardButton[]{new KeyboardButton("🏫 Mening sinfim"), new KeyboardButton("📊 Sinfim statistikasi")},
                new KeyboardButton[]{new KeyboardButton("🏆 Top o'quvchilar"), new KeyboardButton("ℹ️ Yordam")}
        ).resizeKeyboard(true);
    }

    private ReplyKeyboardMarkup getCancelKeyboard() {
        return new ReplyKeyboardMarkup(new KeyboardButton("❌ Bekor qilish")).resizeKeyboard(true);
    }

    private void startCertWizard(long chatId) {
        String msg = """
            📑 **Sertifikatni tezkor yuborish usullari:**

            1️⃣ **Rasm va tayyor shablon bilan (Bitta o'quvchi):**
            Sertifikat fotosuratini biriktirib, izohiga yozing:
            `/cert`
            `Sinf: 9-B`
            `O'quvchi: [Familiya Ism]`
            `Sertifikat: IELTS 7.5`
            `Ball: 7.5`

            2️⃣ **Qisqa ko'rinishda (Eng tez):**
            `9-B [Familiya Ism] IELTS 7.5`

            3️⃣ **👥 Bir nechta o'quvchini bir martada yuborish (Starostalar uchun):**
            Bir nechta rasmni biriktirib izohiga yozing:
            `/certs 9-B`
            `1. [Familiya Ism] - IELTS 7.5`
            `2. [Familiya Ism] - SAT 1400`
            `3. [Familiya Ism] - Milliy B2`

            4️⃣ **Avval rasmni yuborish:**
            Rasmni shunchaki tashlang, bot sizdan ma'lumotlarni so'rab oladi.

            👇 *Yoki hozir sinfni yozing (masalan: `9-B`):*
            """;
        UserSession s = new UserSession();
        s.mode = "CERT";
        s.step = "AWAIT_CLASS";
        sessions.put(chatId, s);
        sendMd(chatId, msg, getCancelKeyboard());
    }

    private void startPhotoWizard(long chatId) {
        UserSession s = new UserSession();
        s.mode = "STUDENT_PHOTO";
        s.step = "AWAIT_CLASS";
        sessions.put(chatId, s);

        String msg = "👤 O'quvchi rasmini biriktirish:\n1-qadam: O'quvchi qaysi sinfda o'qiydi? (masalan: `9-B` yoki `9-02-A`):";
        sendMd(chatId, msg, getCancelKeyboard());
    }

    private void handleWizardStep(long chatId, String text, Update u, UserSession session, String sender) {
        List<SchoolClass> allClasses = classService.getAllClasses();

        switch (session.step) {
            case "AWAIT_CLASS" -> {
                SchoolClass matched = FuzzyMatcher.matchClass(text, allClasses);
                if (matched == null) {
                    bot.execute(new SendMessage(chatId, "⚠️ Bunday sinf topilmadi. Qaytadan tekshirib kiriting (masalan: `9-B`, `11-G`, `7-01-A`):"));
                    return;
                }
                session.schoolClass = matched;
                session.step = "AWAIT_STUDENT";

                List<Student> students = studentService.getStudentsByClassId(matched.getId());
                StringBuilder sb = new StringBuilder();
                sb.append("✅ Sinf tanlandi: **").append(matched.getCode())
                  .append(" (").append(matched.getLegacyCode()).append(")**\n\n");
                sb.append("📌 2-qadam: O'quvchining familiyasi va ismini kiriting:");

                if (!students.isEmpty()) {
                    sb.append("\n\n*Ushbu sinfdagi mavjud o'quvchilar:*");
                    for (Student st : students) {
                        sb.append("\n• ").append(st.getFullName());
                    }
                }
                sendMd(chatId, sb.toString());
            }
            case "AWAIT_STUDENT" -> {
                if (!isValidStudentName(text)) {
                    bot.execute(new SendMessage(chatId, "⚠️ O'quvchining haqiqiy F.I.SH. (ism va familiyasi) noto'g'ri kiritildi.\nIltimos, haqiqiy familiya va ismni to'liq kiriting (masalan: `Jasur Karimov`):"));
                    return;
                }
                List<Student> students = studentService.getStudentsByClassId(session.schoolClass.getId());
                Student matched = FuzzyMatcher.matchStudent(text, students);

                if (matched == null) {
                    // Create new student in this class if not found
                    Student newS = new Student();
                    newS.setClassId(session.schoolClass.getId());
                    newS.setFullName(text.trim());
                    newS.setGender("ERKAK");
                    matched = studentService.saveStudent(newS);
                }
                session.student = matched;

                if ("STUDENT_PHOTO".equals(session.mode)) {
                    session.step = "AWAIT_STUDENT_PHOTO";
                    bot.execute(new SendMessage(chatId, "📸 Endi " + matched.getFullName() + " ning shaxsiy rasmini yuboring (fayl yoki fotosurat sifatida):"));
                } else {
                    session.step = "AWAIT_CATEGORY";
                    String msg = "📌 3-qadam: Sertifikat yo'nalishini kiriting yoki tanlang:\n(IELTS, CEFR, SAT, IT, OLIMPIADA, FAN, BOSHQA)";
                    bot.execute(new SendMessage(chatId, msg));
                }
            }
            case "AWAIT_STUDENT_PHOTO" -> {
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
                session.category = FuzzyMatcher.matchCategory(text);
                session.step = "AWAIT_TITLE";
                bot.execute(new SendMessage(chatId, "📌 4-qadam: Sertifikatning to'liq nomini kiriting (masalan: `IELTS Academic`, `Front-End sertifikati`):"));
            }
            case "AWAIT_TITLE" -> {
                session.title = text.trim();
                session.step = "AWAIT_SCORE";
                bot.execute(new SendMessage(chatId, "📌 5-qadam: Olingan ball yoki natijani kiriting (masalan: `7.5`, `1400`, `1-o'rin`, `C1`):"));
            }
            case "AWAIT_SCORE" -> {
                session.score = text.trim();
                session.step = "AWAIT_PHOTO";
                bot.execute(new SendMessage(chatId, "📌 6-qadam: Sertifikatning fotosuratini yuboring (yuklash MAJBURIY):"));
            }
            case "AWAIT_PHOTO" -> {
                String fileUrl = downloadPhotoOrDoc(u);
                if (fileUrl == null || fileUrl.isBlank()) {
                    bot.execute(new SendMessage(chatId, "⚠️ Sertifikat fotosuratini biriktirish MAJBURIY!\nIltimos, rasm yuboring:"));
                    return;
                }

                Certificate cert = new Certificate();
                cert.setStudentId(session.student.getId());
                cert.setCategory(session.category != null ? session.category : "BOSHQA");
                cert.setTitle(session.title != null ? session.title : "Sertifikat");
                cert.setScore(session.score != null ? session.score : "");
                cert.setIssuer("Sergeli TIM");
                cert.setIssueDate(java.time.LocalDate.now().toString());
                cert.setFileUrl(fileUrl != null ? fileUrl : "");
                cert.setVerified(true);
                cert.setSubmittedBy(sender);

                certificateService.saveCertificate(cert);
                if (cert.getId() != null) {
                    lastCertsPerUser.put(chatId, List.of(cert.getId()));
                }
                sessions.remove(chatId);

                String success = String.format("""
                    🎉 **Sertifikat muvaffaqiyatli qabul qilindi!**
                    
                    • **O'quvchi:** %s
                    • **Sinf:** %s (%s)
                    • **Yo'nalish:** %s
                    • **Sertifikat:** %s
                    • **Natija/Ball:** %s
                    • **Holati:** Tasdiqlandi va saytga joylandi
                    """,
                    session.student.getFullName(),
                    session.schoolClass.getCode(),
                    session.schoolClass.getLegacyCode(),
                    cert.getCategory(),
                    cert.getTitle(),
                    cert.getScore()
                );
                sendMd(chatId, success, getMainMenuKeyboard());
            }
        }
    }

    private void handleFastCertSubmission(long chatId, String text, Update u, String sender) {
        String fileUrl = downloadPhotoOrDoc(u);
        List<String> fileUrls = (fileUrl != null) ? List.of(fileUrl) : Collections.emptyList();
        handleFastCertSubmission(chatId, text, fileUrls, sender);
    }

    private boolean handleFastCertSubmission(long chatId, String text, List<String> fileUrls, String sender) {
        if (fileUrls.isEmpty()) {
            sendMd(chatId, """
                ⚠️ **Sertifikat fotosuratini biriktirish MAJBURIY!**
                
                Sertifikatni ro'yxatdan o'tkazish uchun fotosuratni biriktirish shart. Iltimos, sertifikat rasmini biriktirib, uning izohiga (caption) ma'lumotlarni yozing yoki fotosuratni botga tashlang.
                """, getMainMenuKeyboard());
            return false;
        }

        String trimmed = text.trim();
        String[] lines = trimmed.split("\n");
        String firstLine = lines[0].trim();
        SchoolClass boundClass = getBoundClassForUser(chatId, sender);

        // 1. Check if single-line format
        if (lines.length == 1) {
            ParsedCertInfo singleInfo = parseCertInfo(trimmed, boundClass);
            if (singleInfo.valid) {
                saveParsedCert(chatId, singleInfo, !fileUrls.isEmpty() ? fileUrls.get(0) : "", sender);
                return true;
            } else {
                sendMd(chatId, "⚠️ " + (singleInfo.errorMsg != null ? singleInfo.errorMsg : "Ma'lumotlar aniqlanmadi.")
                        + "\n\n📌 Namuna: `" + (boundClass != null ? "Jasur Karimov IELTS 7.5" : "9-B Jasur Karimov IELTS 7.5") + "`");
                return false;
            }
        }

        // 2. Standard template key-value format ("Sinf: 9-B", "O'quvchi: ...", etc.)
        boolean hasKeyValue = trimmed.toLowerCase().contains("sinf:")
                || trimmed.toLowerCase().contains("o'quvchi:")
                || trimmed.toLowerCase().contains("oquvchi:")
                || trimmed.toLowerCase().contains("sertifikat:");

        // 3. Check for batch format (multiple lines with /certs or list of students)
        boolean looksLikeBatch = !hasKeyValue && lines.length > 1 && (
                firstLine.toLowerCase().matches("^(?i)/certs?(@[a-zA-Z0-9_]+)?(\\s+.*|$)")
                || boundClass != null
                || (FuzzyMatcher.matchClass(firstLine.replaceFirst("^(?i)/certs?(@[a-zA-Z0-9_]+)?\\s*", "").trim(), classService.getAllClasses()) != null)
        );

        if (looksLikeBatch) {
            return handleBatchCertSubmission(chatId, lines, fileUrls, sender);
        }

        // 4. Key-value template format ("Sinf: 9-B", "O'quvchi: ...", etc.)
        Map<String, String> map = new HashMap<>();
        List<String> extraCerts = new ArrayList<>();

        for (String line : lines) {
            int colonIdx = line.indexOf(':');
            if (colonIdx > 0) {
                String key = line.substring(0, colonIdx).trim().toLowerCase(Locale.ROOT);
                String val = line.substring(colonIdx + 1).trim();
                map.put(key, val);
            } else if (line.trim().matches("^[0-9]+[.)\\-]\\s+.*") || line.trim().startsWith("-")) {
                extraCerts.add(line.trim().replaceFirst("^[0-9]+[.)\\-]\\s*", "").replaceFirst("^-\\s*", ""));
            }
        }

        String rawClass = map.getOrDefault("sinf", map.get("class"));
        String rawStudent = map.getOrDefault("o'quvchi", map.getOrDefault("oquvchi", map.get("student")));
        String rawCert = map.getOrDefault("sertifikat", map.getOrDefault("nomi", map.get("cert")));
        String rawScore = map.getOrDefault("ball", map.getOrDefault("natija", map.get("score")));
        String rawIssuer = map.getOrDefault("tashkilot", map.getOrDefault("kimdan", "Sergeli TIM"));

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
            ns.setFullName(rawStudent);
            ns.setGender("ERKAK");
            matchedStudent = studentService.saveStudent(ns);
        }

        String mainFileUrl = !fileUrls.isEmpty() ? fileUrls.get(0) : "";

        // If main rawCert specified, add it
        List<Certificate> savedList = new ArrayList<>();
        if (rawCert != null && !rawCert.isBlank()) {
            Certificate c = new Certificate();
            c.setStudentId(matchedStudent.getId());
            c.setCategory(FuzzyMatcher.matchCategory(rawCert));
            c.setTitle(rawCert);
            c.setScore(rawScore != null ? rawScore : "-");
            c.setIssuer(rawIssuer);
            c.setIssueDate(java.time.LocalDate.now().toString());
            c.setFileUrl(mainFileUrl);
            c.setVerified(true);
            c.setSubmittedBy(sender);
            certificateService.saveCertificate(c);
            savedList.add(c);
        }

        // If additional numbered certs in same message
        for (int i = 0; i < extraCerts.size(); i++) {
            String extra = extraCerts.get(i);
            String cTitle = extra;
            String cScore = "-";
            if (extra.contains("-")) {
                String[] p = extra.split("-", 2);
                cTitle = p[0].trim();
                cScore = p[1].trim();
            }
            int fileIdx = i + 1;
            String extraFileUrl = (fileIdx < fileUrls.size()) ? fileUrls.get(fileIdx) : mainFileUrl;

            Certificate c = new Certificate();
            c.setStudentId(matchedStudent.getId());
            c.setCategory(FuzzyMatcher.matchCategory(cTitle));
            c.setTitle(cTitle);
            c.setScore(cScore);
            c.setIssuer(rawIssuer);
            c.setIssueDate(java.time.LocalDate.now().toString());
            c.setFileUrl(extraFileUrl);
            c.setVerified(true);
            c.setSubmittedBy(sender);
            certificateService.saveCertificate(c);
            savedList.add(c);
        }

        // If there were multiple files uploaded without extra cert lines, attach them as numbered certs
        if (extraCerts.isEmpty() && fileUrls.size() > 1) {
            for (int i = 1; i < fileUrls.size(); i++) {
                Certificate c = new Certificate();
                c.setStudentId(matchedStudent.getId());
                c.setCategory(FuzzyMatcher.matchCategory(rawCert));
                c.setTitle((rawCert != null ? rawCert : "Sertifikat") + " #" + (i + 1));
                c.setScore(rawScore != null ? rawScore : "-");
                c.setIssuer(rawIssuer);
                c.setIssueDate(java.time.LocalDate.now().toString());
                c.setFileUrl(fileUrls.get(i));
                c.setVerified(true);
                c.setSubmittedBy(sender);
                certificateService.saveCertificate(c);
                savedList.add(c);
            }
        }

        List<Long> savedIds = savedList.stream().map(Certificate::getId).filter(Objects::nonNull).toList();
        if (!savedIds.isEmpty()) {
            lastCertsPerUser.put(chatId, savedIds);
        }

        StringBuilder reply = new StringBuilder();
        reply.append("✅ **Qabul qilindi va tizimga qo'shildi!**\n\n");
        reply.append("• **Sinf:** ").append(matchedClass.getCode()).append(" (").append(matchedClass.getLegacyCode()).append(")\n");
        reply.append("• **O'quvchi:** ").append(matchedStudent.getFullName()).append("\n");
        reply.append("• **Qo'shilgan sertifikatlar (").append(savedList.size()).append(" ta):**\n");
        for (int i = 0; i < savedList.size(); i++) {
            Certificate sc = savedList.get(i);
            reply.append("  ").append(i + 1).append(". ").append(sc.getTitle()).append(" (Ball: ").append(sc.getScore()).append(")\n");
        }
        if (!fileUrls.isEmpty()) {
            reply.append("• **Fayllar:** ").append(fileUrls.size()).append(" ta rasm biriktirildi\n");
        }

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

        // Clean lines: trim and filter out blank lines
        List<String> cleanLines = new java.util.ArrayList<>();
        for (String l : lines) {
            String tr = l.trim();
            if (!tr.isBlank()) cleanLines.add(tr);
        }

        if (cleanLines.isEmpty()) {
            bot.execute(new SendMessage(chatId, "⚠️ Hech qanday ma'lumot topilmadi.").replyMarkup(getMainMenuKeyboard()));
            return false;
        }

        String firstLine = cleanLines.get(0);
        String rawHeader = firstLine.replaceFirst("^(?i)/certs?(@[a-zA-Z0-9_]+)?\\s*", "").trim();
        int contentStartIndex = 1;

        // If line 1 was just "/certs" or "/cert" and nothing else, class code is likely on line 2
        if (rawHeader.isBlank() && cleanLines.size() > 1) {
            rawHeader = cleanLines.get(1).replaceFirst("^(?i)sinf:\\s*", "").trim();
            contentStartIndex = 2;
        }

        List<SchoolClass> classes = classService.getAllClasses();
        String[] headerWords = rawHeader.split("\\s+");
        SchoolClass matchedClass = FuzzyMatcher.matchClass(headerWords[0], classes);
        if (matchedClass == null && headerWords.length > 1) {
            matchedClass = FuzzyMatcher.matchClass(headerWords[0] + " " + headerWords[1], classes);
        }

        if (matchedClass == null) {
            SchoolClass bound = getBoundClassForUser(chatId, sender);
            if (bound != null) {
                matchedClass = bound;
                if (!firstLine.toLowerCase().startsWith("/cert")) {
                    contentStartIndex = 0;
                }
            } else {
                sendMd(chatId, "⚠️ '" + rawHeader + "' sinf nomi aniqlanmadi.\nMasalan: `/certs 9-A` yoki `/certs 9-B`\nYoki quyidagi «🏫 Mening sinfim» tugmasi orqali o'z sinfingizni bir marta belgilab oling.");
                return false;
            }
        }

        // Check if header contains a specific student name after class code:
        // e.g. "/cert 9-B Jasur Karimov" (headerWords > 1 where remainder is a student name)
        String remainderStudent = "";
        int classWordCount = 1;
        if (headerWords.length > 1 && FuzzyMatcher.matchClass(headerWords[0] + " " + headerWords[1], classes) != null) {
            classWordCount = 2;
        }
        if (headerWords.length > classWordCount) {
            StringBuilder sbRem = new StringBuilder();
            for (int w = classWordCount; w < headerWords.length; w++) {
                if (sbRem.length() > 0) sbRem.append(" ");
                sbRem.append(headerWords[w]);
            }
            remainderStudent = sbRem.toString().trim();
        }

        // Determine if it is Multi-student or Single student with multiple certs:
        boolean isMultiStudent = firstLine.toLowerCase().startsWith("/certs") || contentStartIndex == 0;
        if (!isMultiStudent && contentStartIndex < cleanLines.size()) {
            String probe = cleanLines.get(contentStartIndex).replaceFirst("^[0-9]+[.)\\-:]\\s*", "").trim();
            if (probe.contains(" - ") || probe.contains(" – ") || probe.contains(" — ") || probe.contains(":")) {
                isMultiStudent = true;
            }
        }

        List<Student> students = studentService.getStudentsByClassId(matchedClass.getId());

        if (isMultiStudent) {
            int addedCount = 0;
            List<Long> savedIds = new ArrayList<>();
            StringBuilder sb = new StringBuilder();
            sb.append("✅ **Ommaviy sertifikatlar muvaffaqiyatli saqlandi!**\n");
            sb.append("Sinf: **").append(matchedClass.getCode()).append("** (").append(matchedClass.getLegacyCode()).append(")\n\n");

            for (int i = contentStartIndex; i < cleanLines.size(); i++) {
                String line = cleanLines.get(i).trim();
                line = line.replaceFirst("^[0-9]+[.)\\-:]\\s*", "").replaceFirst("^[-*•]\\s*", "").trim();
                if (line.isBlank()) continue;

                String studentName = "";
                String certDetails = "";

                String[] parts = line.split("\\s*[-–—:]\\s*", 2);
                if (parts.length == 2 && !parts[0].isBlank() && !parts[1].isBlank()) {
                    studentName = parts[0].trim();
                    certDetails = parts[1].trim();
                } else {
                    // Try splitting before known certificate words if no delimiter
                    String lower = line.toLowerCase();
                    int idx = -1;
                    String[] certKeywords = {"ielts", "sat", "cefr", "milliy", "cambridge", "toefl", "b2", "c1", "a2", "b1"};
                    for (String kw : certKeywords) {
                        java.util.regex.Matcher mKw = java.util.regex.Pattern.compile("\\b" + kw + "\\b").matcher(lower);
                        if (mKw.find() && mKw.start() > 0 && (idx == -1 || mKw.start() < idx)) {
                            idx = mKw.start();
                        }
                    }
                    if (idx > 0) {
                        studentName = line.substring(0, idx).trim();
                        certDetails = line.substring(idx).trim();
                    } else {
                        continue;
                    }
                }

                if (!isValidStudentName(studentName)) {
                    continue;
                }

                Student matchedStudent = FuzzyMatcher.matchStudent(studentName, students);
                if (matchedStudent == null) {
                    Student ns = new Student();
                    ns.setClassId(matchedClass.getId());
                    ns.setFullName(studentName);
                    ns.setGender("ERKAK");
                    matchedStudent = studentService.saveStudent(ns);
                    if (matchedStudent != null) students.add(matchedStudent);
                }

                String score = "-";
                String[] words = certDetails.split("\\s+");
                String lastWord = words[words.length - 1];
                if (lastWord.matches("^[0-9]+(\\.[0-9]+)?$") || lastWord.matches("(?i)^[A-C][1-2]$")) {
                    score = lastWord;
                }

                String fileUrl = (addedCount < fileUrls.size()) ? fileUrls.get(addedCount) : (!fileUrls.isEmpty() ? fileUrls.get(0) : "");

                Certificate c = new Certificate();
                c.setStudentId(matchedStudent.getId());
                c.setCategory(FuzzyMatcher.matchCategory(certDetails));
                c.setTitle(certDetails);
                c.setScore(score);
                c.setIssuer("Sergeli TIM");
                c.setIssueDate(java.time.LocalDate.now().toString());
                c.setFileUrl(fileUrl != null ? fileUrl : "");
                c.setVerified(true);
                c.setSubmittedBy(sender);
                certificateService.saveCertificate(c);

                if (c.getId() != null) {
                    savedIds.add(c.getId());
                }

                addedCount++;
                sb.append(addedCount).append(". **").append(matchedStudent.getFullName()).append("** — ")
                        .append(certDetails).append("\n");
            }

            if (addedCount == 0) {
                sendMd(chatId, "⚠️ Hech qanday o'quvchi ma'lumoti aniqlanmadi.\nHar bir qatorda to'liq ism-familiya bilan `Familiya Ism - Sertifikat nomi` ko'rinishida yozing.\nMasalan:\n`/certs 9-A`\n`1. Jasur Karimov - IELTS 7.5`\n`2. Malika Olimova - SAT 1400`");
                return false;
            }

            if (!savedIds.isEmpty()) {
                lastCertsPerUser.put(chatId, savedIds);
            }

            sb.append("\n• Holati: Rasmiy monitoring portaliga joylandi ✅");

            InlineKeyboardMarkup cancelMarkup = new InlineKeyboardMarkup(
                new InlineKeyboardButton("❌ Xatolik ketdi (Oxirgisini bekor qilish)").callbackData("cancel_last_cert")
            );
            sendMd(chatId, sb.toString(), cancelMarkup);
            return true;
        }

        // Single student with multiple certs
        if (remainderStudent.isBlank() || !isValidStudentName(remainderStudent)) {
            sendMd(chatId, "⚠️ O'quvchi ismi aniqlanmadi.\nMasalan: `/cert 9-B Jasur Karimov`\nva har bir qatorda sertifikatlarni yozing.");
            return false;
        }

        Student matchedStudent = FuzzyMatcher.matchStudent(remainderStudent, students);
        if (matchedStudent == null) {
            Student ns = new Student();
            ns.setClassId(matchedClass.getId());
            ns.setFullName(remainderStudent);
            ns.setGender("ERKAK");
            matchedStudent = studentService.saveStudent(ns);
        }

        int count = 0;
        List<Long> savedIds = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        sb.append("✅ **O'quvchiga sertifikatlar biriktirildi!**\n");
        sb.append("O'quvchi: **").append(matchedStudent.getFullName()).append("** (").append(matchedClass.getCode()).append(")\n\n");

        for (int i = contentStartIndex; i < cleanLines.size(); i++) {
            String certLine = cleanLines.get(i).trim().replaceFirst("^[0-9]+[.)\\-:]\\s*", "").replaceFirst("^[-*•]\\s*", "").trim();
            if (certLine.isBlank()) continue;

            String score = "-";
            String[] words = certLine.split("\\s+");
            String lastWord = words[words.length - 1];
            if (lastWord.matches("^[0-9]+(\\.[0-9]+)?$") || lastWord.matches("(?i)^[A-C][1-2]$")) {
                score = lastWord;
            }

            String fileUrl = (count < fileUrls.size()) ? fileUrls.get(count) : (!fileUrls.isEmpty() ? fileUrls.get(0) : "");

            Certificate c = new Certificate();
            c.setStudentId(matchedStudent.getId());
            c.setCategory(FuzzyMatcher.matchCategory(certLine));
            c.setTitle(certLine);
            c.setScore(score);
            c.setIssuer("Sergeli TIM");
            c.setIssueDate(java.time.LocalDate.now().toString());
            c.setFileUrl(fileUrl != null ? fileUrl : "");
            c.setVerified(true);
            c.setSubmittedBy(sender);
            certificateService.saveCertificate(c);

            if (c.getId() != null) {
                savedIds.add(c.getId());
            }

            count++;
            sb.append(count).append(". ").append(certLine).append("\n");
        }

        if (count == 0) {
            sendMd(chatId, "⚠️ Sertifikatlar ro'yxati topilmadi.");
            return false;
        }

        if (!savedIds.isEmpty()) {
            lastCertsPerUser.put(chatId, savedIds);
        }

        sb.append("\n• Holati: Rasmiy monitoring portaliga joylandi ✅");

        InlineKeyboardMarkup cancelMarkup = new InlineKeyboardMarkup(
            new InlineKeyboardButton("❌ Xatolik ketdi (Oxirgisini bekor qilish)").callbackData("cancel_last_cert")
        );
        sendMd(chatId, sb.toString(), cancelMarkup);
        return true;
    }

    private boolean saveSingleCertFromText(long chatId, String text, String fileUrl, String sender) {
        SchoolClass bound = getBoundClassForUser(chatId, sender);
        ParsedCertInfo info = parseCertInfo(text, bound);
        if (!info.valid) {
            sendMd(chatId, "⚠️ " + (info.errorMsg != null ? info.errorMsg : "Ma'lumotlar aniqlanmadi.") + "\nMasalan: `" + (bound != null ? "Jasur Karimov IELTS 7.5" : "9-B Jasur Karimov IELTS 7.5") + "`");
            return false;
        }
        saveParsedCert(chatId, info, fileUrl, sender);
        return true;
    }

    private void saveAllCertsToOneStudent(long chatId, String text, List<String> fileUrls, String sender) {
        SchoolClass bound = getBoundClassForUser(chatId, sender);
        ParsedCertInfo info = parseCertInfo(text, bound);
        if (!info.valid) {
            sendMd(chatId, "⚠️ " + (info.errorMsg != null ? info.errorMsg : "Ma'lumotlar aniqlanmadi.") + "\nMasalan: `" + (bound != null ? "Jasur Karimov IELTS 7.5" : "9-B Jasur Karimov") + "`");
            return;
        }

        List<Long> savedIds = new ArrayList<>();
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
            c.setVerified(true);
            c.setSubmittedBy(sender);
            certificateService.saveCertificate(c);
            if (c.getId() != null) savedIds.add(c.getId());
        }
        if (!savedIds.isEmpty()) {
            lastCertsPerUser.put(chatId, savedIds);
        }

        String msg = String.format("""
            🎉 **Muvaffaqiyatli saqlandi!**

            • **O'quvchi:** %s
            • **Sinf:** %s (%s)
            • **Biriktirilgan sertifikatlar soni:** %d ta
            • **Holati:** Sayt va monitoring bazasiga joylandi ✅
            """,
                info.student.getFullName(),
                info.schoolClass.getCode(),
                info.schoolClass.getLegacyCode(),
                fileUrls.size()
        );
        InlineKeyboardMarkup cancelMarkup = new InlineKeyboardMarkup(
            new InlineKeyboardButton("❌ Xatolik ketdi (Oxirgisini bekor qilish)").callbackData("cancel_last_cert")
        );
        sendMd(chatId, msg, cancelMarkup);
    }

    private void handleFastPhotoSubmission(long chatId, String caption, Update u) {
        String[] parts = caption.trim().split("\\s+", 3);
        if (parts.length < 3) {
            bot.execute(new SendMessage(chatId, "⚠️ Foydalanish: rasmni yuborib izohiga `/photo [sinf] [ism]` yozing. Masalan:\n`/photo 9-B [Familiya Ism]`"));
            return;
        }
        String rawClass = parts[1];
        String rawStudent = parts[2].trim();
        if (!isValidStudentName(rawStudent)) {
            bot.execute(new SendMessage(chatId, "⚠️ O'quvchining haqiqiy familiya va ismi to'liq aniqlanmadi.\nIltimos, o'quvchining familiyasi va ismini to'liq kiriting (kamida 2 so'z)."));
            return;
        }

        List<SchoolClass> classes = classService.getAllClasses();
        SchoolClass matchedClass = FuzzyMatcher.matchClass(rawClass, classes);
        if (matchedClass == null) {
            bot.execute(new SendMessage(chatId, "⚠️ Sinf topilmadi: " + rawClass));
            return;
        }

        List<Student> students = studentService.getStudentsByClassId(matchedClass.getId());
        Student matchedStudent = FuzzyMatcher.matchStudent(rawStudent, students);
        if (matchedStudent == null) {
            bot.execute(new SendMessage(chatId, "⚠️ " + matchedClass.getCode() + " sinfida bunday o'quvchi topilmadi: " + rawStudent));
            return;
        }

        String photoUrl = downloadPhotoOrDoc(u);
        if (photoUrl != null) {
            studentService.updateStudentPhoto(matchedStudent.getId(), photoUrl);
            bot.execute(new SendMessage(chatId, "✅ " + matchedStudent.getFullName() + " ning shaxsiy rasmi yangilandi!"));
        } else {
            bot.execute(new SendMessage(chatId, "⚠️ Rasm yuklanmadi."));
        }
    }

    private void sendClassSelectMenu(long chatId) {
        List<SchoolClass> list = classService.getAllClasses();
        StringBuilder sb = new StringBuilder("📊 **Sergeli TIM — Sinflar tahliliy ko'rsatkichlari:**\n\n");
        for (SchoolClass sc : list) {
            sb.append("🏫 **").append(sc.getCode()).append("** (").append(sc.getLegacyCode()).append(")\n")
              .append("   👥 O'quvchilar: **").append(sc.getStudentCount()).append(" nafar**")
              .append(sc.getStreamType() != null && !sc.getStreamType().isBlank() ? " | Yo'nalish: **" + sc.getStreamType() + "**" : "")
              .append("\n\n");
        }
        sb.append("💡 *Ixtiyoriy sinf o'quvchilari ro'yxatini ko'rish uchun sinf kodini yozib yuboring (masalan: `9-B` yoki `10-A`).*");
        sendMd(chatId, sb.toString(), getMainMenuKeyboard());
    }

    private void sendClassStudentsDetails(long chatId, SchoolClass sc) {
        List<Student> students = studentService.getStudentsByClassId(sc.getId());
        StringBuilder sb = new StringBuilder();
        sb.append("🏫 **Sinf:** ").append(sc.getCode()).append(" (").append(sc.getLegacyCode()).append(")\n");
        sb.append("👥 **Jami o'quvchilar:** ").append(students.size()).append(" nafar\n\n");

        if (students.isEmpty()) {
            sb.append("Ushbu sinfda hozircha o'quvchilar mavjud emas.\n");
        } else {
            sb.append("📋 **O'quvchilar va sertifikatlar ro'yxati:**\n");
            int idx = 1;
            for (Student s : students) {
                sb.append(idx++).append(". **").append(s.getFullName()).append("** — ");
                if (s.getCertCount() > 0) {
                    sb.append("🏅 ").append(s.getCertCount()).append(" ta sertifikat");
                } else {
                    sb.append("sertifikatsiz");
                }
                sb.append(" (Ball: ").append(String.format("%.1f", s.getAvgFinal())).append(")\n");
            }
        }
        sb.append("\n💡 *Ushbu sinf o'quvchisiga sertifikat kiritish uchun:*\n`").append(sc.getLegacyCode()).append(" [Ism] [Sertifikat] [Ball]`");
        sendMd(chatId, sb.toString(), getMainMenuKeyboard());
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

    private String downloadPhotoOrDoc(Update u) {
        try {
            String fileId = null;
            String fileExt = ".jpg";

            if (u.message().photo() != null && u.message().photo().length > 0) {
                PhotoSize[] photos = u.message().photo();
                fileId = photos[photos.length - 1].fileId();
            } else if (u.message().document() != null) {
                Document doc = u.message().document();
                fileId = doc.fileId();
                if (doc.fileName() != null && doc.fileName().contains(".")) {
                    fileExt = doc.fileName().substring(doc.fileName().lastIndexOf("."));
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

            try (InputStream in = new URL(fullPath).openStream();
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
