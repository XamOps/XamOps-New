package com.xammer.mediaops.service;

import com.xammer.mediaops.domain.MediaStorageFile;
import com.xammer.mediaops.domain.MediaStream;
import com.xammer.mediaops.domain.TranscodeJob;
import com.xammer.mediaops.dto.MediaOpsOverviewDto;
import com.xammer.mediaops.repository.MediaStorageFileRepository;
import com.xammer.mediaops.repository.MediaStreamRepository;
import com.xammer.mediaops.repository.TranscodeJobRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Service
public class MediaStorageService {

    private static final Logger log = LoggerFactory.getLogger(MediaStorageService.class);

    private final MediaStorageFileRepository fileRepo;
    private final TranscodeJobRepository jobRepo;
    private final MediaStreamRepository streamRepo;

    @Value("${mediaops.storage.base-dir:/tmp/xamops-media}")
    private String storageBaseDir;

    public MediaStorageService(MediaStorageFileRepository fileRepo,
                               TranscodeJobRepository jobRepo,
                               MediaStreamRepository streamRepo) {
        this.fileRepo = fileRepo;
        this.jobRepo = jobRepo;
        this.streamRepo = streamRepo;
    }

    public List<MediaStorageFile> listFiles(Long clientId) {
        return fileRepo.findByClientIdOrderByCreatedAtDesc(clientId);
    }

    public List<MediaStorageFile> listFilesByType(Long clientId, MediaStorageFile.FileType type) {
        return fileRepo.findByClientIdAndFileTypeOrderByCreatedAtDesc(clientId, type);
    }

    public Optional<MediaStorageFile> getFile(Long id, Long clientId) {
        return fileRepo.findByIdAndClientId(id, clientId);
    }

