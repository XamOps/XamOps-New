-- Ticket calls: remember on the server which missed calls a user has cleared.
--
-- Until now the server had no "seen" state for a missed call, so /calls/missed
-- returned every MISSED row a user ever had and the browser hid cleared ones with
-- a list of ids in localStorage. That list was capped at 500 entries; once a user
-- passed 500 missed calls the oldest dismissals fell off the end and those calls
-- reappeared on every reload, however many times "Clear all" was pressed. The
-- list was also per browser, so another device or tab showed everything again.
--
-- dismissed_at is NULL while a missed call is still waiting to be seen, and set
-- when the user dismisses it or clears the list. The missed-call feed only returns
-- rows where it is NULL.
ALTER TABLE call_participant
    ADD COLUMN IF NOT EXISTS dismissed_at TIMESTAMP;

-- Existing rows: the server cannot know which of these the user already cleared
-- in their browser, and without this every historical missed call would land back
-- on the bell at once after the release. Treat everything missed before this
-- migration as seen; only calls missed from now on show up.
UPDATE call_participant
   SET dismissed_at = CURRENT_TIMESTAMP
 WHERE outcome = 'MISSED'
   AND dismissed_at IS NULL;

-- Drives the missed-call feed: one user's MISSED rows that are still unseen,
-- newest first. Partial, so it stays small however much call history builds up.
CREATE INDEX IF NOT EXISTS idx_call_participant_missed_unseen
    ON call_participant (user_id, id DESC)
    WHERE outcome = 'MISSED' AND dismissed_at IS NULL;

COMMENT ON COLUMN call_participant.dismissed_at IS
    'When the user cleared this missed call from their bell; NULL means still unseen';
