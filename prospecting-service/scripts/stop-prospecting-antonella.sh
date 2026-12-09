#!/bin/bash
# =============================================================================
# stop-prospecting-antonella.sh
# Sinaliza a parada da prospecção de Telefone Fixo (Antonella).
# Porta: 8088 (prospecting-service-antonella)
# =============================================================================

SERVICE_URL="http://localhost:8088/prospecting-account"
LOG_FILE="/var/log/prospecting/antonella_stop.log"

mkdir -p /var/log/prospecting

echo "$(date '+%Y-%m-%d %H:%M:%S') - Enviando sinal de parada da prospecção da Antonella..." >> "$LOG_FILE"

RESPONSE=$(curl -s -o /tmp/prospecting_antonella_stop_response.txt -w "%{http_code}" \
    -X DELETE "$SERVICE_URL")

BODY=$(cat /tmp/prospecting_antonella_stop_response.txt)
echo "$(date '+%Y-%m-%d %H:%M:%S') - HTTP $RESPONSE: $BODY" >> "$LOG_FILE"
