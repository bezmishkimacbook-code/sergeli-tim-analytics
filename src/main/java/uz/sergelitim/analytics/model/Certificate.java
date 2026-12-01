package uz.sergelitim.analytics.model;

public class Certificate {
    private Long id;
    private Long studentId;
    private String studentName;
    private String studentPhone;
    private String classCode;
    private String category;      // IELTS, CEFR, SAT, IT, OLIMPIADA, FAN, BOSHQA
    private String title;         // e.g. IELTS Academic 7.5
    private String score;         // e.g. 7.5, 1450, 1-o'rin, C1, B2
    private String issuer;        // e.g. British Council, Cambridge, IT Park
    private String issueDate;     // e.g. 2026-04-12
    private String fileUrl;       // Photo/PDF path
    private boolean verified;     // true when status == TASDIQLANGAN
    private String status;        // KUTILMOQDA, TASDIQLANGAN, RAD_ETILGAN
    private String reviewNote;    // Admin comment / rejection reason (Izoh)
    private String reviewedBy;    // Admin username/name
    private String reviewedAt;    // Review timestamp
    private Long submittedChatId; // Telegram chatId of sender for review notifications
    private String qrContent;     // Decoded QR code payload/URL
    private boolean qrDetected;   // true if QR code was found in certificate image
    private String fileSha256;    // SHA-256 cryptographic hash for exact duplicate detection
    private String imagePhash;    // 64-bit dHash hex for perceptual near-duplicate detection
    private int trustScore = -1;  // 0-100 forensic authenticity score (-1 = unscanned)
    private String forensicVerdict;  // ISHONCHLI, SHUBHALI, SOXTA_XAVFI
    private String forensicSummary;  // Human-readable Uzbek forensic verdict summary
    private String forensicDetails;  // JSON array of 7-layer forensic checks
    private String submittedBy;   // Starasta username/phone or Admin
    private String createdAt;

    public Certificate() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getStudentId() { return studentId; }
    public void setStudentId(Long studentId) { this.studentId = studentId; }
    public String getStudentName() { return studentName; }
    public void setStudentName(String studentName) { this.studentName = studentName; }
    public String getStudentPhone() { return studentPhone; }
    public void setStudentPhone(String studentPhone) { this.studentPhone = studentPhone; }
    public String getClassCode() { return classCode; }
    public void setClassCode(String classCode) { this.classCode = classCode; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getScore() { return score; }
    public void setScore(String score) { this.score = score; }
    public String getIssuer() { return issuer; }
    public void setIssuer(String issuer) { this.issuer = issuer; }
    public String getIssueDate() { return issueDate; }
    public void setIssueDate(String issueDate) { this.issueDate = issueDate; }
    public String getFileUrl() { return fileUrl; }
    public void setFileUrl(String fileUrl) { this.fileUrl = fileUrl; }
    public boolean isVerified() { return verified; }
    public void setVerified(boolean verified) { this.verified = verified; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getReviewNote() { return reviewNote; }
    public void setReviewNote(String reviewNote) { this.reviewNote = reviewNote; }
    public String getReviewedBy() { return reviewedBy; }
    public void setReviewedBy(String reviewedBy) { this.reviewedBy = reviewedBy; }
    public String getReviewedAt() { return reviewedAt; }
    public void setReviewedAt(String reviewedAt) { this.reviewedAt = reviewedAt; }
    public Long getSubmittedChatId() { return submittedChatId; }
    public void setSubmittedChatId(Long submittedChatId) { this.submittedChatId = submittedChatId; }
    public String getQrContent() { return qrContent; }
    public void setQrContent(String qrContent) { this.qrContent = qrContent; }
    public boolean isQrDetected() { return qrDetected; }
    public void setQrDetected(boolean qrDetected) { this.qrDetected = qrDetected; }
    public String getFileSha256() { return fileSha256; }
    public void setFileSha256(String fileSha256) { this.fileSha256 = fileSha256; }
    public String getImagePhash() { return imagePhash; }
    public void setImagePhash(String imagePhash) { this.imagePhash = imagePhash; }
    public int getTrustScore() { return trustScore; }
    public void setTrustScore(int trustScore) { this.trustScore = trustScore; }
    public String getForensicVerdict() { return forensicVerdict; }
    public void setForensicVerdict(String forensicVerdict) { this.forensicVerdict = forensicVerdict; }
    public String getForensicSummary() { return forensicSummary; }
    public void setForensicSummary(String forensicSummary) { this.forensicSummary = forensicSummary; }
    public String getForensicDetails() { return forensicDetails; }
    public void setForensicDetails(String forensicDetails) { this.forensicDetails = forensicDetails; }
    public String getSubmittedBy() { return submittedBy; }
    public void setSubmittedBy(String submittedBy) { this.submittedBy = submittedBy; }
    public String getCreatedAt() { return createdAt; }
    public void setCreatedAt(String createdAt) { this.createdAt = createdAt; }
}
