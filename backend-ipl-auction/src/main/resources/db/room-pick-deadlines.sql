-- For manually managed MySQL schemas. Null keeps the one-hour default.
ALTER TABLE rooms
    ADD COLUMN captain_lock_minutes INT NULL,
    ADD COLUMN booster_lock_minutes INT NULL;
