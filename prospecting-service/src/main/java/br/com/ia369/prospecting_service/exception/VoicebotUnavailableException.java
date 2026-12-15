package br.com.ia369.prospecting_service.exception;

/**
 * Lançada quando o telnyx-voicebot não pode ser alcançado (conexão recusada, timeout, 5xx).
 * Interrompe a execução da prospecção por voz, pois nenhuma ligação poderá ser feita.
 */
public class VoicebotUnavailableException extends RuntimeException {

    public VoicebotUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
