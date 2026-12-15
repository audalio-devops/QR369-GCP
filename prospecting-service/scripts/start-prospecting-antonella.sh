#!/bin/bash
# =============================================================================
# start-prospecting-antonella.sh
# Dispara o endpoint de prospecção de Telefone Fixo (Antonella).
# Porta: 8088 (prospecting-service-antonella)
# =============================================================================

SERVICE_URL="http://localhost:8088/prospecting-account"
LOG_FILE="/var/log/prospecting/antonella_start.log"

mkdir -p /var/log/prospecting

echo "$(date '+%Y-%m-%d %H:%M:%S') - Iniciando prospecção de Telefone Fixo (Antonella)..." >> "$LOG_FILE"

RESPONSE=$(curl -s -o /tmp/prospecting_antonella_response.txt -w "%{http_code}" \
    -X POST "$SERVICE_URL" \
    -H "Content-Type: application/json")

BODY=$(cat /tmp/prospecting_antonella_response.txt)
echo "$(date '+%Y-%m-%d %H:%M:%S') - HTTP $RESPONSE: $BODY" >> "$LOG_FILE"

if [ "$RESPONSE" = "202" ]; then
    echo "$(date '+%Y-%m-%d %H:%M:%S') - Prospecção da Antonella iniciada com sucesso." >> "$LOG_FILE"
elif [ "$RESPONSE" = "409" ]; then
    echo "$(date '+%Y-%m-%d %H:%M:%S') - Prospecção da Antonella já estava em andamento." >> "$LOG_FILE"
else
    echo "$(date '+%Y-%m-%d %H:%M:%S') - ERRO ao iniciar prospecção da Antonella (HTTP $RESPONSE)." >> "$LOG_FILE"
fi
