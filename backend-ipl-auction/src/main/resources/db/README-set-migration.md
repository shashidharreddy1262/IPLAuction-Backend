# Player set_id migration (marquee → set1, set2, set3)

## Backend changes

- **`players.set_id`**  
  Use values like `"set1"`, `"set2"`, `"set3"` instead of `"marquee"`.

- **`players.set_number`** (new column)  
  Integer 1, 2, 3 for ordering and display.  
  Populate when inserting/updating players so that `set_id = 'set1'` ⇒ `set_number = 1`, etc.

## Migrating existing data

1. Start the app once so Hibernate adds the `set_number` column (with `spring.jpa.hibernate.ddl-auto=update`).
2. Run the SQL script (e.g. in MySQL Workbench or your DB client):

   `src/main/resources/db/migrate-set-id-to-set1-set2.sql`

   This updates rows where `set_id = 'marquee'` to `set_id = 'set1'`, `set_number = 1`.

## New data format (sample)

| set_id | set_number | name           | role    | country | base_price_cr | capped | status    |
|--------|------------|----------------|---------|---------|---------------|--------|-----------|
| set1   | 1          | Virat Kohli    | Batter  | India   | 2             | true   | AVAILABLE |
| set1   | 1          | Rohit Sharma   | Batter  | India   | 2             | true   | AVAILABLE |
| set2   | 2          | Jos Buttler    | Wicket Keeper | England | 2  | true   | AVAILABLE |

## API response

`GET /api/players` and room state now include for each player:

- **setId**: `"set1"`, `"set2"`, `"set3"`
- **setNumber**: `1`, `2`, `3` (use for sorting)

Frontend can group or sort by `setNumber` and display `setId` as the set label.
