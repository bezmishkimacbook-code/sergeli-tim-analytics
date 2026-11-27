package uz.sergelitim.analytics.model;

public class EventParticipant {
    private Long id;
    private Long eventId;
    private Long studentId;
    private String studentName;
    private String classCode;
    private String attendance;   // QATNASHDI, KELMADI, SABABLI
    private String roleOrResult; // 1-o'rin, Spiker, Ishtirokchi, Tashkilotchi, etc.
    private boolean isMinister;

    public EventParticipant() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getEventId() { return eventId; }
    public void setEventId(Long eventId) { this.eventId = eventId; }
    public Long getStudentId() { return studentId; }
    public void setStudentId(Long studentId) { this.studentId = studentId; }
    public String getStudentName() { return studentName; }
    public void setStudentName(String studentName) { this.studentName = studentName; }
    public String getClassCode() { return classCode; }
    public void setClassCode(String classCode) { this.classCode = classCode; }
    public String getAttendance() { return attendance; }
    public void setAttendance(String attendance) { this.attendance = attendance; }
    public String getRoleOrResult() { return roleOrResult; }
    public void setRoleOrResult(String roleOrResult) { this.roleOrResult = roleOrResult; }
    public boolean isMinister() { return isMinister; }
    public void setMinister(boolean minister) { isMinister = minister; }
}
