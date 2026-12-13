package br.com.ia369.atendente.adapter.out.storage;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CallPackageTextFormatterTest {

    @Test
    void explicaMotivoQuandoNaoHouveConversa() {
        assertThat(CallPackageTextFormatter.noTranscriptText("not_found")).isEqualTo("Sem conversa: número não encontrado");
        assertThat(CallPackageTextFormatter.noTranscriptText("timeout")).isEqualTo("Sem conversa: ninguém atendeu");
        assertThat(CallPackageTextFormatter.noTranscriptText("normal_clearing")).isEqualTo("(sem transcrição disponível)");
        assertThat(CallPackageTextFormatter.noTranscriptText(null)).isEqualTo("(sem transcrição disponível)");
    }
}
