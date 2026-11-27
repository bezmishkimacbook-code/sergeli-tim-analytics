package uz.sergelitim.analytics.model;

public class ReportRequest {
    private String format = "xlsx";      // xlsx, docx, pdf, csv, json
    private String scope = "school";     // school, parallel, class, event, student, catalog
    private String targetId = "";        // e.g. "9", "9-02-A", "1", etc.
    private String reportCode = "";      // REP-01 ... REP-50
    private String reportTitle = "";     // Custom title if selected from catalog

    // Checklist parameters (Mega-detailed options)
    private boolean incStudentList = true;
    private boolean incContacts = true;
    private boolean incCertificates = true;
    private boolean incCertStats = true;
    private boolean incBsb = true;
    private boolean incChsb = true;
    private boolean incSubjectBreakdown = true;
    private boolean incVolunteering = true;
    private boolean incEvents = true;
    private boolean incAttendance = true;
    private boolean incStudentRankings = true;
    private boolean incClassRankings = true;
    private boolean incStarastaInfo = true;
    private boolean incOfficialHeader = true;

    public ReportRequest() {}

    public String getFormat() { return format; }
    public void setFormat(String format) { this.format = format; }
    public String getScope() { return scope; }
    public void setScope(String scope) { this.scope = scope; }
    public String getTargetId() { return targetId; }
    public void setTargetId(String targetId) { this.targetId = targetId; }
    public String getReportCode() { return reportCode; }
    public void setReportCode(String reportCode) { this.reportCode = reportCode; }
    public String getReportTitle() { return reportTitle; }
    public void setReportTitle(String reportTitle) { this.reportTitle = reportTitle; }

    public boolean isIncStudentList() { return incStudentList; }
    public void setIncStudentList(boolean incStudentList) { this.incStudentList = incStudentList; }
    public boolean isIncContacts() { return incContacts; }
    public void setIncContacts(boolean incContacts) { this.incContacts = incContacts; }
    public boolean isIncCertificates() { return incCertificates; }
    public void setIncCertificates(boolean incCertificates) { this.incCertificates = incCertificates; }
    public boolean isIncCertStats() { return incCertStats; }
    public void setIncCertStats(boolean incCertStats) { this.incCertStats = incCertStats; }
    public boolean isIncBsb() { return incBsb; }
    public void setIncBsb(boolean incBsb) { this.incBsb = incBsb; }
    public boolean isIncChsb() { return incChsb; }
    public void setIncChsb(boolean incChsb) { this.incChsb = incChsb; }
    public boolean isIncSubjectBreakdown() { return incSubjectBreakdown; }
    public void setIncSubjectBreakdown(boolean incSubjectBreakdown) { this.incSubjectBreakdown = incSubjectBreakdown; }
    public boolean isIncVolunteering() { return incVolunteering; }
    public void setIncVolunteering(boolean incVolunteering) { this.incVolunteering = incVolunteering; }
    public boolean isIncEvents() { return incEvents; }
    public void setIncEvents(boolean incEvents) { this.incEvents = incEvents; }
    public boolean isIncAttendance() { return incAttendance; }
    public void setIncAttendance(boolean incAttendance) { this.incAttendance = incAttendance; }
    public boolean isIncStudentRankings() { return incStudentRankings; }
    public void setIncStudentRankings(boolean incStudentRankings) { this.incStudentRankings = incStudentRankings; }
    public boolean isIncClassRankings() { return incClassRankings; }
    public void setIncClassRankings(boolean incClassRankings) { this.incClassRankings = incClassRankings; }
    public boolean isIncStarastaInfo() { return incStarastaInfo; }
    public void setIncStarastaInfo(boolean incStarastaInfo) { this.incStarastaInfo = incStarastaInfo; }
    public boolean isIncOfficialHeader() { return incOfficialHeader; }
    public void setIncOfficialHeader(boolean incOfficialHeader) { this.incOfficialHeader = incOfficialHeader; }
}
