package br.com.ia369.atendente.adapter.out.storage;

import br.com.ia369.atendente.config.AtendenteProperties;
import br.com.ia369.atendente.domain.model.CallRecord;
import br.com.ia369.atendente.domain.port.CallArchiveWriter;
import br.com.ia369.atendente.domain.port.RecordingStorage;
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.http.ByteArrayContent;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.services.drive.Drive;
import com.google.api.services.drive.DriveScopes;
import com.google.api.services.drive.model.File;
import com.google.api.services.drive.model.FileList;
import com.google.auth.http.HttpCredentialsAdapter;
import com.google.auth.oauth2.GoogleCredentials;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Armazena o pacote final da chamada (áudio + transcrição + informações) num Shared Drive
 * do Google Workspace, numa pasta por número de destino — mesma estrutura do storage local.
 * A Service Account usada precisa ser membro (Gerente de conteúdo) do Shared Drive.
 */
@Component
@ConditionalOnProperty(name = "atendente.storage.type", havingValue = "googledrive")
public class GoogleDriveStorage implements RecordingStorage, CallArchiveWriter {

    private static final Logger log = LoggerFactory.getLogger(GoogleDriveStorage.class);

    private final Drive drive;
    private final String sharedDriveId;
    private final ConcurrentHashMap<String, String> folderCache = new ConcurrentHashMap<>();
    private final ReentrantLock folderCreationLock = new ReentrantLock();

    public GoogleDriveStorage(AtendenteProperties properties) {
        AtendenteProperties.GoogleDriveConfig config = properties.storage().googledrive();
        this.sharedDriveId = config.sharedDriveId();
        try {
            GoogleCredentials credentials = GoogleCredentials
                    .fromStream(new ByteArrayInputStream(config.credentialsJson().getBytes(StandardCharsets.UTF_8)))
                    .createScoped(List.of(DriveScopes.DRIVE));
            this.drive = new Drive.Builder(
                    GoogleNetHttpTransport.newTrustedTransport(),
                    GsonFactory.getDefaultInstance(),
                    new HttpCredentialsAdapter(credentials))
                    .setApplicationName("telnyx-voicebot")
                    .build();
        } catch (Exception e) {
            throw new IllegalStateException("Erro ao inicializar cliente do Google Drive", e);
        }
    }

    @Override
    public String store(UUID callId, String toNumber, Instant startedAt, byte[] audioBytes, String contentType) {
        String folderId = folderIdFor(toNumber);
        String filename = CallFileNaming.filePrefix(startedAt, callId) + "_audio.mp3";
        return uploadFile(folderId, filename, contentType != null ? contentType : "audio/mpeg", audioBytes);
    }

    @Override
    public InputStream openStream(String storageKey) {
        try {
            return drive.files().get(storageKey).setSupportsAllDrives(true).executeMediaAsInputStream();
        } catch (IOException e) {
            throw new UncheckedIOException("Erro ao abrir arquivo do Google Drive: " + storageKey, e);
        }
    }

    @Override
    public void delete(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            return;
        }
        try {
            drive.files().delete(storageKey).setSupportsAllDrives(true).execute();
        } catch (IOException e) {
            log.warn("Falha ao remover arquivo {} do Google Drive: {}", storageKey, e.getMessage());
        }
    }

    @Override
    public boolean isHealthy() {
        try {
            drive.drives().get(sharedDriveId).execute();
            return true;
        } catch (Exception e) {
            log.warn("Falha no healthcheck do Google Drive: {}", e.getMessage());
            return false;
        }
    }

    @Override
    public void writeFinalPackage(CallRecord call) {
        Instant reference = call.startedAt() != null ? call.startedAt() : call.createdAt();
        String folderId = folderIdFor(call.toNumber());
        String prefix = CallFileNaming.filePrefix(reference, call.id());

        uploadFile(folderId, prefix + "_transcricao.txt", "text/plain",
                CallPackageTextFormatter.buildTranscript(call).getBytes(StandardCharsets.UTF_8));
        uploadFile(folderId, prefix + "_informacoes.txt", "text/plain",
                CallPackageTextFormatter.buildInfo(call, reference).getBytes(StandardCharsets.UTF_8));
        log.info("Transcrição e informações da chamada {} gravadas no Google Drive (pasta {})", call.id(), folderId);

        if ("HOT".equalsIgnoreCase(call.leadStatus())) {
            markFolderHot(CallFileNaming.folderFor(call.toNumber()), folderId);
        }
    }

    static final String HOT_SUFFIX = "-HOT";

    /**
     * Renomeia a pasta do número para "<numero>-HOT" quando o lead é classificado como quente.
     * Falha no rename não invalida o pacote (os arquivos já foram gravados).
     */
    private void markFolderHot(String baseName, String folderId) {
        String hotName = baseName + HOT_SUFFIX;
        try {
            drive.files().update(folderId, new File().setName(hotName))
                    .setSupportsAllDrives(true)
                    .setFields("id, name")
                    .execute();
            log.info("Pasta '{}' renomeada para '{}' (lead quente)", baseName, hotName);
        } catch (IOException e) {
            log.warn("Falha ao renomear a pasta '{}' para '{}': {}", baseName, hotName, e.getMessage());
        }
    }

    private String folderIdFor(String toNumber) {
        String folderName = CallFileNaming.folderFor(toNumber);
        String cached = folderCache.get(folderName);
        if (cached != null) {
            return cached;
        }
        folderCreationLock.lock();
        try {
            return folderCache.computeIfAbsent(folderName, this::findOrCreateFolder);
        } finally {
            folderCreationLock.unlock();
        }
    }

    private String findOrCreateFolder(String name) {
        try {
            String escaped = name.replace("'", "\\'");
            // Também encontra a pasta já marcada como lead quente ("<numero>-HOT")
            String query = "(name = '" + escaped + "' or name = '" + escaped + HOT_SUFFIX + "')"
                    + " and mimeType = 'application/vnd.google-apps.folder' and trashed = false and '"
                    + sharedDriveId + "' in parents";
            FileList result = drive.files().list()
                    .setQ(query)
                    .setDriveId(sharedDriveId)
                    .setCorpora("drive")
                    .setIncludeItemsFromAllDrives(true)
                    .setSupportsAllDrives(true)
                    .setFields("files(id, name)")
                    .execute();
            if (result.getFiles() != null && !result.getFiles().isEmpty()) {
                return result.getFiles().get(0).getId();
            }
            File metadata = new File()
                    .setName(name)
                    .setMimeType("application/vnd.google-apps.folder")
                    .setParents(List.of(sharedDriveId));
            File created = drive.files().create(metadata)
                    .setSupportsAllDrives(true)
                    .setFields("id")
                    .execute();
            log.info("Pasta '{}' criada no Google Drive (id={})", name, created.getId());
            return created.getId();
        } catch (IOException e) {
            throw new UncheckedIOException("Erro ao localizar/criar pasta no Google Drive: " + name, e);
        }
    }

    private String uploadFile(String folderId, String filename, String mimeType, byte[] bytes) {
        try {
            File metadata = new File().setName(filename).setParents(List.of(folderId));
            ByteArrayContent content = new ByteArrayContent(mimeType, bytes);
            File created = drive.files().create(metadata, content)
                    .setSupportsAllDrives(true)
                    .setFields("id")
                    .execute();
            log.info("Arquivo {} enviado ao Google Drive (id={})", filename, created.getId());
            return created.getId();
        } catch (IOException e) {
            throw new UncheckedIOException("Erro ao enviar arquivo ao Google Drive: " + filename, e);
        }
    }
}
