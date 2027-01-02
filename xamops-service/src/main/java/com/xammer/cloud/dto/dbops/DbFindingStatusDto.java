package com.xammer.cloud.dto.dbops;

/** A finding's shared mark, as the page reads and writes it. Times are ISO-8601 UTC with a Z. */
public class DbFindingStatusDto {
    private String fixId;
    /** done | snoozed | open (open on a write removes the mark) */
    private String status;
    private String at;
    private String until;
    private String by;

    public String getFixId() { return fixId; }
    public void setFixId(String fixId) { this.fixId = fixId; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getAt() { return at; }
    public void setAt(String at) { this.at = at; }
    public String getUntil() { return until; }
    public void setUntil(String until) { this.until = until; }
    public String getBy() { return by; }
    public void setBy(String by) { this.by = by; }
}
