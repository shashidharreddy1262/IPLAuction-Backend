-- For manually managed MySQL schemas only. Apply once after trading.sql.
ALTER TABLE room_state ADD COLUMN player_overrides JSON NULL;

CREATE TABLE auction_bids (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    room_code VARCHAR(255) NOT NULL,
    team_id BIGINT NOT NULL,
    player_id VARCHAR(50) NOT NULL,
    player_name VARCHAR(255) NOT NULL,
    amount_cr DOUBLE NOT NULL,
    INDEX bid_room (room_code, id)
);

CREATE TABLE weekly_picks (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    team_id BIGINT NOT NULL,
    week_start DATE NOT NULL,
    captain_id VARCHAR(50) NOT NULL,
    vice_captain_id VARCHAR(50) NOT NULL,
    effective_at DATETIME(6) NOT NULL,
    INDEX pick_team_week (team_id, week_start, effective_at)
);

CREATE TABLE player_replacements (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    room_code VARCHAR(255) NOT NULL,
    team_id BIGINT NOT NULL,
    outgoing_id VARCHAR(50) NOT NULL,
    outgoing_name VARCHAR(255) NOT NULL,
    incoming_id VARCHAR(50) NOT NULL,
    changed_at DATETIME(6) NOT NULL,
    INDEX replacement_room (room_code)
);
