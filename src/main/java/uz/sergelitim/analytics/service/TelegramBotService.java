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

    // Safe message sender: chunks messages > 3800 chars, converts **bold** to Telegram legacy *bold*, and falls back to plain text on Markdown error
    private void sendMd(long chatId, String text, Keyboard replyMarkup) {
        if (bot == null || text == null || text.isEmpty()) return;
        List<String> chunks = splitTelegramMessage(text, 3800);
        for (int i = 0; i < chunks.size(); i++) {
            String chunk = chunks.get(i);
            Keyboard kb = (i == chunks.size() - 1) ? replyMarkup : null;
            String safeMd = chunk.replace("**", "*");
            SendMessage req = new SendMessage(chatId, safeMd).parseMode(ParseMode.Markdown);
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

    public static class MultiPhotoSession {
        public long chatId;
        public String sender;
        public List<String> fileUrls = Collections.synchronizedList(new ArrayList<>());
        public List<Long> savedCertIds = Collections.synchronizedList(new ArrayList<>());
        public int currentIndex = 0;
        public String mode = "COLLECTING"; // "COLLECTING", "ONE_STUDENT", "EACH_STUDENT"
        public long updatedAt = System.currentTimeMillis();
    }
    private final Map<Long, MultiPhotoSession> multiPhotoSessions = new ConcurrentHashMap<>();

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
                    startCertWizard(chatId);
                    return;
                }
                case "👤 O'quvchi rasmini yuklash" -> {
                    multiPhotoSessions.remove(chatId);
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
                    bot.execute(new SendMessage(chatId, "Jarayon bekor qilindi.").replyMarkup(getMainMenuKeyboard()));
                    return;
                }
            }
        }

        // 2.0 Active Interactive Wizard Session MUST take precedence over quick-class lookup & standalone photo handler!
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

        // 2.1 Expire stale multi-photo sessions (> 30 min idle)
        MultiPhotoSession existingMs = multiPhotoSessions.get(chatId);
        if (existingMs != null && (System.currentTimeMillis() - existingMs.updatedAt) > 30 * 60 * 1000L) {
            multiPhotoSessions.remove(chatId);
            existingMs = null;
        }

        // 2.2 Template check: /cert alone
        if (text != null && text.trim().matches("(?i)^/certs?(@[a-zA-Z0-9_]+)?$")) {
            sendCertGuide(chatId);
            return;
        }

        // 3. MediaGroup (Album) detection: user sent multiple photos at once
        if (u.message().mediaGroupId() != null) {
            handleMediaGroupUpdate(u, chatId, sender);
            return;
        }

        // 4. Multi-photo / pending-photo active session handling (when user responds with text)
        if (existingMs != null && text != null) {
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

        // 6. Fast Photo submission format: /photo 9-b [Familiya Ism] (with photo attached)
        String msgContent = text != null ? text : caption;
        if (msgContent != null && msgContent.toLowerCase().startsWith("/photo") && (u.message().photo() != null || u.message().document() != null)) {
            handleFastPhotoSubmission(chatId, msgContent, u);
            return;
        }

        // 7. Single photo/document sent with caption or without caption (merges into existing COLLECTING session!)
        if (u.message().photo() != null || u.message().document() != null) {
            String fileUrl = downloadPhotoOrDoc(u);
            if (fileUrl != null) {
                if (caption != null && !caption.isBlank()) {
                    List<String> urls = new ArrayList<>();
                    if (existingMs != null && "COLLECTING".equals(existingMs.mode)) {
                        urls.addAll(existingMs.fileUrls);
                    }
                    urls.add(fileUrl);
                    boolean ok = handleFastCertSubmission(chatId, caption, urls, sender);
                    if (ok) {
                        multiPhotoSessions.remove(chatId);
                    } else {
                        // Preserve uploaded photo(s) so user just fixes the text without re-uploading!
                        storeCollectedPhotos(chatId, sender, urls, false);
                        sendMd(chatId, "💡 *Rasmingiz saqlab qo'yildi!* Qayta yuklashingiz shart emas — faqat yuqoridagi xatoni to'g'rilab matnni yuboring.", getCancelKeyboard());
                    }
                    return;
                }
                // No caption -> append to COLLECTING session so user can send 1, 2, 5, or 20 photos in a row!
                appendCollectedPhotos(chatId, sender, List.of(fileUrl));
                return;
            }
        }

        // 8. Text-based certificate submission WITHOUT PHOTO -> REJECT
        if (text != null && (text.toLowerCase().startsWith("/cert") || text.toLowerCase().contains("sinf:") || looksLikeCertText(text))) {
            sendMd(chatId, """
                ⚠️ **Sertifikat fotosuratini biriktirish MAJBURIY!**
                
                Sertifikatni ro'yxatdan o'tkazish uchun fotosuratni yuklash shart. Iltimos, sertifikat rasmini (yoki rasmlarini) biriktirib, uning izohiga (caption) ma'lumotlarni yozing yoki avval rasmlarni botga tashlang.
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

    private void storeCollectedPhotos(long chatId, String sender, List<String> fileUrls, boolean sendPrompt) {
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
        MultiPhotoSession ms = multiPhotoSessions.compute(chatId, (k, existing) -> {
            if (existing != null && "COLLECTING".equals(existing.mode)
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
        sendCollectedPhotosPrompt(chatId, sender, ms);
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
            String example = bound != null
                    ? "`1. Jasur Karimov - IELTS 7.5`\n`2. Malika Olimova - SAT 1400`"
                    : "`/certs 9-B`\n`1. Jasur Karimov - IELTS 7.5`\n`2. Malika Olimova - SAT 1400`";
            String prompt = String.format("""
                📸 Jami **%d ta** sertifikat rasmi yig'ildi!
                %s
                ✅ **Eng tez usul:** Barcha o'quvchilarni hoziroq bitta ro'yxat qilib yozib yuboring (1-rasm → 1-qator, 2-rasm → 2-qator...):
                %s

                👇 *Yoki yana rasm tashlashda davom eting, yoxud pastdagi tugmalardan birini tanlang:*
                """, total, boundLine, example);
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
            // 1500ms debounce so slow mobile uploads of 8-10 photos don't prematurely split the album
            buf.debounceFuture = scheduler.schedule(() -> processMediaGroup(buf), 1500, TimeUnit.MILLISECONDS);
        }
    }

    private void processMediaGroup(MediaGroupBuffer buf) {
        try {
            mediaGroupBuffers.remove(buf.mediaGroupId);

            // Sort updates by Telegram messageId so photos strictly match the order selected by the user!
            List<Update> sortedUpdates;
            synchronized (buf) {
                sortedUpdates = new ArrayList<>(buf.updates);
            }
            sortedUpdates.sort(Comparator.comparingInt(up -> up.message() != null && up.message().messageId() != null ? up.message().messageId() : 0));

            List<String> fileUrls = new ArrayList<>();
            for (Update up : sortedUpdates) {
                String f = downloadPhotoOrDoc(up);
                if (f != null) fileUrls.add(f);
            }

            if (fileUrls.isEmpty()) return;

            // 1. If caption was provided
            if (buf.caption != null && !buf.caption.isBlank()) {
                List<String> allUrls = new ArrayList<>();
                MultiPhotoSession existing = multiPhotoSessions.get(buf.chatId);
                if (existing != null && "COLLECTING".equals(existing.mode)
                        && (System.currentTimeMillis() - existing.updatedAt) < 30 * 60 * 1000L) {
                    allUrls.addAll(existing.fileUrls);
                }
                allUrls.addAll(fileUrls);

                boolean ok = handleFastCertSubmission(buf.chatId, buf.caption.trim(), allUrls, buf.sender);
                if (ok) {
                    multiPhotoSessions.remove(buf.chatId);
                } else {
                    // NEVER lose uploaded album photos on a caption typo!
                    storeCollectedPhotos(buf.chatId, buf.sender, allUrls, false);
                    sendMd(buf.chatId, "💡 **Barcha " + allUrls.size() + " ta rasmingiz saqlab qo'yildi!** Rasmlarni qayta yuklash shart emas — faqat matnni to'g'rilab yuboring.", getCancelKeyboard());
                }
                return;
            }

            // 2. If NO caption was provided -> append to COLLECTING session (merges >10 photo batches seamlessly!)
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

        if ("album_clear".equals(data)) {
            multiPhotoSessions.remove(chatId);
            bot.execute(new SendMessage(chatId, "🗑 Yig'ilgan rasmlar bekor qilindi.").replyMarkup(getMainMenuKeyboard()));
            return;
        }

        MultiPhotoSession ms = multiPhotoSessions.get(chatId);
        if (ms == null) {
            bot.execute(new SendMessage(chatId, "⚠️ Sessiya vaqti tugagan. Rasmlarni qaytadan yuboring."));
            return;
        }
        ms.updatedAt = System.currentTimeMillis();

        if ("album_one_student".equals(data)) {
            ms.mode = "ONE_STUDENT";
            String sender = cb.from() != null && cb.from().username() != null ? "@" + cb.from().username() : "";
            SchoolClass bound = getBoundClassForUser(chatId, sender);
            String ex = bound != null
                    ? "`Jasur Karimov IELTS 7.5`\nyoki:\n`Jasur Karimov`\n`1. IELTS 7.5`\n`2. SAT 1400`"
                    : "`9-B Jasur Karimov IELTS 7.5`\nyoki:\n`9-B Jasur Karimov`\n`1. IELTS 7.5`\n`2. SAT 1400`";
            String prompt = String.format("📌 Ushbu barcha **%d ta** sertifikat qaysi o'quvchiga tegishli?\n\nNamuna:\n%s", ms.fileUrls.size(), ex);
            sendMd(chatId, prompt, getCancelKeyboard());
        } else if ("album_multi_students".equals(data)) {
            ms.mode = "EACH_STUDENT";
            ms.currentIndex = 0;
            ms.savedCertIds.clear();
            askNextPhotoInQueue(chatId, ms);
        } else if ("album_skip_photo".equals(data)) {
            if ("EACH_STUDENT".equals(ms.mode)) {
                ms.currentIndex++;
                askNextPhotoInQueue(chatId, ms);
            }
        }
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
            sendMd(chatId, "🎉 Jarayon yakunlandi! Jami **" + savedCnt + " ta** sertifikat muvaffaqiyatli saqlandi va saytga joylandi ✅",
                    markup != null ? markup : getMainMenuKeyboard());
            return;
        }

        String fileUrl = ms.fileUrls.get(ms.currentIndex);
        SchoolClass bound = getBoundClassForUser(chatId, ms.sender);
        String ex = bound != null ? "`Jasur Karimov IELTS 7.5`" : "`9-B Jasur Karimov IELTS 7.5`";
        String prompt = String.format("📌 **%d / %d rasm**:\nUshbu sertifikat kimniki? (O'quvchi va natijasi)\nNamuna: %s",
                (ms.currentIndex + 1), ms.fileUrls.size(), ex);

        InlineKeyboardMarkup skipMarkup = new InlineKeyboardMarkup(
                new InlineKeyboardButton("⏭ Bu rasmni o'tkazib yuborish").callbackData("album_skip_photo")
        );

        try {
            java.io.File diskFile = getDiskFileFromUrl(fileUrl);
            if (diskFile != null && diskFile.exists()) {
                var resp = bot.execute(new SendPhoto(chatId, diskFile).caption(prompt.replace("**", "*")).parseMode(ParseMode.Markdown).replyMarkup(skipMarkup));
                if (resp != null && resp.isOk()) return;
            }
        } catch (Exception ignored) {}

        sendMd(chatId, prompt, skipMarkup);
    }

    private void handleMultiPhotoStep(long chatId, String text, MultiPhotoSession ms, String sender) {
        if ("❌ Bekor qilish".equalsIgnoreCase(text.trim())) {
            multiPhotoSessions.remove(chatId);
            bot.execute(new SendMessage(chatId, "Jarayon bekor qilindi.").replyMarkup(getMainMenuKeyboard()));
            return;
        }
        ms.updatedAt = System.currentTimeMillis();

        if ("COLLECTING".equals(ms.mode)) {
            boolean saved = handleFastCertSubmission(chatId, text, new ArrayList<>(ms.fileUrls), sender);
            if (saved) {
                multiPhotoSessions.remove(chatId);
            }
            return;
        }

        if ("ONE_STUDENT".equals(ms.mode)) {
            boolean saved = saveAllCertsToOneStudent(chatId, text, new ArrayList<>(ms.fileUrls), sender);
            if (saved) {
                multiPhotoSessions.remove(chatId);
            }
        } else if ("EACH_STUDENT".equals(ms.mode)) {
            String currentFileUrl = ms.fileUrls.get(ms.currentIndex);
            Long savedId = saveSingleCertFromText(chatId, text, currentFileUrl, sender);
            if (savedId != null) {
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

    private Long saveParsedCert(long chatId, ParsedCertInfo info, String fileUrl, String sender) {
        return saveParsedCert(chatId, info, fileUrl, sender, true);
    }

    private Long saveParsedCert(long chatId, ParsedCertInfo info, String fileUrl, String sender, boolean sendReply) {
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

        if (sendReply) {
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

        // Require at least 2 words (surname + first name), each having >= 2 letters
        String[] parts = clean.split("\\s+");
        if (parts.length < 2) {
            return false;
        }
        int validWords = 0;
        for (String p : parts) {
            String lettersOnly = p.replaceAll("[^a-zA-Zа-яА-ЯёЁўЎқҚғҒҳҲ]", "");
            if (lettersOnly.length() >= 2) {
                validWords++;
            }
        }
        return validWords >= 2;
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
            String targetLine = lines[0].replaceAll("\r?\n", " ").trim();
            targetLine = targetLine.replaceFirst("^[0-9]+[.)\\-:]\\s*", "").replaceFirst("^[-*•]\\s*", "").trim();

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
                    newS.setFullName(FuzzyMatcher.toUzbekLatinIfCyrillic(text.trim()));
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

    private boolean handleFastCertSubmission(long chatId, String text, List<String> fileUrls, String sender) {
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

        // 1. Single-line format (handles BOTH 1 photo and multiple photos attached to 1 student!)
        if (nonEmptyLines.size() == 1) {
            if (fileUrls.size() > 1) {
                return saveAllCertsToOneStudent(chatId, nonEmptyLines.get(0), fileUrls, sender);
            }
            ParsedCertInfo singleInfo = parseCertInfo(nonEmptyLines.get(0), boundClass);
            if (singleInfo.valid) {
                saveParsedCert(chatId, singleInfo, fileUrls.get(0), sender);
                return true;
            } else {
                sendMd(chatId, "⚠️ " + (singleInfo.errorMsg != null ? singleInfo.errorMsg : "Ma'lumotlar aniqlanmadi.")
                        + "\n\n📌 Namuna: `" + (boundClass != null ? "Jasur Karimov IELTS 7.5" : "9-B Jasur Karimov IELTS 7.5") + "`");
                return false;
            }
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
                c.setVerified(true);
                c.setSubmittedBy(sender);
                certificateService.saveCertificate(c);
                if (c.getId() != null) savedIds.add(c.getId());

                added++;
                sb.append(added).append(". **").append(matchedStudent.getFullName()).append("** (")
                        .append(matchedClass.getLegacyCode()).append(") — ")
                        .append(bCert);
                if (!"-".equals(sc)) sb.append(" [").append(sc).append("]");
                sb.append("\n");
            }

            if (added == 0) {
                sendMd(chatId, "⚠️ Hech qanday sertifikat saqlanmadi:\n• " + String.join("\n• ", skipped));
                return false;
            }
            if (!savedIds.isEmpty()) lastCertsPerUser.put(chatId, savedIds);

            sb.append("\n• **Jami saqlandi:** ").append(added).append(" ta sertifikat (").append(fileUrls.size()).append(" ta rasm) ✅");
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
            if (!line.contains(":") && (line.matches("^[0-9]+[.)\\-]\\s+.*") || line.startsWith("-"))) {
                extraCerts.add(line.replaceFirst("^[0-9]+[.)\\-]\\s*", "").replaceFirst("^-\\s*", ""));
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
            c.setVerified(true);
            c.setSubmittedBy(sender);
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
            c.setVerified(true);
            c.setSubmittedBy(sender);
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
        reply.append("• **Fayllar:** ").append(fileUrls.size()).append(" ta rasm biriktirildi 📸\n");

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
            String line1NoNum = firstWithoutCmd.replaceFirst("^[0-9]+[.)\\-:]\\s*", "").replaceFirst("^[-*•]\\s*", "").trim();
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
            String probe = cleanLines.get(contentStartIndex).replaceFirst("^[0-9]+[.)\\-:]\\s*", "").replaceFirst("^[-*•]\\s*", "").trim();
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

        // Case B: Multi-student batch (supports uniform class, bound class, OR per-line class codes!)
        int addedCount = 0;
        List<Long> savedIds = new ArrayList<>();
        List<String> skippedLines = new ArrayList<>();
        Map<Long, List<Student>> studentsCacheByClass = new HashMap<>();

        StringBuilder sb = new StringBuilder();
        sb.append("✅ **Ommaviy sertifikatlar muvaffaqiyatli saqlandi!**\n");
        if (defaultClass != null) {
            sb.append("Asosiy sinf: **").append(defaultClass.getCode()).append("** (").append(defaultClass.getLegacyCode()).append(")\n");
        }
        sb.append("\n");

        for (int i = contentStartIndex; i < cleanLines.size(); i++) {
            String rawLine = cleanLines.get(i).trim();
            String line = rawLine.replaceFirst("^[0-9]+[.)\\-:]\\s*", "").replaceFirst("^[-*•]\\s*", "").trim();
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
                skippedLines.add("`" + rawLine + "` — o'quvchi F.I.SH. kamida 2 so'zdan iborat bo'lishi kerak");
                continue;
            }
            if (certDetails.isBlank()) {
                skippedLines.add("`" + rawLine + "` — sertifikat nomi aniqlanmadi (`Ism Familiya - Sertifikat` ko'rinishida yozing)");
                continue;
            }

            List<Student> classStudents = studentsCacheByClass.computeIfAbsent(
                    rowClass.getId(), cid -> new ArrayList<>(studentService.getStudentsByClassId(cid)));

            Student matchedStudent = FuzzyMatcher.matchStudent(studentName, classStudents);
            if (matchedStudent == null) {
                Student ns = new Student();
                ns.setClassId(rowClass.getId());
                ns.setFullName(FuzzyMatcher.toUzbekLatinIfCyrillic(studentName));
                ns.setGender("ERKAK");
                matchedStudent = studentService.saveStudent(ns);
                if (matchedStudent != null) classStudents.add(matchedStudent);
            }

            String score = extractScore(certDetails);
            String category = FuzzyMatcher.matchCategory(certDetails);
            String issuer = inferIssuer(category, certDetails);
            String fileUrl = (addedCount < fileUrls.size()) ? fileUrls.get(addedCount) : fileUrls.get(0);

            Certificate c = new Certificate();
            c.setStudentId(matchedStudent.getId());
            c.setCategory(category);
            c.setTitle(certDetails);
            c.setScore(score);
            c.setIssuer(issuer);
            c.setIssueDate(java.time.LocalDate.now().toString());
            c.setFileUrl(fileUrl != null ? fileUrl : "");
            c.setVerified(true);
            c.setSubmittedBy(sender);
            certificateService.saveCertificate(c);

            if (c.getId() != null) {
                savedIds.add(c.getId());
            }

            addedCount++;
            sb.append(addedCount).append(". **").append(matchedStudent.getFullName()).append("** (")
                    .append(rowClass.getLegacyCode()).append(") — ")
                    .append(certDetails);
            if (!"-".equals(score)) sb.append(" [").append(score).append("]");
            sb.append("\n");
        }

        if (addedCount == 0) {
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

        if (!savedIds.isEmpty()) {
            lastCertsPerUser.put(chatId, savedIds);
        }

        sb.append("\n• **Jami saqlandi:** ").append(addedCount).append(" ta sertifikat (").append(fileUrls.size()).append(" ta rasm) ✅");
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
        return true;
    }

    private boolean saveMultipleCertsForSingleStudent(long chatId, SchoolClass matchedClass, String studentName,
                                                      List<String> certLines, List<String> fileUrls, String sender) {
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
        sb.append("✅ **O'quvchiga sertifikatlar biriktirildi!**\n");
        sb.append("O'quvchi: **").append(matchedStudent.getFullName()).append("** (")
                .append(matchedClass.getCode()).append(" / ").append(matchedClass.getLegacyCode()).append(")\n\n");

        for (String rawCertLine : certLines) {
            String certLine = rawCertLine.trim().replaceFirst("^[0-9]+[.)\\-:]\\s*", "").replaceFirst("^[-*•]\\s*", "").trim();
            if (certLine.isBlank()) continue;

            String score = extractScore(certLine);
            String category = FuzzyMatcher.matchCategory(certLine);
            String issuer = inferIssuer(category, certLine);
            String fileUrl = (count < fileUrls.size()) ? fileUrls.get(count) : fileUrls.get(0);

            Certificate c = new Certificate();
            c.setStudentId(matchedStudent.getId());
            c.setCategory(category);
            c.setTitle(certLine);
            c.setScore(score);
            c.setIssuer(issuer);
            c.setIssueDate(java.time.LocalDate.now().toString());
            c.setFileUrl(fileUrl != null ? fileUrl : "");
            c.setVerified(true);
            c.setSubmittedBy(sender);
            certificateService.saveCertificate(c);

            if (c.getId() != null) savedIds.add(c.getId());
            count++;
            sb.append(count).append(". ").append(certLine);
            if (!"-".equals(score)) sb.append(" [").append(score).append("]");
            sb.append("\n");
        }

        if (count == 0) {
            sendMd(chatId, "⚠️ Sertifikatlar ro'yxati topilmadi.");
            return false;
        }

        if (!savedIds.isEmpty()) {
            lastCertsPerUser.put(chatId, savedIds);
        }

        sb.append("\n• **Jami:** ").append(count).append(" ta sertifikat (").append(fileUrls.size()).append(" ta rasm) ✅");
        InlineKeyboardMarkup cancelMarkup = new InlineKeyboardMarkup(
            new InlineKeyboardButton("❌ Xatolik ketdi (Oxirgi " + count + " tasini bekor qilish)").callbackData("cancel_last_cert")
        );
        sendMd(chatId, sb.toString(), cancelMarkup);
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

    private boolean saveAllCertsToOneStudent(long chatId, String text, List<String> fileUrls, String sender) {
        // If user sent multiple lines (e.g. "9-B Jasur Karimov\n1. IELTS 7.5\n2. SAT 1400"), parse every certificate properly!
        String[] lines = text.trim().split("\r?\n");
        List<String> clean = new ArrayList<>();
        for (String l : lines) if (!l.trim().isBlank()) clean.add(l.trim());
        if (clean.size() > 1) {
            return handleBatchCertSubmission(chatId, clean.toArray(new String[0]), fileUrls, sender);
        }

        SchoolClass bound = getBoundClassForUser(chatId, sender);
        ParsedCertInfo info = parseCertInfo(text, bound);
        if (!info.valid) {
            sendMd(chatId, "⚠️ " + (info.errorMsg != null ? info.errorMsg : "Ma'lumotlar aniqlanmadi.") + "\nMasalan: `" + (bound != null ? "Jasur Karimov IELTS 7.5" : "9-B Jasur Karimov IELTS 7.5") + "`");
            return false;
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
            • **Sertifikat:** %s (%s)
            • **Biriktirilgan rasmlar soni:** %d ta 📸
            • **Holati:** Sayt va monitoring bazasiga joylandi ✅
            """,
                info.student.getFullName(),
                info.schoolClass.getCode(),
                info.schoolClass.getLegacyCode(),
                info.certTitle,
                info.score,
                fileUrls.size()
        );
        InlineKeyboardMarkup cancelMarkup = new InlineKeyboardMarkup(
            new InlineKeyboardButton("❌ Xatolik ketdi (Oxirgi " + fileUrls.size() + " tasini bekor qilish)").callbackData("cancel_last_cert")
        );
        sendMd(chatId, msg, cancelMarkup);
        return true;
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
                    String rawExt = doc.fileName().substring(doc.fileName().lastIndexOf(".")).replaceAll("[^a-zA-Z0-9.]", "");
                    if (rawExt.length() >= 2 && rawExt.length() <= 6) fileExt = rawExt;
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
