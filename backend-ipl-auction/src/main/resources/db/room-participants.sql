-- For manually managed MySQL schemas only. Hibernate update adds this column automatically.
ALTER TABLE rooms ADD COLUMN participant_count INT NULL;
