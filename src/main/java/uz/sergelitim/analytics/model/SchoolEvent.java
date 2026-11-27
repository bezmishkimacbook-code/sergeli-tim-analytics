package uz.sergelitim.analytics.model;

public class SchoolEvent {
    private Long id;
    private String title;
    private String category;   // ZAKOVAT, SPORT, DEBAT, HAKATON, MADANIY, BOSHQA
    private String eventDate;
    private String location;
    private String description;
    private String status;     // REJALASHTIRILGAN, OTKAZILGAN, BEKOR_QILINGAN
    private int participantCount;

    public SchoolEvent() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public String getEventDate() { return eventDate; }
    public void setEventDate(String eventDate) { this.eventDate = eventDate; }
    public String getLocation() { return location; }
    public void setLocation(String location) { this.location = location; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public int getParticipantCount() { return participantCount; }
    public void setParticipantCount(int participantCount) { this.participantCount = participantCount; }
}
