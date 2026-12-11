package br.com.ia369.atendente.adapter.out.storage;

import br.com.ia369.atendente.config.AtendenteProperties;
import br.com.ia369.atendente.domain.model.CallRecord;
import br.com.ia369.atendente.domain.port.CallArchiveWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

@Component
@ConditionalOnProperty(name = "atendente.storage.type", havingValue = "local", matchIfMissing = true)
public class LocalCallArchiveWriter implements CallArchiveWriter {

    private static final Logger log = LoggerFactory.getLogger(LocalCallArchiveWriter.class);

    private final Path baseDir;

    public LocalCallArchiveWriter(AtendenteProperties properties) {
        String configuredPath = properties.storage() != null && properties.storage().localPath() != null
                ? properties.storage().localPath()
                : "./calls";
        this.baseDir = Path.of(configuredPath).toAbsolutePath().normalize();
    }

    @Override
    public void writeFinalPackage(CallRecord call) {
        Instant reference = call.startedAt() != null ? call.startedAt() : call.createdAt();
        String folder = CallFileNaming.folderFor(call.toNumber());
        String prefix = CallFileNaming.filePrefix(reference, call.id());

        Path dir = baseDir.resolve(folder).normalize();
        if (!dir.startsWith(baseDir)) {
            throw new IllegalArgumentException("Pasta de destino inválida para a chamada: " + call.id());
        }

        try {
            Files.createDirectories(dir);
            Files.writeString(dir.resolve(prefix + "_transcricao.txt"),
                    CallPackageTextFormatter.buildTranscript(call), StandardCharsets.UTF_8);
            Files.writeString(dir.resolve(prefix + "_informacoes.txt"),
                    CallPackageTextFormatter.buildInfo(call, reference), StandardCharsets.UTF_8);
            log.info("Transcrição e informações da chamada {} gravadas em {} (prefixo {})", call.id(), dir, prefix);
        } catch (IOException e) {
            throw new UncheckedIOException("Erro ao gravar pacote final da chamada " + call.id(), e);
        }
    }
}
