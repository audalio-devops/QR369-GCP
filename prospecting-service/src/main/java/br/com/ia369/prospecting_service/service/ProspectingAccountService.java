package br.com.ia369.prospecting_service.service;

import br.com.ia369.prospecting_service.client.VirtualAssistantClient;
import br.com.ia369.prospecting_service.client.ZApiClient;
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
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import org.springframework.data.domain.PageRequest;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Serviço principal de prospecção de contadores.
 *
 * Fluxo:
 * 1. Busca leads sem status em prospecting_data_source
 * 2. Para cada lead:
 * a. Verifica horário de funcionamento (Seg-Sex 08:00–16:40)
 * b. Valida telefones via Z-API
 * c. Salva em prospecting_processed
 * d. Envia mensagem
 * e. Registra em prospecting_audit
 * f. Aguarda intervalo aleatório (5–22 min)
 */
@Service
@ConditionalOnProperty(name = "prospecting.channel", havingValue = "WHATSAPP", matchIfMissing = true)
public class ProspectingAccountService implements ProspectingRunner {

    private static final Logger log = LoggerFactory.getLogger(ProspectingAccountService.class);
    private static final ZoneId ZONE_SP = ZoneId.of("America/Sao_Paulo");

    private static final String STATUS_NENHUM_TELEFONE = "Nenhum telefone válido";
    private static final String STATUS_NUMERO_JA_CONTACTADO = "Número já contactado";
    private static final String STATUS_CONTATO_INICIAL = "Contato Inicial";
    private static final String AUDIT_OK = "Ok";
    private static final String AUDIT_ERROR = "Error";

    private final AtomicBoolean isRunning = new AtomicBoolean(false);
    private final AtomicBoolean shouldStop = new AtomicBoolean(false);
    private volatile String lastError;

    private final ProspectingDataSourceRepository dataSourceRepository;
    private final ProspectingProcessedRepository processedRepository;
    private final ProspectingAuditRepository auditRepository;
    private final PhoneValidationService phoneValidationService;
    private final MessageService messageService;
    private final ZApiClient zApiClient;
    private final VirtualAssistantClient virtualAssistantClient;

    @Value("${prospecting.working-hours.start:08:00}")
    private String workingStart = "08:00";

    @Value("${prospecting.working-hours.end:16:40}")
    private String workingEnd = "16:40";

    @Value("${prospecting.interval.min:5}")
    private int intervalMin = 5;

    @Value("${prospecting.interval.max:22}")
    private int intervalMax = 22;

    @Value("${prospecting.segmento:CONTADORES}")
    private String segmento = "CONTADORES";

    private final Random random = new Random();

    public ProspectingAccountService(
            ProspectingDataSourceRepository dataSourceRepository,
            ProspectingProcessedRepository processedRepository,
            ProspectingAuditRepository auditRepository,
            PhoneValidationService phoneValidationService,
            MessageService messageService,
            ZApiClient zApiClient,
            VirtualAssistantClient virtualAssistantClient) {
        this.dataSourceRepository = dataSourceRepository;
        this.processedRepository = processedRepository;
        this.auditRepository = auditRepository;
        this.phoneValidationService = phoneValidationService;
        this.messageService = messageService;
        this.zApiClient = zApiClient;
        this.virtualAssistantClient = virtualAssistantClient;
    }

    /**
     * Verifica se uma execução já está ativa.
     */
    @Override
    public boolean isRunning() {
        return isRunning.get();
    }

    /**
     * Retorna a última mensagem de erro registrada na execução.
     */
    @Override
    public String getLastError() {
        return lastError;
    }

    /**
     * Sinaliza para a execução corrente que ela deve parar.
     */
    @Override
    public void stop() {
        String msg = "Sinal de parada recebido. A prospecção será encerrada após o registro atual.";
        log.info(msg);
        registrarAuditoria("Parado", msg, null);
        shouldStop.set(true);
    }

