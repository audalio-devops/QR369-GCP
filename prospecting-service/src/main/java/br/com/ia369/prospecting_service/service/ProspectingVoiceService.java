package br.com.ia369.prospecting_service.service;

import br.com.ia369.prospecting_service.client.TelnyxVoicebotClient;
import br.com.ia369.prospecting_service.client.ZApiClient;
import br.com.ia369.prospecting_service.exception.VoicebotUnavailableException;
import br.com.ia369.prospecting_service.exception.ZApiDisconnectedException;
import br.com.ia369.prospecting_service.model.ProspectingAudit;
import br.com.ia369.prospecting_service.model.ProspectingDataSource;
import br.com.ia369.prospecting_service.model.ProspectingProcessed;
import br.com.ia369.prospecting_service.repository.ProspectingAuditRepository;
import br.com.ia369.prospecting_service.repository.ProspectingDataSourceRepository;
import br.com.ia369.prospecting_service.repository.ProspectingProcessedRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Prospecção por telefone fixo (Antonella), ativa quando {@code prospecting.channel=VOICE}.
 *
 * <p>Fluxo por lead (segmento contendo TELFIXO):
 * <ol>
 *   <li>Para telefone1 e depois telefone2: só aceita fixo válido do Brasil; ignora números já contactados;</li>
 *   <li>Antes de ligar, consulta o WhatsApp (Z-API). Se o número tem WhatsApp, NÃO liga: troca o segmento
 *       do lead para COMEX (o Luiggi assume) e passa para o próximo lead;</li>
 *   <li>Liga via telnyx-voicebot. Atendida: encerra o lead. Não atendida, ocupada ou inválida: tenta o telefone2;</li>
 *   <li>Sem nova tentativa para quem não atendeu em nenhum dos dois telefones.</li>
 * </ol>
 *
 * <p>Regras de cadência: seg–sex, nas janelas configuradas (padrão 10:00–11:00 e 15:00–16:00), no máximo
 * 6 ligações por janela e 1 ligação a cada 10 minutos. A contagem e o intervalo são lidos da auditoria
 * (persistida), então valem mesmo após parar/iniciar ou reiniciar o serviço.
 */
@Service
@ConditionalOnProperty(name = "prospecting.channel", havingValue = "VOICE")
public class ProspectingVoiceService implements ProspectingRunner {

    private static final Logger log = LoggerFactory.getLogger(ProspectingVoiceService.class);
    private static final ZoneId ZONE_SP = ZoneId.of("America/Sao_Paulo");

    static final String AUDIT_LIGANDO = "Ligando";
    static final String STATUS_NENHUM_TELEFONE = "Nenhum telefone válido";
    static final String STATUS_NUMERO_JA_CONTACTADO = "Número já contactado";
    static final String STATUS_SEM_CONTATO = "Sem contato por telefone";
    static final String STATUS_TEL2_PENDENTE = "Telefone2 pendente";
    static final String STATUS_LIGACAO_REALIZADA = "Ligação realizada";
    static final String MSG_VOICEBOT_INDISPONIVEL = "Erro: Telnyx Voicebot indisponível";
    static final String MSG_ZAPI_DESCONECTADA = "Erro: Instância Web Z-API desconectada";

    private static final Set<String> STATUS_NAO_ATENDIDA = Set.of("NO_ANSWER", "BUSY", "FAILED", "CANCELED");
    private static final Set<String> STATUS_AINDA_CHAMANDO = Set.of("QUEUED", "RINGING");

    private static final Set<String> CAUSAS_DE_ATENDIDA = Set.of("answered", "normal_clearing", "time_limit");

    enum ResultadoLigacao { ATENDIDA, NAO_ATENDIDA, INTERROMPIDA }

    enum ResultadoLead { CONTINUAR, ENCERRAR }

    record Janela(LocalTime inicio, LocalTime fim) {
        boolean contem(LocalTime t) {
            return !t.isBefore(inicio) && t.isBefore(fim);
        }
    }