    @Transactional
    public boolean deleteFile(Long id, Long clientId) {
        Optional<MediaStorageFile> found = fileRepo.findByIdAndClientId(id, clientId);
        if (found.isEmpty()) return false;
        fileRepo.deleteByIdAndClientId(id, clientId);
        // Only the row was removed before: the bytes stayed on disk (and stayed reachable under
        // /media/**) while the storage total said they were gone. Removed once the row's
        // deletion has committed, so a rolled-back delete cannot lose the file.
        Path target = diskTarget(found.get());
        if (target != null) {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        deleteFromDisk(target);
                    }
                });
            } else {
                deleteFromDisk(target);
            }
        }
        return true;
    }

    /**
     * What to remove from disk for a storage row, or null for nothing.
     *
     * An upload is its own file. A transcode output row names the manifest, but an HLS/DASH
     * output is the manifest plus every segment in the job's output directory, so the
     * directory goes. Anything resolving outside the storage directory is left alone.
     */
    Path diskTarget(MediaStorageFile f) {
        if (f.getFilePath() == null || f.getFilePath().isBlank()) return null;
        Path base = Paths.get(storageBaseDir).toAbsolutePath().normalize();
        Path file = Paths.get(f.getFilePath()).toAbsolutePath().normalize();
        if (!file.startsWith(base) || file.equals(base)) {
            log.warn("[MediaOps] Not deleting {}: outside the storage directory", file);
            return null;
        }
        if (f.getJobId() != null) {
            Optional<TranscodeJob> job = jobRepo.findById(f.getJobId());
            String out = job.map(TranscodeJob::getOutputPath).orElse(null);
            if (out != null && !out.isBlank()) {
                Path dir = Paths.get(out).toAbsolutePath().normalize();
                if (dir.startsWith(base) && !dir.equals(base) && file.startsWith(dir)) return dir;
            }
        }
        return file;
    }

    private static void deleteFromDisk(Path target) {
        if (!Files.exists(target)) return;
        try (java.util.stream.Stream<Path> walk = Files.walk(target)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.delete(p); } catch (IOException e) {
                    log.warn("[MediaOps] Could not delete {}: {}", p, e.getMessage());
                }
            });
        } catch (IOException e) {
            log.warn("[MediaOps] Could not delete {}: {}", target, e.getMessage());
        }
    }

    @Transactional
    public MediaStorageFile uploadFile(Long clientId, MultipartFile file) throws IOException {
        Path clientDir = Paths.get(storageBaseDir, "client_" + clientId);
        Files.createDirectories(clientDir);

        String originalName = StringUtils.cleanPath(
                file.getOriginalFilename() != null ? file.getOriginalFilename() : "upload");
        String stored = System.currentTimeMillis() + "_" + originalName;
        Path dest = clientDir.resolve(stored);
        file.transferTo(dest.toFile());

        String ext = originalName.contains(".")
                ? originalName.substring(originalName.lastIndexOf('.') + 1).toLowerCase()
                : "";

        MediaStorageFile record = new MediaStorageFile();
        record.setClientId(clientId);
        record.setName(originalName);
        record.setFileType(detectFileType(ext));
        record.setFormat(ext.isEmpty() ? "UNKNOWN" : ext.toUpperCase());
        record.setSizeBytes(file.getSize());
        record.setFilePath(dest.toString());
        record.setCreatedAt(Instant.now());
        return fileRepo.save(record);
    }

    private MediaStorageFile.FileType detectFileType(String ext) {
        switch (ext) {
            case "mp4": case "mov": case "avi": case "mkv":
            case "wmv": case "flv": case "webm": case "m4v": return MediaStorageFile.FileType.VIDEO;
            case "mp3": case "wav": case "aac": case "flac":
            case "ogg": case "m4a":                          return MediaStorageFile.FileType.AUDIO;
            case "jpg": case "jpeg": case "png": case "gif":
            case "webp": case "bmp":                         return MediaStorageFile.FileType.IMAGE;
            case "m3u8": case "ts":                          return MediaStorageFile.FileType.HLS;
            default:                                         return MediaStorageFile.FileType.VIDEO;
        }
    }

    /** The /media/** URL a stored file is served at, or null when it is outside the storage dir. */
    public String publicUrl(MediaStorageFile f) {
        if (f.getFilePath() == null || f.getFilePath().isBlank()) return null;
        Path base = Paths.get(storageBaseDir).toAbsolutePath().normalize();
        Path file = Paths.get(f.getFilePath()).toAbsolutePath().normalize();
        if (!file.startsWith(base) || file.equals(base)) return null;
        StringBuilder url = new StringBuilder("/media");
        for (Path part : base.relativize(file)) {
            url.append('/').append(java.net.URLEncoder.encode(part.toString(), java.nio.charset.StandardCharsets.UTF_8)
                    .replace("+", "%20"));
        }
        return url.toString();
    }

    public long totalStorageBytes(Long clientId) {
        return fileRepo.totalStorageByClientId(clientId);
    }

    public MediaOpsOverviewDto buildOverview(Long clientId) {
        MediaOpsOverviewDto dto = new MediaOpsOverviewDto();
        dto.setLiveStreams(streamRepo.findByClientIdAndStatus(clientId, MediaStream.StreamStatus.LIVE).size());
        dto.setProcessingJobs(jobRepo.countByClientIdAndStatus(clientId, TranscodeJob.JobStatus.PROCESSING));
        dto.setQueuedJobs(jobRepo.countByClientIdAndStatus(clientId, TranscodeJob.JobStatus.QUEUED));
        dto.setCompletedJobs(jobRepo.countByClientIdAndStatus(clientId, TranscodeJob.JobStatus.COMPLETED));
        dto.setFailedJobs(jobRepo.countByClientIdAndStatus(clientId, TranscodeJob.JobStatus.FAILED));
        long viewers = streamRepo.findByClientIdAndStatus(clientId, MediaStream.StreamStatus.LIVE)
                .stream().mapToLong(MediaStream::getViewers).sum();
        dto.setTotalViewers(viewers);
        dto.setStorageUsedBytes(fileRepo.totalStorageByClientId(clientId));
        BigDecimal savings = jobRepo.totalSavingsByClientId(clientId);
        dto.setTotalSavedVsAws(savings != null ? savings : BigDecimal.ZERO);
        return dto;
    }
}
