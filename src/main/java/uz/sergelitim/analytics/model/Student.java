package uz.sergelitim.analytics.model;

public class Student {
    private Long id;
    private Long classId;
    private String classCode;
    private String legacyCode;
    private String fullName;
    private String gender;
    private String birthDate;
    private String phone;
    private String telegramUsername;
    private String photoUrl;
    private String notes;
    private int certCount;
    private double avgChsb;         // Max 40
    private double avgFinal;        // Yakuniy ball (Max 100)
    private int volunteerHours;
    private int eventsCount;

    public Student() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getClassId() { return classId; }
    public void setClassId(Long classId) { this.classId = classId; }
    public String getClassCode() { return classCode; }
    public void setClassCode(String classCode) { this.classCode = classCode; }
    public String getLegacyCode() { return legacyCode; }
    public void setLegacyCode(String legacyCode) { this.legacyCode = legacyCode; }
    public String getFullName() { return fullName; }
    public void setFullName(String fullName) { this.fullName = fullName; }
    public String getGender() { return gender; }
    public void setGender(String gender) { this.gender = gender; }
    public String getBirthDate() { return birthDate; }
    public void setBirthDate(String birthDate) { this.birthDate = birthDate; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
    public String getTelegramUsername() { return telegramUsername; }
    public void setTelegramUsername(String telegramUsername) { this.telegramUsername = telegramUsername; }
    public String getPhotoUrl() { return photoUrl; }
    public void setPhotoUrl(String photoUrl) { this.photoUrl = photoUrl; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }
    public int getCertCount() { return certCount; }
    public void setCertCount(int certCount) { this.certCount = certCount; }
    public double getAvgChsb() { return avgChsb; }
    public void setAvgChsb(double avgChsb) { this.avgChsb = avgChsb; }
    public double getAvgFinal() { return avgFinal; }
    public void setAvgFinal(double avgFinal) { this.avgFinal = avgFinal; }
    // Backwards compatibility alias for BSB -> Final
    public double getAvgBsb() { return avgFinal; }
    public void setAvgBsb(double avgBsb) { this.avgFinal = avgBsb; }
    public int getVolunteerHours() { return volunteerHours; }
    public void setVolunteerHours(int volunteerHours) { this.volunteerHours = volunteerHours; }
    public int getEventsCount() { return eventsCount; }
    public void setEventsCount(int eventsCount) { this.eventsCount = eventsCount; }
}