    private final AtomicBoolean isRunning = new AtomicBoolean(false);
    private final AtomicBoolean shouldStop = new AtomicBoolean(false);
    private volatile String lastError;
    private volatile String motivoEncerramento;
    private long ultimaEsperaLogadaEm = 0;

    private final ProspectingDataSourceRepository dataSourceRepository;
    private final ProspectingProcessedRepository processedRepository;
    private final ProspectingAuditRepository auditRepository;
    private final PhoneValidationService phoneValidationService;
    private final ZApiClient zApiClient;
    private final TelnyxVoicebotClient voicebotClient;

    @Value("${prospecting.segmento:TELFIXO}")
    private String segmento = "TELFIXO";

    @Value("${prospecting.voice.windows:10:00-11:00,15:00-16:00}")
    private String janelasConfig = "10:00-11:00,15:00-16:00";

    @Value("${prospecting.voice.max-calls-per-window:6}")
    private int maxLigacoesPorJanela = 6;

    @Value("${prospecting.voice.interval-minutes:10}")
    private int intervaloMinutos = 10;

    @Value("${prospecting.voice.call-status-timeout-sec:180}")
    private int timeoutStatusSeg = 180;

    @Value("${prospecting.voice.whatsapp-target-segment:COMEX}")
    private String segmentoWhatsApp = "COMEX";

    public ProspectingVoiceService(
            ProspectingDataSourceRepository dataSourceRepository,
            ProspectingProcessedRepository processedRepository,
            ProspectingAuditRepository auditRepository,
            PhoneValidationService phoneValidationService,
            ZApiClient zApiClient,
            TelnyxVoicebotClient voicebotClient) {
        this.dataSourceRepository = dataSourceRepository;
        this.processedRepository = processedRepository;
        this.auditRepository = auditRepository;
        this.phoneValidationService = phoneValidationService;
        this.zApiClient = zApiClient;
        this.voicebotClient = voicebotClient;
    }

    // -------------------------------------------------------------------------
    // ProspectingRunner
    // -------------------------------------------------------------------------

    @Override
    public boolean isRunning() {
        return isRunning.get();
    }

    @Override
    public String getLastError() {
        return lastError;
    }

    @Override
    public void stop() {
        String msg = "Sinal de parada recebido. A prospecção será encerrada após o registro atual.";
        log.info(msg);
        registrarAuditoria("Parado", msg, null);
        shouldStop.set(true);
    }

