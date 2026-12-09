-- `price`/`price_unit` vinham do GET de detalhes de chamada via TeXML (Twilio-compat),
-- removido na migração para a API nativa Call Control. O custo final já vem apenas do
-- Session Analysis (`cost_total`/`cost_telephony`/`cost_ai`/`cost_status`).
ALTER TABLE call_record DROP COLUMN price;
ALTER TABLE call_record DROP COLUMN price_unit;