    /**
     * Ponto de entrada: executa o loop de prospecção de forma assíncrona.
     */
    @Async
    @Override
    public void startProspecting() {
        if (!isRunning.compareAndSet(false, true)) {
            log.warn("Prospecção já está em andamento. Ignorando nova chamada.");
            return;
        }
        shouldStop.set(false);
        this.lastError = null;

        String msgInicioEndpoint = "Prospecção de " + segmento + " iniciada via endpoint.";
        String msgInicio = "=== Prospecção [" + segmento + "] INICIADA ===";
        log.info(msgInicioEndpoint);
        registrarAuditoria("Iniciado", msgInicioEndpoint, null);
        log.info(msgInicio);
        registrarAuditoria("Iniciado", msgInicio, null);

        try {
            List<ProspectingDataSource> leads = dataSourceRepository.findPendentesPorSegmento(segmento);
            String msgLeads = "Leads pendentes encontrados (" + segmento + "): " + leads.size();
            log.info(msgLeads);
            registrarAuditoria("Iniciado", msgLeads, null);

            for (int i = 0; i < leads.size(); i++) {
                ProspectingDataSource lead = leads.get(i);

                if (shouldStop.get()) {
                    String msgParada = "Parada solicitada. Encerrando loop.";
                    log.info(msgParada);
                    registrarAuditoria("Parado", msgParada, null);
                    break;
                }

                boolean ehTesteControlado = isTesteControlado(lead);

                if (!ehTesteControlado && !dentroDoHorario()) {
                    String msgForaHorario = "Fora do horário de funcionamento. Encerrando execução.";
                    log.info(msgForaHorario);
                    registrarAuditoria("Erro", msgForaHorario, null);
                    break;
                }

                try {
                    boolean mensagemEnviada = processarLead(lead);
                    if (mensagemEnviada && (i + 1) < leads.size() && !shouldStop.get()) {
                        boolean podeContinuar = aguardarIntervalo();
                        if (!podeContinuar) {
                            break;
                        }
                    }
                } catch (ZApiDisconnectedException ex) {
                    String cnpjLead = (lead != null) ? lead.getCnpj() : null;
                    String msgErroZApi = "Erro: Instância Web Z-API desconectada";
                    log.error("{} ao processar lead (CNPJ={})", msgErroZApi, cnpjLead);
                    registrarAuditoria("Erro", msgErroZApi, cnpjLead);
                    this.lastError = msgErroZApi;
                    break;
                } catch (Exception ex) {
                    String cnpjLead = (lead != null) ? lead.getCnpj() : null;
                    String msgErroLead = "Falha ao processar lead (CNPJ=" + cnpjLead + "): " + ex.getMessage()
                            + ". Continuando para o próximo lead.";
                    log.error(msgErroLead, ex);
                    registrarAuditoria("Erro", msgErroLead, cnpjLead);
                }

            }
        } finally {
            isRunning.set(false);
            shouldStop.set(false);
            String msgFim = "=== Prospecção [" + segmento + "] FINALIZADA ===";
            log.info(msgFim);
            registrarAuditoria("Finalizado", msgFim, null);
        }
    }

    /**
     * Executa o monitoramento de status da prospecção e confirma a conexão com a instância Web da Z-API.
     * Grava auditoria de monitoramento ou erro se desconectada.
     *
     * @return mapa com running, zapiConnected e lastError
     */
    @Override
    public Map<String, Object> verificarStatusEMonitorar() {
        boolean running = isRunning();
        boolean zApiConnected = zApiClient.isConnected();

        if (!zApiConnected) {
            String msgErroZApi = "Erro: Instância Web Z-API desconectada";
            this.lastError = msgErroZApi;
            registrarAuditoria("Erro", msgErroZApi, null);
        } else {
            if ("Erro: Instância Web Z-API desconectada".equals(this.lastError)) {
                this.lastError = null;
            }
            registrarAuditMonitoramento(running);
        }

        Map<String, Object> statusMap = new HashMap<>();
        statusMap.put("running", running);
        statusMap.put("zapiConnected", zApiConnected);
        statusMap.put("lastError", this.lastError);
        return statusMap;
    }

    /**
     * Registra auditoria para o evento de monitoramento (GET
     * /prospecting-account/status).
     */
    public void registrarAuditMonitoramento(boolean isRunning) {
        String status = isRunning ? "Funcionando" : "Parado";
        String logMsg = isRunning ? "=== Monitoramento EXECUTADO - EM EXECUÇÃO ==="
                : "=== Monitoramento EXECUTADO - PARADO ===";
        registrarAuditoria(status, logMsg, null);
    }

    public static final int DEFAULT_AUDIT_LOGS_LIMIT = 30;

    /**
     * Retorna os logs de auditoria mais recentes com limite configurável.
     */
    @Override
    public List<ProspectingAudit> getRecentAuditLogs(int limit) {
        int max = (limit <= 0) ? DEFAULT_AUDIT_LOGS_LIMIT : limit;
        return auditRepository.findBySegmentoOrderByDataEventoDesc(this.segmento, PageRequest.of(0, max));
    }

    /**
     * Retorna os 10 logs de auditoria mais recentes.
     */
    public List<ProspectingAudit> getTop10AuditLogs() {
        return auditRepository.findTop10ByOrderByDataEventoDesc();
    }

