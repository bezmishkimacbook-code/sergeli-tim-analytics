package uz.sergelitim.analytics.model;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;

public class EventParticipant {
    private Long id;
    private Long eventId;
    private Long studentId;
    @JsonAlias("fullName")
    private String studentName;
    private String classCode;
    private String attendance;   // QATNASHDI, KELMADI, SABABLI
    private String roleOrResult; // 1-o'rin, Spiker, Ishtirokchi, Tashkilotchi, etc.
    @JsonProperty("isMinister")
    @JsonAlias("minister")
    private Boolean isMinister;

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
    @JsonProperty("isMinister")
    public boolean isMinister() { return Boolean.TRUE.equals(isMinister); }
    public Boolean getIsMinisterRaw() { return isMinister; }
    @JsonProperty("isMinister")
    @JsonAlias("minister")
    public void setMinister(Boolean minister) { this.isMinister = minister; }
}
