package uz.sergelitim.analytics.model;

public class BsbChsb {
    private Long id;
    private Long studentId;
    private String studentName;
    private String classCode;
    private String subject;         // Matematika, Algebra, Geometriya, Fizika, Ingliz tili...
    private int quarter;            // 1, 2, 3, 4
    private double chsbScore;       // Max 40
    private double finalScore;      // Yakuniy ball (Max 100)
    private String recordedDate;

    public BsbChsb() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getStudentId() { return studentId; }
    public void setStudentId(Long studentId) { this.studentId = studentId; }
    public String getStudentName() { return studentName; }
    public void setStudentName(String studentName) { this.studentName = studentName; }
    public String getClassCode() { return classCode; }
    public void setClassCode(String classCode) { this.classCode = classCode; }
    public String getSubject() { return subject; }
    public void setSubject(String subject) { this.subject = subject; }
    public int getQuarter() { return quarter; }
    public void setQuarter(int quarter) { this.quarter = quarter; }
    public double getChsbScore() { return chsbScore; }
    public void setChsbScore(double chsbScore) { this.chsbScore = chsbScore; }
    public double getFinalScore() { return finalScore; }
    public void setFinalScore(double finalScore) { this.finalScore = finalScore; }
    // totalScore alias for backwards compatibility
    public double getTotalScore() { return finalScore; }
    public void setTotalScore(double totalScore) { this.finalScore = totalScore; }
    public String getRecordedDate() { return recordedDate; }
    public void setRecordedDate(String recordedDate) { this.recordedDate = recordedDate; }
}