    @Override
    @Async
    public void startProspecting() {
        if (!isRunning.compareAndSet(false, true)) {
            log.warn("Prospecção por voz já está em andamento. Ignorando nova chamada.");
            return;
        }
        shouldStop.set(false);
        lastError = null;
        motivoEncerramento = null;

        String msgInicio = "Prospecção de " + segmento + " (telefone fixo) iniciada via endpoint.";
        log.info(msgInicio);
        registrarAuditoria("Iniciado", msgInicio, null);
        registrarAuditoria("Iniciado", "=== Prospecção [" + segmento + "] INICIADA ===", null);

        try {
            if (!voicebotClient.isAvailable()) {
                lastError = MSG_VOICEBOT_INDISPONIVEL;
                registrarAuditoria("Erro", MSG_VOICEBOT_INDISPONIVEL, null);
                return;
            }

            List<ProspectingDataSource> leads =
                    dataSourceRepository.findPendentesPorSegmentoContendo(segmento, STATUS_TEL2_PENDENTE);
            String msgLeads = "Leads pendentes encontrados (" + segmento + "): " + leads.size();
            log.info(msgLeads);
            registrarAuditoria("Iniciado", msgLeads, null);

            for (ProspectingDataSource lead : leads) {
                if (shouldStop.get()) {
                    registrarAuditoria("Parado", "Parada solicitada. Encerrando loop.", null);
                    break;
                }
                try {
                    if (processarLead(lead) == ResultadoLead.ENCERRAR) {
                        break;
                    }
                } catch (ZApiDisconnectedException ex) {
                    lastError = MSG_ZAPI_DESCONECTADA;
                    log.error("{} ao processar lead id={}", MSG_ZAPI_DESCONECTADA, lead.getId());
                    registrarAuditoria("Erro", MSG_ZAPI_DESCONECTADA, lead.getCnpj());
                    break;
                } catch (VoicebotUnavailableException ex) {
                    lastError = MSG_VOICEBOT_INDISPONIVEL;
                    log.error("{} ao processar lead id={}: {}", MSG_VOICEBOT_INDISPONIVEL, lead.getId(), ex.getMessage());
                    registrarAuditoria("Erro", MSG_VOICEBOT_INDISPONIVEL, lead.getCnpj());
                    break;
                } catch (Exception ex) {
                    String msg = "Falha ao processar lead id=" + lead.getId() + ": " + ex.getMessage()
                            + ". Continuando para o próximo lead.";
                    log.error(msg, ex);
                    registrarAuditoria("Erro", msg, lead.getCnpj());
                }
            }
            if (motivoEncerramento != null) {
                registrarAuditoria("Finalizado", motivoEncerramento, null);
            }
        } finally {
            isRunning.set(false);
            shouldStop.set(false);
            String msgFim = "=== Prospecção [" + segmento + "] FINALIZADA ===";
            log.info(msgFim);
            registrarAuditoria("Finalizado", msgFim, null);
        }
    }

    @Override
    public Map<String, Object> verificarStatusEMonitorar() {
        boolean running = isRunning();
        boolean voicebotUp = voicebotClient.isAvailable();
        boolean zApiConnected = zApiClient.isConnected();

        if (!voicebotUp) {
            lastError = MSG_VOICEBOT_INDISPONIVEL;
            registrarAuditoria("Erro", MSG_VOICEBOT_INDISPONIVEL, null);
        } else if (!zApiConnected) {
            lastError = MSG_ZAPI_DESCONECTADA;
            registrarAuditoria("Erro", MSG_ZAPI_DESCONECTADA, null);
        } else {
            if (MSG_VOICEBOT_INDISPONIVEL.equals(lastError) || MSG_ZAPI_DESCONECTADA.equals(lastError)) {
                lastError = null;
            }
            registrarAuditoria(running ? "Funcionando" : "Parado",
                    running ? "=== Monitoramento EXECUTADO - EM EXECUÇÃO ===" : "=== Monitoramento EXECUTADO - PARADO ===",
                    null);
        }

        Map<String, Object> status = new HashMap<>();
        status.put("running", running);
        status.put("voicebotUp", voicebotUp);
        status.put("zapiConnected", zApiConnected);
        status.put("lastError", lastError);
        return status;
    }

    @Override
    public List<ProspectingAudit> getRecentAuditLogs(int limit) {
        int max = (limit <= 0) ? ProspectingAccountService.DEFAULT_AUDIT_LOGS_LIMIT : limit;
        return auditRepository.findBySegmentoOrderByDataEventoDesc(segmento, PageRequest.of(0, max));
    }

    // -------------------------------------------------------------------------
    // Processamento de um lead
    // -------------------------------------------------------------------------

