-- Manually managed MySQL only. Hibernate schema update creates this column automatically.
ALTER TABLE team_players ADD COLUMN player_franchise VARCHAR(255) NULL;
