-- XamAI SRE: where the model ran and what the investigation cost (runtime, model calls, tokens, latency, response ids).
ALTER TABLE xamai_investigation ADD COLUMN IF NOT EXISTS trace_json TEXT;
