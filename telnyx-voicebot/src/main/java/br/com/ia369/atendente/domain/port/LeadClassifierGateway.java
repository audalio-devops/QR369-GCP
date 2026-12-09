package br.com.ia369.atendente.domain.port;

import br.com.ia369.atendente.domain.model.TranscriptLine;

import java.util.List;
import java.util.Optional;

public interface LeadClassifierGateway {

    record Classification(String leadStatus, String reason, String bestContactWindow) {}

    Optional<Classification> classify(List<TranscriptLine> transcript);
}