    /**
     * Verifica se o lead pertence ao teste controlado (razao_social iniciando em
     * TesteControlado).
     */
    private boolean isTesteControlado(ProspectingDataSource lead) {
        return lead != null && lead.getRazaoSocial() != null && lead.getRazaoSocial().startsWith("TesteControlado");
    }

    /**
     * Método utilitário para gravação de auditoria genérica.
     */
    private void registrarAuditoria(String status, String logMessage, String cnpj) {
        try {
            ProspectingAudit audit = new ProspectingAudit();
            audit.setStatus(status);
            audit.setLog(logMessage);
            audit.setCnpj(cnpj);
            audit.setSegmento(this.segmento);
            audit.setDataEvento(LocalDateTime.now(ZONE_SP));
            auditRepository.save(audit);
        } catch (Exception ex) {
            log.error("Falha ao registrar auditoria (status={}): {}", status, ex.getMessage(), ex);
        }
    }

    // -------------------------------------------------------------------------
    // Processamento individual de um lead
    // -------------------------------------------------------------------------

    private boolean processarLead(ProspectingDataSource lead) {
        String msgProcessando = "Processando lead: CNPJ=" + lead.getCnpj();
        log.info(msgProcessando);
        registrarAuditoria("Funcionando", msgProcessando, lead.getCnpj());

        PhoneValidationService.ResultadoValidacaoTelefone resultadoTelefone = phoneValidationService.validarTelefone(
                lead.getTelefone1(), lead.getTelefone2(), () -> registrarAuditMonitoramento(true));

        if (resultadoTelefone.jaContactado()) {
            lead.setStatus(STATUS_NUMERO_JA_CONTACTADO);
            dataSourceRepository.save(lead);
            String msgJaContactado = "CNPJ " + lead.getCnpj() + ": número já contactado ("
                    + resultadoTelefone.telefone() + ").";
            log.info(msgJaContactado);
            registrarAuditoria("Ignorado", msgJaContactado, lead.getCnpj());
            return false;
        }

        if (!resultadoTelefone.aptoParaContato()) {
            // Nenhum telefone válido
            lead.setStatus(STATUS_NENHUM_TELEFONE);
            dataSourceRepository.save(lead);
            String msgSemTel = "CNPJ " + lead.getCnpj() + ": nenhum telefone válido.";
            log.info(msgSemTel);
            registrarAuditoria("Erro", msgSemTel, lead.getCnpj());
            return false;
        }

        String telefoneValido = resultadoTelefone.telefone();

        // Atualizar data source com o telefone válido
        lead.setStatus(telefoneValido);
        dataSourceRepository.save(lead);

        // Salvar em prospecting_processed (sem data_contato ainda)
        ProspectingProcessed processed = new ProspectingProcessed();
        processed.setCnpj(lead.getCnpj());
        processed.setEmail(lead.getEmail());
        processed.setRazaoSocial(lead.getRazaoSocial());
        processed.setTelefoneValido(telefoneValido);
        processed.setSegmento(this.segmento);
        processedRepository.save(processed);

        // Enviar mensagem e registrar auditoria
        return enviarMensagem(lead.getCnpj(), telefoneValido, processed);
    }

    private boolean enviarMensagem(String cnpj, String telefoneValido, ProspectingProcessed processed) {
        ProspectingAudit audit = new ProspectingAudit();
        audit.setCnpj(cnpj);
        audit.setSegmento(this.segmento);
        audit.setDataEvento(LocalDateTime.now(ZONE_SP));

        try {
            String mensagem = messageService.sortearMensagem();
            zApiClient.sendTextMessage(telefoneValido, mensagem);

            // Registrar mensagem inicial no Redis através do virtual-assistant
            try {
                virtualAssistantClient.recordInitialContact(telefoneValido, mensagem);
            } catch (Exception ex) {
                log.warn("CNPJ {}: Mensagem enviada pelo WhatsApp, mas falha ao registrar no virtual-assistant: {}", cnpj, ex.getMessage());
            }

            // Sucesso: atualizar registro processado
            processed.setDataContato(LocalDateTime.now(ZONE_SP));
            processed.setStatus(STATUS_CONTATO_INICIAL);
            processedRepository.save(processed);

            String msgSucesso = "CNPJ " + cnpj + ": mensagem enviada com sucesso para " + telefoneValido + ".";
            audit.setStatus(AUDIT_OK);
            audit.setLog(msgSucesso);
            log.info(msgSucesso);
            return true;

        } catch (Exception ex) {
            String msgErro = "CNPJ " + cnpj + ": falha ao enviar mensagem. Erro: " + ex.getMessage();
            audit.setStatus(AUDIT_ERROR);
            audit.setLog(msgErro);
            log.error(msgErro, ex);
            return false;
        } finally {
            auditRepository.save(audit);
        }
    }

