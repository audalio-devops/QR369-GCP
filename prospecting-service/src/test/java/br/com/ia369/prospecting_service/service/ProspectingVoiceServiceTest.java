package br.com.ia369.prospecting_service.service;

import br.com.ia369.prospecting_service.client.TelnyxVoicebotClient;
import br.com.ia369.prospecting_service.client.ZApiClient;
import br.com.ia369.prospecting_service.model.ProspectingAudit;
import br.com.ia369.prospecting_service.model.ProspectingDataSource;
import br.com.ia369.prospecting_service.model.ProspectingProcessed;
import br.com.ia369.prospecting_service.repository.ProspectingAuditRepository;
import br.com.ia369.prospecting_service.repository.ProspectingDataSourceRepository;
import br.com.ia369.prospecting_service.repository.ProspectingProcessedRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProspectingVoiceServiceTest {

    // 08/12/2026 é terça-feira; 12/12/2026 é sábado
    private static final LocalDateTime TERCA_10H00 = LocalDateTime.of(2026, 12, 8, 10, 0, 0);

    private ProspectingDataSourceRepository dataSourceRepository;
    private ProspectingProcessedRepository processedRepository;
    private ProspectingAuditRepository auditRepository;
    private ZApiClient zApiClient;
    private TelnyxVoicebotClient voicebot;
    private RelogioFalso service;

    /** Serviço com relógio controlado: dormir() apenas avança o relógio. */
    static class RelogioFalso extends ProspectingVoiceService {
        LocalDateTime agora = TERCA_10H00;

        RelogioFalso(ProspectingDataSourceRepository ds, ProspectingProcessedRepository pr, ProspectingAuditRepository au,
                     PhoneValidationService pv, ZApiClient z, TelnyxVoicebotClient v) {
            super(ds, pr, au, pv, z, v);
        }

        @Override
        protected LocalDateTime agora() {
            return agora;
        }

        @Override
        protected void dormir(long millis) {
            agora = agora.plus(Duration.ofMillis(millis));
        }
    }

    @BeforeEach
    void setUp() {
        dataSourceRepository = mock(ProspectingDataSourceRepository.class);
        processedRepository = mock(ProspectingProcessedRepository.class);
        auditRepository = mock(ProspectingAuditRepository.class);
        zApiClient = mock(ZApiClient.class);
        voicebot = mock(TelnyxVoicebotClient.class);
        PhoneValidationService phones = new PhoneValidationService(zApiClient, processedRepository);
        service = new RelogioFalso(dataSourceRepository, processedRepository, auditRepository, phones, zApiClient, voicebot);
        service.setSegmento("TELFIXO");

        when(zApiClient.isConnected()).thenReturn(true);
        when(zApiClient.phoneExists(anyString())).thenReturn(false);
        when(voicebot.startCall(anyString(), anyString(), any())).thenReturn("call-1");
        when(auditRepository.countBySegmentoAndStatusAndDataEventoBetween(anyString(), anyString(), any(), any()))
                .thenReturn(0L);
    }

    private ProspectingDataSource lead(String tel1, String tel2) {
        ProspectingDataSource l = new ProspectingDataSource();
        l.setId(1L);
        l.setRazaoSocial("Empresa Teste");
        l.setSegmento("TELFIXO");
        l.setTelefone1(tel1);
        l.setTelefone2(tel2);
        return l;
    }

    private void callStatus(String callId, String status) {
        when(voicebot.getCall(callId)).thenReturn(new TelnyxVoicebotClient.CallInfo(callId, status, null, null, null));
    }

    @Test
    @DisplayName("telefone1 com WhatsApp: não liga, muda o segmento para COMEX e segue para o próximo lead")
    void whatsappMudaSegmentoParaComex() {
        when(zApiClient.phoneExists("551133334444")).thenReturn(true);
        ProspectingDataSource l = lead("(11) 3333-4444", "1144445555");

        ProspectingVoiceService.ResultadoLead r = service.processarLead(l);

        assertThat(r).isEqualTo(ProspectingVoiceService.ResultadoLead.CONTINUAR);
        assertThat(l.getSegmento()).isEqualTo("COMEX");
        assertThat(l.getStatus()).isNull();
        verify(voicebot, never()).startCall(anyString(), anyString(), any());
        verify(dataSourceRepository).save(l);
    }

    @Test
    @DisplayName("telefone1 não atendido: liga para o telefone2 e, atendido, encerra o lead como processado")
    void naoAtendidoTentaTelefone2() {
        when(voicebot.startCall(eq("+551133334444"), anyString(), any())).thenReturn("call-1");
        when(voicebot.startCall(eq("+551144445555"), anyString(), any())).thenReturn("call-2");
        callStatus("call-1", "NO_ANSWER");
        callStatus("call-2", "IN_PROGRESS");
        ProspectingDataSource l = lead("1133334444", "1144445555");

        service.processarLead(l);

        assertThat(l.getStatus()).isEqualTo("551144445555");
        assertThat(l.getSegmento()).isEqualTo("TELFIXO");
        ArgumentCaptor<ProspectingProcessed> cap = ArgumentCaptor.forClass(ProspectingProcessed.class);
        verify(processedRepository).save(cap.capture());
        assertThat(cap.getValue().getTelefoneValido()).isEqualTo("551144445555");
        assertThat(cap.getValue().getSegmento()).isEqualTo("TELFIXO");
        verify(voicebot, times(2)).startCall(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("número inválido na Telnyx (FAILED) também leva ao telefone2; nenhum atendido => sem contato, sem nova tentativa")
    void ninguemAtende() {
        when(voicebot.startCall(eq("+551133334444"), anyString(), any())).thenReturn("call-1");
        when(voicebot.startCall(eq("+551144445555"), anyString(), any())).thenReturn("call-2");
        callStatus("call-1", "FAILED");
        callStatus("call-2", "BUSY");
        ProspectingDataSource l = lead("1133334444", "1144445555");

        service.processarLead(l);

        assertThat(l.getStatus()).isEqualTo("Sem contato por telefone");
        verify(processedRepository, never()).save(any());
    }

    @Test
    @DisplayName("COMPLETED com motivo de não atendimento não conta como atendida e leva ao telefone2")
    void completedSemAtendimentoTentaTelefone2() {
        when(voicebot.startCall(eq("+551133334444"), anyString(), any())).thenReturn("call-1");
        when(voicebot.startCall(eq("+551144445555"), anyString(), any())).thenReturn("call-2");
        when(voicebot.getCall("call-1"))
                .thenReturn(new TelnyxVoicebotClient.CallInfo("call-1", "COMPLETED", "not_found", null, null));
        when(voicebot.getCall("call-2"))
                .thenReturn(new TelnyxVoicebotClient.CallInfo("call-2", "COMPLETED", "normal_clearing", null, null));
        ProspectingDataSource l = lead("1133334444", "1144445555");

        service.processarLead(l);

        assertThat(l.getStatus()).isEqualTo("551144445555");
        verify(voicebot).startCall(eq("+551144445555"), anyString(), any());
    }

    @Test
    @DisplayName("celular (não fixo) é ignorado; sem nenhum fixo => 'Nenhum telefone válido' e nenhuma consulta/ligação")
    void somenteCelular() {
        ProspectingDataSource l = lead("11999998888", null);

        service.processarLead(l);

        assertThat(l.getStatus()).isEqualTo("Nenhum telefone válido");
        verify(zApiClient, never()).phoneExists(anyString());
        verify(voicebot, never()).startCall(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("número já contactado não recebe ligação")
    void jaContactado() {
        when(processedRepository.existsByTelefoneValido("551133334444")).thenReturn(true);
        ProspectingDataSource l = lead("1133334444", null);

        service.processarLead(l);

        assertThat(l.getStatus()).isEqualTo("Número já contactado");
        verify(voicebot, never()).startCall(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("lead 'Telefone2 pendente' retoma pelo telefone2, sem rediscar o telefone1")
    void retomaNoTelefone2() {
        callStatus("call-1", "IN_PROGRESS");
        ProspectingDataSource l = lead("1133334444", "1144445555");
        l.setStatus("Telefone2 pendente");

        service.processarLead(l);

        verify(voicebot, never()).startCall(eq("+551133334444"), anyString(), any());
        verify(voicebot).startCall(eq("+551144445555"), anyString(), any());
    }

    @Test
    @DisplayName("janelas: 10–11h e 15–16h de seg a sex; fora delas e fim de semana não")
    void janelas() {
        assertThat(service.janelaAtual(LocalDateTime.of(2026, 12, 8, 10, 0))).isNotNull();
        assertThat(service.janelaAtual(LocalDateTime.of(2026, 12, 8, 10, 59))).isNotNull();
        assertThat(service.janelaAtual(LocalDateTime.of(2026, 12, 8, 11, 0))).isNull();
        assertThat(service.janelaAtual(LocalDateTime.of(2026, 12, 8, 12, 30))).isNull();
        assertThat(service.janelaAtual(LocalDateTime.of(2026, 12, 8, 15, 30))).isNotNull();
        assertThat(service.janelaAtual(LocalDateTime.of(2026, 12, 8, 16, 0))).isNull();
        assertThat(service.janelaAtual(LocalDateTime.of(2026, 12, 12, 10, 30))).isNull(); // sábado
    }

    @Test
    @DisplayName("teto: com 6 ligações já feitas na janela, não disca mais")
    void tetoPorJanela() {
        when(auditRepository.countBySegmentoAndStatusAndDataEventoBetween(eq("TELFIXO"), eq("Ligando"), any(), any()))
                .thenReturn(6L);

        assertThat(service.aguardarProximaChamada()).isFalse();
    }

    @Test
    @DisplayName("fora da janela não disca")
    void foraDaJanela() {
        service.agora = LocalDateTime.of(2026, 12, 8, 12, 0);

        assertThat(service.aguardarProximaChamada()).isFalse();
    }

    @Test
    @DisplayName("intervalo: espera 10 min desde a última ligação antes de discar")
    void respeitaIntervalo() {
        ProspectingAudit ultima = new ProspectingAudit();
        ultima.setDataEvento(TERCA_10H00);
        when(auditRepository.findTopBySegmentoAndStatusOrderByDataEventoDesc("TELFIXO", "Ligando"))
                .thenReturn(Optional.of(ultima));
        service.agora = TERCA_10H00.plusMinutes(2);

        assertThat(service.aguardarProximaChamada()).isTrue();
        assertThat(service.agora).isAfterOrEqualTo(TERCA_10H00.plusMinutes(10));
    }

    @Test
    @DisplayName("se a próxima ligação cairia depois do fim da janela, encerra")
    void proximaForaDaJanela() {
        ProspectingAudit ultima = new ProspectingAudit();
        ultima.setDataEvento(LocalDateTime.of(2026, 12, 8, 10, 52));
        when(auditRepository.findTopBySegmentoAndStatusOrderByDataEventoDesc("TELFIXO", "Ligando"))
                .thenReturn(Optional.of(ultima));
        service.agora = LocalDateTime.of(2026, 12, 8, 10, 53);

        assertThat(service.aguardarProximaChamada()).isFalse();
    }

    @Test
    @DisplayName("telefone fixo: 12 dígitos (55+DDD+8 iniciando 2-5); celular e DDD inválido não")
    void validacaoFixo() {
        PhoneValidationService p = new PhoneValidationService(zApiClient, processedRepository);
        assertThat(p.isTelefoneFixoBrasil("551133334444")).isTrue();
        assertThat(p.isTelefoneFixoBrasil("5511999998888")).isFalse();
        assertThat(p.isTelefoneFixoBrasil("550033334444")).isFalse();
        assertThat(p.isTelefoneFixoBrasil("551163334444")).isFalse();
    }
}
