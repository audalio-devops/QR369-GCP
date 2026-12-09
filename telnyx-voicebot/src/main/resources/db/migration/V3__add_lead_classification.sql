ALTER TABLE call_record
    ADD COLUMN IF NOT EXISTS lead_status                VARCHAR(20),
    ADD COLUMN IF NOT EXISTS lead_classification_reason  TEXT,
    ADD COLUMN IF NOT EXISTS best_contact_window         VARCHAR(255);

CREATE INDEX IF NOT EXISTS idx_call_record_lead_status ON call_record (lead_status);
