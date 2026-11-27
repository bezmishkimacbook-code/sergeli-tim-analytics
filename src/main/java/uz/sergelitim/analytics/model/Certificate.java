package uz.sergelitim.analytics.model;

public class Certificate {
    private Long id;
    private Long studentId;
    private String studentName;
    private String classCode;
    private String category;   // IELTS, CEFR, SAT, IT, OLIMPIADA, FAN, BOSHQA
    private String title;      // e.g. IELTS Academic 7.5
    private String score;      // e.g. 7.5, 1450, 1-o'rin, C1, B2
    private String issuer;     // e.g. British Council, Cambridge, IT Park
    private String issueDate;  // e.g. 2026-04-12
    private String fileUrl;    // Photo/PDF path or Telegram photo ID
    private boolean verified;  // true/false
    private String submittedBy;// Starasta username/phone or Admin
    private String createdAt;

    public Certificate() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getStudentId() { return studentId; }
    public void setStudentId(Long studentId) { this.studentId = studentId; }
    public String getStudentName() { return studentName; }
    public void setStudentName(String studentName) { this.studentName = studentName; }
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
    public String getSubmittedBy() { return submittedBy; }
    public void setSubmittedBy(String submittedBy) { this.submittedBy = submittedBy; }
    public String getCreatedAt() { return createdAt; }
    public void setCreatedAt(String createdAt) { this.createdAt = createdAt; }
}
