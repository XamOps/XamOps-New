package com.xammer.mediaops.service;

import com.xammer.mediaops.domain.TranscodeBatch;
import com.xammer.mediaops.domain.TranscodeJob;
import com.xammer.mediaops.dto.BatchRequest;
import com.xammer.mediaops.dto.TranscodeJobRequest;
import com.xammer.mediaops.repository.TranscodeBatchRepository;
import com.xammer.mediaops.repository.TranscodeJobRepository;
import com.xammer.mediaops.validation.TranscodeJobValidator;
import com.xammer.mediaops.validation.ValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** MO-TR-10: batch jobs get the checks a single job gets, and a bad job creates nothing. */
class BatchServiceValidationTest {

    private TranscodeBatchRepository batchRepo;
    private TranscodeJobService jobService;
    private UserS3Service userS3;
    private BatchService service;

    @BeforeEach
    void setUp() {
        batchRepo = mock(TranscodeBatchRepository.class);
        jobService = mock(TranscodeJobService.class);
        userS3 = mock(UserS3Service.class);
        service = new BatchService(batchRepo, mock(TranscodeJobRepository.class), jobService,
                new TranscodeJobValidator(), userS3, mock(AccountS3Service.class));
        when(batchRepo.save(any())).thenAnswer(inv -> {
            TranscodeBatch b = inv.getArgument(0);
            b.setId(1L);
            return b;
        });
        TranscodeJob job = new TranscodeJob();
        job.setId(10L);
        when(jobService.createJob(anyLong(), any())).thenReturn(job);
    }

    private static TranscodeJobRequest job(String url) {
        TranscodeJobRequest r = new TranscodeJobRequest();
        r.setSourceUrl(url);
        return r;
    }

    private static BatchRequest batch(TranscodeJobRequest shared, TranscodeJobRequest... jobs) {
        BatchRequest b = new BatchRequest();
        b.setName("b");
        b.setJobs(new ArrayList<>(List.of(jobs)));
        b.setSharedConfig(shared);
        return b;
    }

    @Test
    void metadataUrlInAnyJobRejectsTheWholeBatch() {
        ValidationException e = assertThrows(ValidationException.class, () -> service.createBatch(1L,
                batch(null, job("s3://bucket/a.mp4"), job("http://169.254.169.254/latest/meta-data/"))));
        assertEquals("invalid-url", e.getErrorCode());
        assertTrue(e.getMessage().startsWith("Job 2: "));
        verify(batchRepo, never()).save(any());
        verify(jobService, never()).createJob(anyLong(), any());
    }

    @Test
    void customFfmpegParamsFromSharedConfigAreAllowListed() {
        TranscodeJobRequest shared = new TranscodeJobRequest();
        shared.setCustomFfmpegParams("-i /etc/passwd");
        ValidationException e = assertThrows(ValidationException.class,
                () -> service.createBatch(1L, batch(shared, job("s3://bucket/a.mp4"))));
        assertEquals("parameter-validation-failed", e.getErrorCode());
        verify(batchRepo, never()).save(any());
    }

    @Test
    void anotherClientsOutputDestinationIsRejected() {
        TranscodeJobRequest r = job("s3://bucket/a.mp4");
        r.setOutputS3ConfigId(5L);
        doThrow(new NoSuchElementException()).when(userS3).verifyWritable(5L, 1L);
        ValidationException e = assertThrows(ValidationException.class,
                () -> service.createBatch(1L, batch(null, r)));
        assertEquals("output-destination-not-found", e.getErrorCode());
    }

    @Test
    void validBatchIsCreatedAndQueued() {
        service.createBatch(1L, batch(null, job("s3://bucket/a.mp4"), job("s3://bucket/b.mp4")));
        verify(jobService, org.mockito.Mockito.times(2)).processJobAsync(10L);
    }
}
