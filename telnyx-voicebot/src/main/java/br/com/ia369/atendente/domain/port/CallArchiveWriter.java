package br.com.ia369.atendente.domain.port;

import br.com.ia369.atendente.domain.model.CallRecord;

public interface CallArchiveWriter {

    void writeFinalPackage(CallRecord call);
}
