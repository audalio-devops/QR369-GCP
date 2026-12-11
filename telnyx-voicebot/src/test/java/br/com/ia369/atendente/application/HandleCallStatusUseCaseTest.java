package br.com.ia369.atendente.application;

import br.com.ia369.atendente.domain.model.CallStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HandleCallStatusUseCaseTest {

    @Test
    void unspecifiedNuncaAtendidaECurtaEhNaoAtendida() {
        assertThat(HandleCallStatusUseCase.isUnansweredUnspecified(CallStatus.Queued.INSTANCE, "unspecified", 0)).isTrue();
        assertThat(HandleCallStatusUseCase.isUnansweredUnspecified(CallStatus.Ringing.INSTANCE, "unspecified", 8)).isTrue();
        assertThat(HandleCallStatusUseCase.isUnansweredUnspecified(CallStatus.Queued.INSTANCE, null, null)).isTrue();
    }

    @Test
    void mantemComportamentoQuandoAtendidaLongaOuComCausaConhecida() {
        // houve evento de atendimento: segue esperando gravação/transcrição
        assertThat(HandleCallStatusUseCase.isUnansweredUnspecified(CallStatus.InProgress.INSTANCE, "unspecified", 5)).isFalse();
        // duração acima do limite
        assertThat(HandleCallStatusUseCase.isUnansweredUnspecified(CallStatus.Queued.INSTANCE, "unspecified", 16)).isFalse();
        // causa conhecida segue o mapeamento normal
        assertThat(HandleCallStatusUseCase.isUnansweredUnspecified(CallStatus.Queued.INSTANCE, "normal_clearing", 5)).isFalse();
    }
}
