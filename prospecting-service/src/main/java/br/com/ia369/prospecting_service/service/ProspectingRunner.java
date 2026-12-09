package br.com.ia369.prospecting_service.service;

import br.com.ia369.prospecting_service.model.ProspectingAudit;

import java.util.List;
import java.util.Map;

/**
 * Contrato comum dos executores de prospecção (WhatsApp ou voz).
 * O controller depende apenas desta interface; qual implementação é ativada
 * é decidido pela propriedade {@code prospecting.channel}.
 */
public interface ProspectingRunner {

    boolean isRunning();

    String getLastError();

    void stop();

    void startProspecting();

    Map<String, Object> verificarStatusEMonitorar();

    List<ProspectingAudit> getRecentAuditLogs(int limit);
}
