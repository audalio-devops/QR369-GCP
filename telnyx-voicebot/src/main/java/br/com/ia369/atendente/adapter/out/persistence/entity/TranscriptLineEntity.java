package br.com.ia369.atendente.adapter.out.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "transcript_line")
public class TranscriptLineEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "call_id", nullable = false)
    private CallRecordEntity call;

    @Column(name = "seq", nullable = false)
    private int seq;

    @Column(name = "role", nullable = false)
    private String role;

    @Column(name = "text", nullable = false)
    private String text;

    @Column(name = "spoken_at")
    private Instant spokenAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "raw", columnDefinition = "jsonb")
    private Map<String, Object> raw;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public CallRecordEntity getCall() { return call; }
    public void setCall(CallRecordEntity call) { this.call = call; }
    public int getSeq() { return seq; }
    public void setSeq(int seq) { this.seq = seq; }
    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }
    public String getText() { return text; }
    public void setText(String text) { this.text = text; }
    public Instant getSpokenAt() { return spokenAt; }
    public void setSpokenAt(Instant spokenAt) { this.spokenAt = spokenAt; }
    public Map<String, Object> getRaw() { return raw; }
    public void setRaw(Map<String, Object> raw) { this.raw = raw; }
}