    // -------------------------------------------------------------------------
    // Controle de horário e intervalo
    // -------------------------------------------------------------------------

    private boolean dentroDoHorario() {
        LocalDateTime agora = LocalDateTime.now(ZONE_SP);
        DayOfWeek dia = agora.getDayOfWeek();

        // Apenas segunda a sexta
        if (dia == DayOfWeek.SATURDAY || dia == DayOfWeek.SUNDAY) {
            return false;
        }

        LocalTime horaAtual = agora.toLocalTime();
        LocalTime inicio = LocalTime.parse(workingStart);
        LocalTime fim = LocalTime.parse(workingEnd);

        return !horaAtual.isBefore(inicio) && !horaAtual.isAfter(fim);
    }

    protected boolean aguardarIntervalo() {
        int min = (intervalMin > 0) ? intervalMin : 5;
        int max = (intervalMax >= min) ? intervalMax : (min + 15);
        int t = min + random.nextInt((max - min) + 1);
        t = ajustarIntervaloParaLimiteHorario(t);

        if (t <= 0) {
            String msgEncerramento = "Horário limite (" + workingEnd + ") próximo e tempo restante até o corte (16:39) é inferior a " + min + " min. Encerrando prospecção imediatamente.";
            log.info(msgEncerramento);
            registrarAuditoria("Finalizado", msgEncerramento, null);
            return false;
        }

        String msgEspera = "Aguardando " + t + " minuto(s) antes do próximo registro...";
        log.info(msgEspera);
        registrarAuditoria("Funcionando", msgEspera, null);
        executarEspera((long) t * 60 * 1000);
        return true;
    }

    /**
     * Ajusta o intervalo sorteado caso o próximo contato ultrapasse o horário limite final (workingEnd: 16:40).
     * - Se ultrapassar 16:40 e a quantidade de minutos restantes até 16:39 for >= 5 min:
     *     ajusta o intervalo para os minutos restantes (para processar às 16:39).
     * - Se ultrapassar 16:40 e a quantidade de minutos restantes até 16:39 for < 5 min:
     *     retorna 0 (indicando encerramento imediato do processamento, sem aguardar).
     * - Se não ultrapassar 16:40:
     *     mantém tSorteado.
     *
     * @param tSorteado quantidade sorteada de minutos
     * @return quantidade ajustada de minutos, ou 0 para encerrar imediatamente
     */
    protected int ajustarIntervaloParaLimiteHorario(int tSorteado) {
        return ajustarIntervaloParaLimiteHorario(tSorteado, LocalTime.now(ZONE_SP));
    }

    protected int ajustarIntervaloParaLimiteHorario(int tSorteado, LocalTime agora) {
        try {
            LocalTime fim = LocalTime.parse(workingEnd);
            LocalTime limiteAjustado = fim.minusMinutes(1);

            LocalTime agoraMinutos = agora.truncatedTo(ChronoUnit.MINUTES);
            LocalTime contatoPrevisto = agoraMinutos.plusMinutes(tSorteado);

            if (contatoPrevisto.isAfter(fim)) {
                long minutosRestantes = ChronoUnit.MINUTES.between(agoraMinutos, limiteAjustado);
                int limiteMinimo = (intervalMin > 0) ? intervalMin : 5;

                if (minutosRestantes >= limiteMinimo) {
                    log.info("Intervalo sorteado ({} min) às {} resultaria em contato às {}, ultrapassando o limite final ({}). " +
                            "Ajustando para {} min para processar às {}.",
                            tSorteado, agoraMinutos, contatoPrevisto, fim, minutosRestantes, limiteAjustado);
                    return (int) minutosRestantes;
                } else {
                    log.info("Intervalo sorteado ({} min) às {} resultaria em contato às {}, ultrapassando o limite final ({}). " +
                            "Tempo restante até {} ({} min) é inferior ao mínimo ({} min). Encerrando processamento imediatamente.",
                            tSorteado, agoraMinutos, contatoPrevisto, fim, limiteAjustado, minutosRestantes, limiteMinimo);
                    return 0;
                }
            }
        } catch (Exception ex) {
            log.warn("Falha ao ajustar intervalo para limite de horário: {}", ex.getMessage());
        }
        return tSorteado;
    }

    protected void executarEspera(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("Espera interrompida: {}", ex.getMessage());
        }
    }

    public int getIntervalMin() {
        return intervalMin;
    }

    public void setIntervalMin(int intervalMin) {
        this.intervalMin = intervalMin;
    }

    public int getIntervalMax() {
        return intervalMax;
    }

    public void setIntervalMax(int intervalMax) {
        this.intervalMax = intervalMax;
    }
}
