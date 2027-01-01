-- For manually managed MySQL databases. Apply once after auction-season.sql.
CREATE TABLE booster_plays (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    team_id BIGINT NOT NULL,
    week_start DATE NOT NULL,
    card VARCHAR(24) NOT NULL,
    effective_at DATETIME(6) NOT NULL,
    CONSTRAINT booster_team_card UNIQUE (team_id, card),
    CONSTRAINT booster_team_week UNIQUE (team_id, week_start)
);

ALTER TABLE team_players ADD COLUMN player_country VARCHAR(255) NULL;
ALTER TABLE player_replacements ADD COLUMN outgoing_country VARCHAR(255) NULL;
