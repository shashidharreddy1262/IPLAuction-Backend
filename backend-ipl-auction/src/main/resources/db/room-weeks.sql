-- For manually managed MySQL schemas. Hibernate update creates this table automatically.
CREATE TABLE IF NOT EXISTS room_weeks (
    room_id BIGINT NOT NULL,
    week_index INT NOT NULL,
    starts_on DATE NOT NULL,
    ends_on DATE NOT NULL,
    playoffs BOOLEAN NOT NULL,
    PRIMARY KEY (room_id, week_index),
    FOREIGN KEY (room_id) REFERENCES rooms(id) ON DELETE CASCADE
);
