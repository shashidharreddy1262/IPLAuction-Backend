-- For manually managed MySQL schemas only. Apply once after trading.sql.
-- Hibernate ddl-auto=update adds these columns and the index on startup.
ALTER TABLE rooms
    ADD COLUMN min_players_per_team INT NULL,
    ADD COLUMN midseason_opened_at DATETIME(6) NULL;

ALTER TABLE trade_offers
    ADD COLUMN offered_player_ids JSON NULL,
    ADD COLUMN requested_player_ids JSON NULL,
    ADD COLUMN votes JSON NULL,
    ADD COLUMN automatic_approvals INT NULL,
    ADD COLUMN deadline DATETIME(6) NULL,
    ADD INDEX trade_deadline (status, deadline);