    ResultadoLead processarLead(ProspectingDataSource lead) {
        String ref = "lead id=" + lead.getId() + (lead.getRazaoSocial() != null ? " (" + lead.getRazaoSocial() + ")" : "");
        registrarAuditoria("Funcionando", "Processando " + ref, lead.getCnpj());

        String[] telefones = {lead.getTelefone1(), lead.getTelefone2()};
        int primeiro = STATUS_TEL2_PENDENTE.equals(lead.getStatus()) ? 1 : 0;
        boolean ligou = false;
        boolean jaContactado = false;

        for (int i = primeiro; i < telefones.length; i++) {
            String bruto = telefones[i];
            if (bruto == null || bruto.isBlank()) {
                continue;
            }
            int n = i + 1;
            String norm = phoneValidationService.normalizarTelefone(bruto);

            if (!phoneValidationService.isTelefoneFixoBrasil(norm)) {
                registrarAuditoria("Ignorado", "telefone" + n + " (" + norm + ") não é um fixo válido do Brasil.", lead.getCnpj());
                continue;
            }
            if (processedRepository.existsByTelefoneValido(norm)) {
                jaContactado = true;
                registrarAuditoria("Ignorado", "telefone" + n + " (" + norm + ") já contactado.", lead.getCnpj());
                continue;
            }

            // Mesmo sendo fixo, confere o WhatsApp antes de ligar.
            if (!zApiClient.isConnected()) {
                throw new ZApiDisconnectedException(MSG_ZAPI_DESCONECTADA);
            }
            if (zApiClient.phoneExists(norm)) {
                lead.setSegmento(segmentoWhatsApp);
                lead.setStatus(null);
                dataSourceRepository.save(lead);
                registrarAuditoria("Ok", "telefone" + n + " (" + norm + ") possui WhatsApp: ligação não realizada, "
                        + "segmento alterado para " + segmentoWhatsApp + ".", lead.getCnpj());
                return ResultadoLead.CONTINUAR;
            }

            ResultadoLigacao r = ligar(lead, norm, n);
            if (r == ResultadoLigacao.ATENDIDA) {
                lead.setStatus(norm);
                dataSourceRepository.save(lead);
                salvarProcessado(lead, norm);
                return ResultadoLead.CONTINUAR;
            }
            if (r == ResultadoLigacao.INTERROMPIDA) {
                // Se o telefone1 já foi discado sem sucesso, guarda o ponto para não rediscar na próxima execução.
                if (ligou && i + 1 < telefones.length && temValor(telefones[i + 1])) {
                    lead.setStatus(STATUS_TEL2_PENDENTE);
                    dataSourceRepository.save(lead);
                }
                return ResultadoLead.ENCERRAR;
            }
            ligou = true; // não atendida: tenta o próximo telefone
        }

        String status = ligou ? STATUS_SEM_CONTATO : (jaContactado ? STATUS_NUMERO_JA_CONTACTADO : STATUS_NENHUM_TELEFONE);
        lead.setStatus(status);
        dataSourceRepository.save(lead);
        registrarAuditoria(ligou ? "Ok" : "Erro", "Lead id=" + lead.getId() + " encerrado: " + status + ".", lead.getCnpj());
        return ResultadoLead.CONTINUAR;
    }

    private void salvarProcessado(ProspectingDataSource lead, String telefone) {
        ProspectingProcessed processed = new ProspectingProcessed();
        processed.setCnpj(lead.getCnpj());
        processed.setEmail(lead.getEmail());
        processed.setRazaoSocial(lead.getRazaoSocial());
        processed.setTelefoneValido(telefone);
        processed.setSegmento(segmento);
        processed.setDataContato(LocalDateTime.now(ZONE_SP));
        processed.setStatus(STATUS_LIGACAO_REALIZADA);
        processedRepository.save(processed);
    }

