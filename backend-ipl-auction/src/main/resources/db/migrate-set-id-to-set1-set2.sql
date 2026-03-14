-- Migrate players.set_id from legacy values (e.g. 'marquee') to numeric format: set1, set2, set3
-- Run this after the application has added the set_number column (e.g. after first start with ddl-auto=update).

-- If your DB has 'marquee' or similar, map to set1 with set_number = 1
UPDATE players SET set_id = 'set1', set_number = 1 WHERE set_id = 'marquee' OR set_id IS NULL;

-- Optional: map other known legacy values
-- UPDATE players SET set_id = 'set2', set_number = 2 WHERE set_id = 'some_other_legacy';
-- UPDATE players SET set_id = 'set3', set_number = 3 WHERE set_id = 'yet_another';

-- Ensure any remaining rows have set_number set from set_id (e.g. set2 -> 2)
UPDATE players SET set_number = 2 WHERE set_id = 'set2' AND (set_number IS NULL OR set_number <> 2);
UPDATE players SET set_number = 3 WHERE set_id = 'set3' AND (set_number IS NULL OR set_number <> 3);
