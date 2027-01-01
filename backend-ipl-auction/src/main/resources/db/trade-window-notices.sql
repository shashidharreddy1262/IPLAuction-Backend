-- For manually managed MySQL schemas. Hibernate update creates this table automatically.
CREATE TABLE IF NOT EXISTS trade_window_notices (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    team_id BIGINT NOT NULL,
    opens_at DATETIME(6) NOT NULL,
    closes_at DATETIME(6) NOT NULL,
    next_attempt_at DATETIME(6) NULL,
    sent_at DATETIME(6) NULL,
    CONSTRAINT trade_notice_team_open UNIQUE (team_id, opens_at),
    INDEX trade_notice_due (next_attempt_at, closes_at)
);
