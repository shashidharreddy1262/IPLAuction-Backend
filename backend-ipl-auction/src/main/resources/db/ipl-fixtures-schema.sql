-- MySQL, for deployments without Hibernate schema updates.
CREATE TABLE IF NOT EXISTS ipl_fixtures (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    season INT NOT NULL,
    match_number INT NOT NULL,
    stage VARCHAR(24) NOT NULL,
    team_one VARCHAR(4) NOT NULL,
    team_two VARCHAR(4) NOT NULL,
    starts_at_ist DATETIME(6) NOT NULL,
    venue VARCHAR(100) NOT NULL,
    is_dummy BIT(1) NOT NULL,
    CONSTRAINT fixture_season_match UNIQUE (season, match_number)
);
