-- For manually managed MySQL schemas only. Apply once before starting the upgraded backend.
ALTER TABLE team_players ADD COLUMN original_team_id BIGINT NULL;

CREATE TABLE trade_offers (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    room_code VARCHAR(255) NOT NULL,
    sender_id BIGINT NOT NULL,
    recipient_id BIGINT NOT NULL,
    offered_player_id VARCHAR(50) NOT NULL,
    requested_player_id VARCHAR(50) NOT NULL,
    status ENUM('PENDING','ACCEPTED','DECLINED','WITHDRAWN','EXPIRED') NOT NULL,
    created_at DATETIME(6) NOT NULL,
    decided_at DATETIME(6),
    INDEX trade_room (room_code, status)
);
