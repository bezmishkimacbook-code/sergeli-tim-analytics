package uz.sergelitim.analytics.model;

public class SchoolClass {
    private Long id;
    private String code;         // e.g. 9-02-A
    private String legacyCode;   // e.g. 9-B
    private int grade;           // 5..11
    private String streamType;   // ANIQ, TABIY
    private String starastaContact; // Phone or @username
    private int studentCount;

    public SchoolClass() {}

    public SchoolClass(Long id, String code, String legacyCode, int grade, String streamType, String starastaContact) {
        this.id = id;
        this.code = code;
        this.legacyCode = legacyCode;
        this.grade = grade;
        this.streamType = streamType;
        this.starastaContact = starastaContact;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getLegacyCode() { return legacyCode; }
    public void setLegacyCode(String legacyCode) { this.legacyCode = legacyCode; }
    public int getGrade() { return grade; }
    public void setGrade(int grade) { this.grade = grade; }
    public String getStreamType() { return streamType; }
    public void setStreamType(String streamType) { this.streamType = streamType; }
    public String getStarastaContact() { return starastaContact; }
    public void setStarastaContact(String starastaContact) { this.starastaContact = starastaContact; }
    public int getStudentCount() { return studentCount; }
    public void setStudentCount(int studentCount) { this.studentCount = studentCount; }
}
