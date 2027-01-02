-- XamAI chat: saved conversations (private to their user) and one row per question, which is also the audit record
-- of who asked what about which accounts and which tools ran. Old chats are purged after xamai.chat.retention-days.
CREATE TABLE IF NOT EXISTS xamai_conversation (
    id          VARCHAR(36)  PRIMARY KEY,
    client_id   BIGINT       NOT NULL,
    user_id     BIGINT       NOT NULL,
    title       VARCHAR(120) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_xamai_conversation_owner ON xamai_conversation (client_id, user_id, updated_at);

CREATE TABLE IF NOT EXISTS xamai_chat_turn (
    id               BIGSERIAL     PRIMARY KEY,
    conversation_id  VARCHAR(36)   NOT NULL,
    client_id        BIGINT        NOT NULL,
    user_id          BIGINT        NOT NULL,
    question         TEXT          NOT NULL,
    page_context     VARCHAR(160),
    account_ids      VARCHAR(512),
    answer           TEXT,
    outcome          VARCHAR(16)   NOT NULL,
    details_json     TEXT,
    tools            VARCHAR(1024),
    input_tokens     INTEGER,
    output_tokens    INTEGER,
    latency_ms       BIGINT,
    feedback         VARCHAR(8),
    feedback_note    VARCHAR(1000),
    created_at       TIMESTAMPTZ   NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_xamai_chat_turn_conversation ON xamai_chat_turn (conversation_id, id);
CREATE INDEX IF NOT EXISTS idx_xamai_chat_turn_client ON xamai_chat_turn (client_id, created_at);
