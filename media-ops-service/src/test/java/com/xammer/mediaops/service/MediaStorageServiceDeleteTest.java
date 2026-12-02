package com.xammer.mediaops.service;

import com.xammer.mediaops.domain.MediaStorageFile;
import com.xammer.mediaops.domain.TranscodeJob;
import com.xammer.mediaops.repository.MediaStorageFileRepository;
import com.xammer.mediaops.repository.MediaStreamRepository;
import com.xammer.mediaops.repository.TranscodeJobRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** MO-ST-2: deleting a Media Storage file must remove its bytes, not only the row. */
class MediaStorageServiceDeleteTest {

    @TempDir Path tmp;
    private Path base;
    private MediaStorageFileRepository fileRepo;
    private TranscodeJobRepository jobRepo;
    private MediaStorageService service;

    @BeforeEach
    void setUp() throws Exception {
        base = Files.createDirectories(tmp.resolve("media"));
        fileRepo = mock(MediaStorageFileRepository.class);
        jobRepo = mock(TranscodeJobRepository.class);
        service = new MediaStorageService(fileRepo, jobRepo, mock(MediaStreamRepository.class));
        ReflectionTestUtils.setField(service, "storageBaseDir", base.toString());
    }

    private MediaStorageFile row(Path path, Long jobId) {
        MediaStorageFile f = new MediaStorageFile();
        f.setClientId(1L);
        f.setFilePath(path.toString());
        f.setJobId(jobId);
        when(fileRepo.findByIdAndClientId(5L, 1L)).thenReturn(Optional.of(f));
        return f;
    }

    @Test
    void uploadedFileIsRemovedFromDisk() throws Exception {
        Path upload = Files.writeString(Files.createDirectories(base.resolve("client_1")).resolve("a.mp4"), "x");
        row(upload, null);

        assertTrue(service.deleteFile(5L, 1L));
        verify(fileRepo).deleteByIdAndClientId(5L, 1L);
        assertFalse(Files.exists(upload));
    }

    @Test
    void transcodeOutputRemovesTheManifestAndItsSegments() throws Exception {
        Path dir = Files.createDirectories(base.resolve("jobs").resolve("7"));
        Path manifest = Files.writeString(dir.resolve("master.m3u8"), "#EXTM3U");
        Files.writeString(Files.createDirectories(dir.resolve("720p")).resolve("seg0.ts"), "ts");
        row(manifest, 7L);
        TranscodeJob job = new TranscodeJob();
        job.setOutputPath(dir.toString());
        when(jobRepo.findById(7L)).thenReturn(Optional.of(job));

        assertTrue(service.deleteFile(5L, 1L));
        assertFalse(Files.exists(dir));
        assertTrue(Files.exists(base), "the storage root itself is never removed");
    }

    @Test
    void aPathOutsideTheStorageDirectoryIsNotTouched() throws Exception {
        Path outside = Files.writeString(tmp.resolve("elsewhere.mp4"), "keep");
        row(outside, null);

        assertTrue(service.deleteFile(5L, 1L));
        assertTrue(Files.exists(outside));
    }

    /** MO-ST-3: the served URL comes from the real storage directory, whatever it is named. */
    @Test
    void publicUrlIsRelativeToTheStorageDirectory() {
        MediaStorageFile f = new MediaStorageFile();
        f.setFilePath(base.resolve("client_1").resolve("1 a.mp4").toString());
        org.junit.jupiter.api.Assertions.assertEquals("/media/client_1/1%20a.mp4", service.publicUrl(f));
        f.setFilePath(tmp.resolve("elsewhere.mp4").toString());
        org.junit.jupiter.api.Assertions.assertNull(service.publicUrl(f));
    }

    @Test
    void unknownFileDeletesNothing() {
        when(fileRepo.findByIdAndClientId(anyLong(), anyLong())).thenReturn(Optional.empty());
        assertFalse(service.deleteFile(5L, 1L));
        verify(fileRepo, never()).deleteByIdAndClientId(anyLong(), anyLong());
    }
}
