-- Only needed for manually managed databases. An empty set of overrides uses league defaults.
CREATE TABLE IF NOT EXISTS room_fantasy_rules (
    room_id BIGINT NOT NULL,
    rule_key VARCHAR(48) NOT NULL,
    rule_value INT NOT NULL,
    PRIMARY KEY (room_id, rule_key),
    FOREIGN KEY (room_id) REFERENCES rooms(id) ON DELETE CASCADE
);
