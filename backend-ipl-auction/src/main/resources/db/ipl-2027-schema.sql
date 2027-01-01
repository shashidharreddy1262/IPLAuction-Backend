-- Manual MySQL migration only. Skip if Hibernate update has already created these columns.
ALTER TABLE players
    ADD COLUMN season INT NULL,
    ADD COLUMN set_position INT NULL,
    ADD COLUMN contract_price_cr DECIMAL(6,2) NULL;
