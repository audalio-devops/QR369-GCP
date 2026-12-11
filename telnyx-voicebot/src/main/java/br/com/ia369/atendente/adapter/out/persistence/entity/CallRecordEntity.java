package br.com.ia369.atendente.adapter.out.persistence.entity;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "call_record")
public class CallRecordEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "external_ref")
    private String externalRef;

    @Column(name = "call_sid", unique = true)
    private String callSid;

    @Column(name = "call_control_id")
    private String callControlId;

    @Column(name = "call_session_id")
    private String callSessionId;

    @Column(name = "conversation_id")
    private String conversationId;

    @Column(name = "assistant_id", nullable = false)
    private String assistantId;

    @Column(name = "from_number", nullable = false)
    private String fromNumber;

    @Column(name = "to_number", nullable = false)
    private String toNumber;

    @Column(name = "status", nullable = false)
    private String status;

    @Column(name = "telnyx_status")
    private String telnyxStatus;

    @Column(name = "answered_by")
    private String answeredBy;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "duration_sec")
    private Integer durationSec;

    @Column(name = "cost_total", precision = 18, scale = 6)
    private BigDecimal costTotal;

    @Column(name = "cost_currency")
    private String costCurrency;

    @Column(name = "cost_telephony", precision = 18, scale = 6)
    private BigDecimal costTelephony;

    @Column(name = "cost_ai", precision = 18, scale = 6)
    private BigDecimal costAi;

    @Column(name = "cost_status")
    private String costStatus;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "cost_breakdown", columnDefinition = "jsonb")
    private Map<String, Object> costBreakdown;

    @Column(name = "recording_key")
    private String recordingKey;

    @Column(name = "recording_duration_sec")
    private Integer recordingDurationSec;

    @Column(name = "recording_channels")
    private String recordingChannels;

    @Column(name = "recording_source_sid")
    private String recordingSourceSid;

    @Column(name = "callback_url")
    private String callbackUrl;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "dynamic_variables", columnDefinition = "jsonb")
    private Map<String, String> dynamicVariables;

    @Column(name = "collection_attempts", nullable = false)
    private int collectionAttempts;

    @Column(name = "next_collection_at")
    private Instant nextCollectionAt;

    @Column(name = "last_error")
    private String lastError;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "lead_status")
    private String leadStatus;

    @Column(name = "lead_classification_reason")
    private String leadClassificationReason;

    @Column(name = "best_contact_window")
    private String bestContactWindow;

    @OneToMany(mappedBy = "call", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("seq ASC")
    private List<TranscriptLineEntity> transcriptLines = new ArrayList<>();

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getExternalRef() { return externalRef; }
    public void setExternalRef(String externalRef) { this.externalRef = externalRef; }
    public String getCallSid() { return callSid; }
    public void setCallSid(String callSid) { this.callSid = callSid; }
    public String getCallControlId() { return callControlId; }
    public void setCallControlId(String callControlId) { this.callControlId = callControlId; }
    public String getCallSessionId() { return callSessionId; }
    public void setCallSessionId(String callSessionId) { this.callSessionId = callSessionId; }
    public String getConversationId() { return conversationId; }
    public void setConversationId(String conversationId) { this.conversationId = conversationId; }
    public String getAssistantId() { return assistantId; }
    public void setAssistantId(String assistantId) { this.assistantId = assistantId; }
    public String getFromNumber() { return fromNumber; }
    public void setFromNumber(String fromNumber) { this.fromNumber = fromNumber; }
    public String getToNumber() { return toNumber; }
    public void setToNumber(String toNumber) { this.toNumber = toNumber; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getTelnyxStatus() { return telnyxStatus; }
    public void setTelnyxStatus(String telnyxStatus) { this.telnyxStatus = telnyxStatus; }
    public String getAnsweredBy() { return answeredBy; }
    public void setAnsweredBy(String answeredBy) { this.answeredBy = answeredBy; }
    public Instant getStartedAt() { return startedAt; }
    public void setStartedAt(Instant startedAt) { this.startedAt = startedAt; }
    public Instant getEndedAt() { return endedAt; }
    public void setEndedAt(Instant endedAt) { this.endedAt = endedAt; }
    public Integer getDurationSec() { return durationSec; }
    public void setDurationSec(Integer durationSec) { this.durationSec = durationSec; }
    public BigDecimal getCostTotal() { return costTotal; }
    public void setCostTotal(BigDecimal costTotal) { this.costTotal = costTotal; }
    public String getCostCurrency() { return costCurrency; }
    public void setCostCurrency(String costCurrency) { this.costCurrency = costCurrency; }
    public BigDecimal getCostTelephony() { return costTelephony; }
    public void setCostTelephony(BigDecimal costTelephony) { this.costTelephony = costTelephony; }
    public BigDecimal getCostAi() { return costAi; }
    public void setCostAi(BigDecimal costAi) { this.costAi = costAi; }
    public String getCostStatus() { return costStatus; }
    public void setCostStatus(String costStatus) { this.costStatus = costStatus; }
    public Map<String, Object> getCostBreakdown() { return costBreakdown; }
    public void setCostBreakdown(Map<String, Object> costBreakdown) { this.costBreakdown = costBreakdown; }
    public String getRecordingKey() { return recordingKey; }
    public void setRecordingKey(String recordingKey) { this.recordingKey = recordingKey; }
    public Integer getRecordingDurationSec() { return recordingDurationSec; }
    public void setRecordingDurationSec(Integer recordingDurationSec) { this.recordingDurationSec = recordingDurationSec; }
    public String getRecordingChannels() { return recordingChannels; }
    public void setRecordingChannels(String recordingChannels) { this.recordingChannels = recordingChannels; }
    public String getRecordingSourceSid() { return recordingSourceSid; }
    public void setRecordingSourceSid(String recordingSourceSid) { this.recordingSourceSid = recordingSourceSid; }
    public String getCallbackUrl() { return callbackUrl; }
    public void setCallbackUrl(String callbackUrl) { this.callbackUrl = callbackUrl; }
    public Map<String, String> getDynamicVariables() { return dynamicVariables; }
    public void setDynamicVariables(Map<String, String> dynamicVariables) { this.dynamicVariables = dynamicVariables; }
    public int getCollectionAttempts() { return collectionAttempts; }
    public void setCollectionAttempts(int collectionAttempts) { this.collectionAttempts = collectionAttempts; }
    public Instant getNextCollectionAt() { return nextCollectionAt; }
    public void setNextCollectionAt(Instant nextCollectionAt) { this.nextCollectionAt = nextCollectionAt; }
    public String getLastError() { return lastError; }
    public void setLastError(String lastError) { this.lastError = lastError; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
    public List<TranscriptLineEntity> getTranscriptLines() { return transcriptLines; }
    public void setTranscriptLines(List<TranscriptLineEntity> transcriptLines) { this.transcriptLines = transcriptLines; }
    public String getLeadStatus() { return leadStatus; }
    public void setLeadStatus(String leadStatus) { this.leadStatus = leadStatus; }
    public String getLeadClassificationReason() { return leadClassificationReason; }
    public void setLeadClassificationReason(String leadClassificationReason) { this.leadClassificationReason = leadClassificationReason; }
    public String getBestContactWindow() { return bestContactWindow; }
    public void setBestContactWindow(String bestContactWindow) { this.bestContactWindow = bestContactWindow; }
}

