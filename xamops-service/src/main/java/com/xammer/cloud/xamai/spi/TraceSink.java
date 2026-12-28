package com.xammer.cloud.xamai.spi;

/**
 * Where a finished answer is reported so it can be tracked in an observability product. Optional: with no sink
 * configured XamAI runs the same and nothing leaves XamOps.
 *
 * <p>Called on the thread that produced the answer, so an implementation must return quickly and must never throw:
 * hand the record to its own queue and swallow errors. A slow or broken sink must not slow down or fail an answer.
 */
public interface TraceSink {

    void record(AnswerRecord record);
}
