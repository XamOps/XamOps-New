-- XamPulse: who each alert emails. A JSON list of team user ids and other addresses, encrypted like xp_channel.config_enc
-- (the application's encrypted-string converter). NULL keeps the alert on the account's alert email (its first email
-- channel), so every existing rule and built-in alert behaves as before.
ALTER TABLE xp_alert_rule ADD COLUMN IF NOT EXISTS email_recipients_enc TEXT;
ALTER TABLE xp_predefined_alert_setting ADD COLUMN IF NOT EXISTS email_recipients_enc TEXT;