    /**
     * Respeita parada, janela, teto por janela e intervalo; dispara a ligação e acompanha até saber
     * se foi atendida. A análise da chamada (transcrição, classificação, alerta de lead quente) é feita
     * pelo próprio telnyx-voicebot.
     */
    ResultadoLigacao ligar(ProspectingDataSource lead, String norm, int numeroTelefone) {
        if (!aguardarProximaChamada()) {
            return ResultadoLigacao.INTERROMPIDA;
        }

        String externalRef = segmento + "-" + lead.getId() + "-T" + numeroTelefone;
        // Registrado ANTES de discar: conta no teto e no intervalo mesmo que o disparo falhe.
        registrarAuditoria(AUDIT_LIGANDO, "Ligando para " + norm + " (telefone" + numeroTelefone + ", " + externalRef + ")",
                lead.getCnpj());

        Map<String, String> variaveis = new HashMap<>();
        variaveis.put("razao_social", lead.getRazaoSocial());
        variaveis.put("lead_id", String.valueOf(lead.getId()));

        String callId;
        try {
            callId = voicebotClient.startCall("+" + norm, externalRef, variaveis);
        } catch (HttpClientErrorException ex) {
            registrarAuditoria("Erro", "Ligação para " + norm + " rejeitada pelo voicebot (HTTP "
                    + ex.getStatusCode().value() + ").", lead.getCnpj());
            return ResultadoLigacao.NAO_ATENDIDA;
        }

        LocalDateTime limite = agora().plusSeconds(timeoutStatusSeg);
        while (true) {
            TelnyxVoicebotClient.CallInfo info = voicebotClient.getCall(callId);
            String code = info.status() != null ? info.status().toUpperCase() : "QUEUED";
            if (!STATUS_AINDA_CHAMANDO.contains(code) && !foiAtendida(code, info.telnyxStatus())) {
                String motivo = STATUS_NAO_ATENDIDA.contains(code) || info.telnyxStatus() == null
                        ? code : info.telnyxStatus();
                registrarAuditoria("Ok", "Ligação para " + norm + " não atendida (" + motivo + ", callId=" + callId + ").",
                        lead.getCnpj());
                return ResultadoLigacao.NAO_ATENDIDA;
            }
            if (!STATUS_AINDA_CHAMANDO.contains(code)) {
                registrarAuditoria("Ok", "Ligação para " + norm + " atendida (" + code + ", callId=" + callId + ").",
                        lead.getCnpj());
                return ResultadoLigacao.ATENDIDA;
            }
            if (!agora().isBefore(limite)) {
                registrarAuditoria("Erro", "Sem definição do status da ligação para " + norm + " em " + timeoutStatusSeg
                        + "s (callId=" + callId + "). Tratada como não atendida.", lead.getCnpj());
                return ResultadoLigacao.NAO_ATENDIDA;
            }
            dormir(3000);
        }
    }

    /**
     * O voicebot fecha ligações não atendidas como COMPLETED poucos segundos após o desligamento,
     * então o status sozinho não indica atendimento: vale o motivo de desligamento da Telnyx.
     */
    static boolean foiAtendida(String status, String telnyxStatus) {
        if (STATUS_NAO_ATENDIDA.contains(status)) {
            return false;
        }
        if ("IN_PROGRESS".equals(status)) {
            return true;
        }
        return telnyxStatus != null && CAUSAS_DE_ATENDIDA.contains(telnyxStatus.trim().toLowerCase());
    }

    // -------------------------------------------------------------------------
    // Janelas, teto e intervalo
    // -------------------------------------------------------------------------

