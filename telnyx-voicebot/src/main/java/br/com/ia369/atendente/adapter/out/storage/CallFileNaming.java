package br.com.ia369.atendente.adapter.out.storage;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * Nomeação compartilhada pelos adaptadores de storage: pasta por número de destino
 * e prefixo de arquivo pela data/hora de início da chamada (fuso de Brasília, pois
 * é o horário local relevante para quem consulta os arquivos).
 */
final class CallFileNaming {

    static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmm");

    private CallFileNaming() {
    }

    static String folderFor(String phoneNumber) {
        String digits = phoneNumber != null ? phoneNumber.replaceAll("\\D", "") : "";
        return digits.isBlank() ? "desconhecido" : digits;
    }

    static String timestampFor(Instant instant) {
        Instant base = instant != null ? instant : Instant.now();
        return TIMESTAMP_FORMAT.format(base.atZone(ZONE));
    }

    /**
     * Prefixo de arquivo único por chamada: minuto de início + 8 primeiros caracteres do
     * call_id. Sem o call_id, duas chamadas para o mesmo número no mesmo minuto
     * sobrescreveriam os arquivos uma da outra.
     */
    static String filePrefix(Instant instant, UUID callId) {
        String shortId = callId != null
                ? callId.toString().replace("-", "").substring(0, 8)
                : "00000000";
        return timestampFor(instant) + "_" + shortId;
    }
}
