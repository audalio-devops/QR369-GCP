package br.com.ia369.atendente.adapter.out.storage;

import br.com.ia369.atendente.config.AtendenteProperties;
import br.com.ia369.atendente.domain.port.RecordingStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "atendente.storage.type", havingValue = "local", matchIfMissing = true)
public class LocalDiskStorage implements RecordingStorage {

    private static final Logger log = LoggerFactory.getLogger(LocalDiskStorage.class);

    private final Path baseDir;

    public LocalDiskStorage(AtendenteProperties properties) {
        String configuredPath = properties.storage() != null && properties.storage().localPath() != null
                ? properties.storage().localPath()
                : "./calls";
        this.baseDir = Path.of(configuredPath).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.baseDir);
        } catch (IOException e) {
            throw new UncheckedIOException("Não foi possível criar diretório de chamadas: " + this.baseDir, e);
        }
    }

    @Override
    public String store(UUID callId, String toNumber, Instant startedAt, byte[] audioBytes, String contentType) {
        String key = CallFileNaming.folderFor(toNumber) + "/" + CallFileNaming.filePrefix(startedAt, callId) + "_audio.mp3";
        Path target = resolveSafe(key);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, audioBytes);
            log.info("Gravação salva localmente em {}", key);
            return key;
        } catch (IOException e) {
            throw new UncheckedIOException("Erro ao gravar áudio local para " + callId, e);
        }
    }

    @Override
    public InputStream openStream(String storageKey) {
        Path target = resolveSafe(storageKey);
        try {
            return Files.newInputStream(target);
        } catch (IOException e) {
            throw new UncheckedIOException("Erro ao abrir gravação local: " + storageKey, e);
        }
    }

    @Override
    public void delete(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            return;
        }
        Path target = resolveSafe(storageKey);
        try {
            Files.deleteIfExists(target);
        } catch (IOException e) {
            log.warn("Falha ao remover gravação local {}: {}", storageKey, e.getMessage());
        }
    }

    @Override
    public boolean isHealthy() {
        return Files.isDirectory(baseDir) && Files.isWritable(baseDir);
    }

    private Path resolveSafe(String key) {
        Path resolved = baseDir.resolve(key).normalize();
        if (!resolved.startsWith(baseDir)) {
            throw new IllegalArgumentException("Chave de armazenamento inválida: " + key);
        }
        return resolved;
    }
}

