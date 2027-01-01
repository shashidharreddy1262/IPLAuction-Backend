-- Manually managed MySQL only. Apply once after booster-cards.sql.
CREATE TABLE room_fixtures (
    room_id BIGINT NOT NULL,
    match_number INT NOT NULL,
    season INT NOT NULL,
    stage VARCHAR(24) NOT NULL,
    team_one VARCHAR(4) NOT NULL,
    team_two VARCHAR(4) NOT NULL,
    starts_at_ist DATETIME(6) NOT NULL,
    venue VARCHAR(100) NOT NULL,
    PRIMARY KEY (room_id, match_number),
    CONSTRAINT room_fixtures_room FOREIGN KEY (room_id) REFERENCES rooms(id)
);

-- Old weekly reservations have no selected fixture. Keep them until their owner chooses a match.
ALTER TABLE booster_plays
    ADD COLUMN match_number INT NULL,
    ADD COLUMN match_starts_at DATETIME(6) NULL;
