package uz.sergelitim.analytics.model;

public class ZakovatTeam {
    private Long id;
    private String teamName;
    private String classCode;
    private String captainName;
    private double score;
    private int roundsPlayed;
    private int rankPosition;

    public ZakovatTeam() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getTeamName() { return teamName; }
    public void setTeamName(String teamName) { this.teamName = teamName; }
    public String getClassCode() { return classCode; }
    public void setClassCode(String classCode) { this.classCode = classCode; }
    public String getCaptainName() { return captainName; }
    public void setCaptainName(String captainName) { this.captainName = captainName; }
    public double getScore() { return score; }
    public void setScore(double score) { this.score = score; }
    public int getRoundsPlayed() { return roundsPlayed; }
    public void setRoundsPlayed(int roundsPlayed) { this.roundsPlayed = roundsPlayed; }
    public int getRankPosition() { return rankPosition; }
    public void setRankPosition(int rankPosition) { this.rankPosition = rankPosition; }
}
