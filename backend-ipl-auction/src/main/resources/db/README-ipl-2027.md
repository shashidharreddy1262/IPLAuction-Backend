# IPL 2027 auction catalog

The December 16, 2026 post-auction roster has 249 players. Mumbai Indians have 24, and each other team has 25. The first 24 app sets have ten players each. Set 25 has nine. The order and groups are custom to this auction.

## Import into another database

1. Use the updated backend with Hibernate schema update enabled. For a manually managed schema, run `ipl-2027-schema.sql` once on the existing `players` table if the three catalog columns are absent.
2. Check `SELECT COUNT(*) FROM players WHERE season = 2027;`. Skip the import if the 249 players are already present. Investigate a partial import before continuing.
3. Run `ipl-2027-players.sql` once in the selected schema. The single InnoDB insert fails on any duplicate ID. It never updates existing players or rooms.
4. Restart any server still running the previous code before creating a new room. Verify `GET /api/players` returns 249 players. The app uses the latest catalog year for new auctions. Existing rooms restore their own player IDs.

```sql
SELECT set_number, set_contains, COUNT(*) AS players_in_set
FROM players WHERE season = 2027
GROUP BY set_number, set_contains ORDER BY set_number;

SELECT set_number, set_position, name, franchise, role, country, capped,
       base_price_cr, contract_price_cr
FROM players WHERE season = 2027 ORDER BY set_number, set_position;
```

## Prices and fantasy matching

Amounts are in INR crore. `contract_price_cr` holds the franchise salary or auction price, excluding franchise-level retention deductions. For 68 auction purchases, `base_price_cr` uses the published reserve. For retained and traded players, this app uses the lesser of the salary and ₹2 crore for capped players or ₹0.50 crore for uncapped players. A room's winning bids and purses remain independent.

Three player IDs came from the previously saved CricketData scorecard. The others use stable local IDs starting with `ipl27-`. Before scoring a live IPL match, map CricketData IDs to those local IDs as described in [FANTASY.md](../../../../FANTASY.md). Avoid changing an ID once a room has used it.

## Sources

- The [IPL team totals](https://www.iplt20.com/auction/2027/teams) and [auction results](https://www.iplt20.com/auction/2027/sold) establish the final counts, purchases and reserve prices.
- The [retention list](https://www.iplt20.com/cms/files/jot2qw8s50z1/1YiPT45UgZ1olwgjsAjlG4/923c2a85f32a8e6b054a4b553ed98fe0/TATA_IPL_2027_-_Retained_Player_List.pdf) and [Brar–Shedge trade](https://www.iplt20.com/news/article/pbks-gt-complete-player-trade-involving-suryansh-shedge-and-gurnoor-brar) give salary and trade details.
- The [updated auction list](https://www.iplt20.com/cms/files/jot2qw8s50z1/1C2rzkzPKzoAooxX6DUxJ2/b633d1609992f6d5e4b1ba340ecf1be2/TATA_IPL_2027_Auction_List_16th_December.pdf), [CricRoster](https://cricroster.com/ipl-2027-all-team-squads/) and [Cricket Mock Auction](https://cricketmockauction.in/teams) were used to cross-check roles and squads. Some players qualify for multiple roles. Each appears once.
