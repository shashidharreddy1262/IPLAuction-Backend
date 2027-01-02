-- Hibernate update creates this table automatically. Use this for manually managed MySQL.
-- Existing dates are read from rooms and copied when the auctioneer adds another window.
CREATE TABLE IF NOT EXISTS room_trade_windows (
    room_id BIGINT NOT NULL,
    window_index INT NOT NULL,
    opens_at DATETIME(6) NOT NULL,
    closes_at DATETIME(6) NOT NULL,
    PRIMARY KEY (room_id, window_index),
    FOREIGN KEY (room_id) REFERENCES rooms(id) ON DELETE CASCADE
);
