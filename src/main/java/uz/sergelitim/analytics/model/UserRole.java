package uz.sergelitim.analytics.model;

public class UserRole {
    private Long id;
    private String name;
    private String displayName;
    private String description;
    private String classScope; // "ALL" or "CLASS_ONLY"

    // Permissions
    private boolean permStudentsView;
    private boolean permStudentsEdit;
    private boolean permGradesView;
    private boolean permGradesEdit;
    private boolean permCertsView;
    private boolean permCertsEdit;
    private boolean permEventsView;
    private boolean permEventsEdit;
    private boolean permReportsDownload;
    private boolean permRolesManage;

    public UserRole() {}

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getClassScope() {
        return classScope;
    }

    public void setClassScope(String classScope) {
        this.classScope = classScope;
    }

    public boolean isPermStudentsView() {
        return permStudentsView;
    }

    public void setPermStudentsView(boolean permStudentsView) {
        this.permStudentsView = permStudentsView;
    }

    public boolean isPermStudentsEdit() {
        return permStudentsEdit;
    }

    public void setPermStudentsEdit(boolean permStudentsEdit) {
        this.permStudentsEdit = permStudentsEdit;
    }

    public boolean isPermGradesView() {
        return permGradesView;
    }

    public void setPermGradesView(boolean permGradesView) {
        this.permGradesView = permGradesView;
    }

    public boolean isPermGradesEdit() {
        return permGradesEdit;
    }

    public void setPermGradesEdit(boolean permGradesEdit) {
        this.permGradesEdit = permGradesEdit;
    }

    public boolean isPermCertsView() {
        return permCertsView;
    }

    public void setPermCertsView(boolean permCertsView) {
        this.permCertsView = permCertsView;
    }

    public boolean isPermCertsEdit() {
        return permCertsEdit;
    }

    public void setPermCertsEdit(boolean permCertsEdit) {
        this.permCertsEdit = permCertsEdit;
    }

    public boolean isPermEventsView() {
        return permEventsView;
    }

    public void setPermEventsView(boolean permEventsView) {
        this.permEventsView = permEventsView;
    }

    public boolean isPermEventsEdit() {
        return permEventsEdit;
    }

    public void setPermEventsEdit(boolean permEventsEdit) {
        this.permEventsEdit = permEventsEdit;
    }

    public boolean isPermReportsDownload() {
        return permReportsDownload;
    }

    public void setPermReportsDownload(boolean permReportsDownload) {
        this.permReportsDownload = permReportsDownload;
    }

    public boolean isPermRolesManage() {
        return permRolesManage;
    }

    public void setPermRolesManage(boolean permRolesManage) {
        this.permRolesManage = permRolesManage;
    }
}
