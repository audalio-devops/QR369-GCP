package br.com.ia369.atendente.adapter.out.storage;

import br.com.ia369.atendente.domain.model.CallRecord;
import br.com.ia369.atendente.domain.model.TranscriptLine;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Gera o conteúdo em texto puro dos arquivos "_transcricao.txt" e "_informacoes.txt"
 * do pacote final da chamada — usado por todos os backends de storage (local, Google Drive).
 */
final class CallPackageTextFormatter {

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy").withZone(CallFileNaming.ZONE);
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(CallFileNaming.ZONE);

    private CallPackageTextFormatter() {
    }

    static String buildTranscript(CallRecord call) {
        List<TranscriptLine> lines = call.transcript() != null ? call.transcript() : List.of();
        if (lines.isEmpty()) {
            return "(sem transcrição disponível)\n";
        }
        return lines.stream()
                .map(l -> String.format("[%s] %s: %s",
                        l.spokenAt() != null ? TIME_FORMAT.format(l.spokenAt()) : "-",
                        l.role(),
                        l.text()))
                .collect(Collectors.joining("\n")) + "\n";
    }

    static String buildInfo(CallRecord call, Instant reference) {
        StringBuilder sb = new StringBuilder();
        sb.append("call_id: ").append(call.id()).append('\n');
        sb.append("call_sid: ").append(call.callSid()).append('\n');
        sb.append("external_ref: ").append(call.externalRef()).append('\n');
        sb.append("de: ").append(call.fromNumber()).append('\n');
        sb.append("para: ").append(call.toNumber()).append('\n');
        sb.append("data: ").append(reference != null ? DATE_FORMAT.format(reference) : "-").append('\n');
        sb.append("hora: ").append(reference != null ? TIME_FORMAT.format(reference) : "-").append('\n');
        sb.append("duracao_segundos: ").append(call.durationSec() != null ? call.durationSec() : "-").append('\n');
        sb.append("status: ").append(call.status().code()).append('\n');
        sb.append("status_telnyx: ").append(call.telnyxStatus()).append('\n');
        sb.append("atendido_por: ").append(call.answeredBy() != null ? call.answeredBy() : "-").append('\n');
        if (call.cost() != null) {
            sb.append("custo_total: ").append(call.cost().total()).append(' ').append(call.cost().currency()).append('\n');
            sb.append("custo_telefonia: ").append(call.cost().telephony()).append('\n');
            sb.append("custo_ia: ").append(call.cost().ai()).append('\n');
            sb.append("custo_status: ").append(call.cost().status()).append('\n');
        }
        if (call.leadStatus() != null) {
            sb.append("lead_status: ").append(call.leadStatus()).append('\n');
            sb.append("lead_motivo: ").append(call.leadClassificationReason()).append('\n');
            sb.append("melhor_contato: ").append(call.bestContactWindow()).append('\n');
        }
        if (call.lastError() != null && !call.lastError().isBlank()) {
            sb.append("observacao: ").append(call.lastError()).append('\n');
        }
        return sb.toString();
    }
}