    /**
     * Bloqueia até que seja permitido discar. @return false se deve encerrar (parada, fora de janela,
     * teto da janela atingido ou próxima ligação cairia fora da janela); o motivo fica em {@code motivoEncerramento}.
     */
    boolean aguardarProximaChamada() {
        while (true) {
            if (shouldStop.get()) {
                return false;
            }
            LocalDateTime agora = agora();
            Janela janela = janelaAtual(agora);
            if (janela == null) {
                motivoEncerramento = "Fora do horário de funcionamento (" + janelasConfig + ", seg–sex). Encerrando execução.";
                return false;
            }
            LocalDateTime inicioJanela = agora.toLocalDate().atTime(janela.inicio());
            LocalDateTime fimJanela = agora.toLocalDate().atTime(janela.fim());

            long feitas = auditRepository.countBySegmentoAndStatusAndDataEventoBetween(
                    segmento, AUDIT_LIGANDO, inicioJanela, fimJanela);
            if (feitas >= maxLigacoesPorJanela) {
                motivoEncerramento = "Limite de " + maxLigacoesPorJanela + " ligações da janela "
                        + janela.inicio() + "–" + janela.fim() + " atingido. Encerrando execução.";
                return false;
            }

            LocalDateTime proxima = auditRepository
                    .findTopBySegmentoAndStatusOrderByDataEventoDesc(segmento, AUDIT_LIGANDO)
                    .map(a -> a.getDataEvento().plusMinutes(intervaloMinutos))
                    .orElse(agora);
            if (!proxima.isBefore(fimJanela)) {
                motivoEncerramento = "A próxima ligação (" + proxima.toLocalTime().withNano(0) + ") ficaria fora da janela "
                        + janela.inicio() + "–" + janela.fim() + ". Encerrando execução.";
                return false;
            }
            if (!agora.isBefore(proxima)) {
                return true;
            }
            long restanteMs = Duration.between(agora, proxima).toMillis();
            registrarEsperaSeNecessario(restanteMs);
            dormir(Math.min(5000, Math.max(restanteMs, 100)));
        }
    }

    private void registrarEsperaSeNecessario(long restanteMs) {
        long agoraMs = System.currentTimeMillis();
        if (agoraMs - ultimaEsperaLogadaEm > 60_000 && restanteMs > 5000) {
            ultimaEsperaLogadaEm = agoraMs;
            registrarAuditoria("Funcionando",
                    "Aguardando " + Math.max(1, Math.round(restanteMs / 60000.0)) + " minuto(s) antes da próxima ligação...", null);
        }
    }

    Janela janelaAtual(LocalDateTime agora) {
        DayOfWeek dia = agora.getDayOfWeek();
        if (dia == DayOfWeek.SATURDAY || dia == DayOfWeek.SUNDAY) {
            return null;
        }
        LocalTime t = agora.toLocalTime();
        for (Janela j : janelas()) {
            if (j.contem(t)) {
                return j;
            }
        }
        return null;
    }

    List<Janela> janelas() {
        List<Janela> lista = new ArrayList<>();
        for (String parte : janelasConfig.split(",")) {
            String p = parte.trim();
            if (p.isEmpty()) {
                continue;
            }
            String[] se = p.split("-");
            lista.add(new Janela(LocalTime.parse(se[0].trim()), LocalTime.parse(se[1].trim())));
        }
        return lista;
    }

    // -------------------------------------------------------------------------
    // Utilitários (protegidos para permitir teste sem espera real)
    // -------------------------------------------------------------------------

    protected LocalDateTime agora() {
        return LocalDateTime.now(ZONE_SP);
    }

    protected void dormir(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            shouldStop.set(true);
            log.warn("Espera interrompida: {}", ex.getMessage());
        }
    }

    private void registrarAuditoria(String status, String logMessage, String cnpj) {
        try {
            ProspectingAudit audit = new ProspectingAudit();
            audit.setStatus(status);
            audit.setLog(logMessage);
            audit.setCnpj(cnpj);
            audit.setSegmento(segmento);
            audit.setDataEvento(LocalDateTime.now(ZONE_SP));
            auditRepository.save(audit);
        } catch (Exception ex) {
            log.error("Falha ao registrar auditoria (status={}): {}", status, ex.getMessage(), ex);
        }
    }

    private static boolean temValor(String s) {
        return s != null && !s.isBlank();
    }

    // Configuração programática (testes)
    void setSegmento(String segmento) { this.segmento = segmento; }
    void setJanelasConfig(String janelasConfig) { this.janelasConfig = janelasConfig; }
    void setMaxLigacoesPorJanela(int max) { this.maxLigacoesPorJanela = max; }
    void setIntervaloMinutos(int minutos) { this.intervaloMinutos = minutos; }
    void setTimeoutStatusSeg(int seg) { this.timeoutStatusSeg = seg; }
}
