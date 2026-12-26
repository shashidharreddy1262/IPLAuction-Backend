# Pausing and rejoining an auction

Deploy the backend and React client together. Use HTTPS in deployment. Keep each room on one server instance because live sessions and room locks are process-local.

## How to play across days

1. Create a room. Share the public room link. Each person should save their own **Private rejoin code** somewhere safe. Anyone with a code can take over that seat.
2. Check the registered team list before choosing **Start the auction**. Starting locks the roster, even if fewer than ten teams joined. Nobody can register a new team while running, paused or ended.
3. Choose **Pause auction** to stop, including during a bid. Wait for the paused confirmation before closing tabs. **End auction** is final.
4. The auctioneer chooses **Resume room** and participants choose **Join room**. Enter the same room ID. The browser remembers the last name for each role and the code for each seat. On another device, use the original team name and enter the private code when prompted.
5. The auctioneer clicks **Resume auction**. The current player, leading team, bid, squads, budgets, unsold players and re-auction pool are restored. Closing a tab alone does not pause the room.
6. For a lost team code, verify the owner and use **Recover a team**. Share the replacement privately. This revokes the previous code and session. The first connected tab keeps control. A second tab is rejected even with a valid code. Closing a tab releases its seat without deleting its team. After a network failure allow time for the previous connection to expire.

For example, Bunty and eight friends join on day one. On day two, Bunty can join from the same browser with the original name and room ID. On a new phone, close the original tab and enter the private code when prompted. If the original code is lost, the auctioneer can select Bunty under **Recover a team**, reset access and privately send the replacement. Both the old code and the original session lose access. The team count stays at nine.

Browser storage is local to the site and browser profile. Avoid shared profiles. Clearing site data erases the codes.

## Upgrading existing rooms

With Hibernate schema updates enabled, the new columns are added on startup. For manually managed MySQL schemas, apply only missing columns before starting the new server.

```sql
ALTER TABLE rooms ADD COLUMN auctioneer_code_hash VARCHAR(64);
ALTER TABLE rooms ADD COLUMN auctioneer_name VARCHAR(100);
ALTER TABLE teams ADD COLUMN rejoin_code_hash VARCHAR(64);
ALTER TABLE room_state ADD COLUMN reauction_player_ids TEXT;
```

Rooms with an existing code but no auctioneer name reserve the name on the next authenticated auctioneer join. Older rooms with no code have no proof of ownership. A trusted database administrator must verify the auctioneer and issue the first code. In a private MySQL session, replace the room ID below. Only share the generated code if exactly one row was updated.

```sql
SET @code = LOWER(HEX(RANDOM_BYTES(16)));
UPDATE rooms SET auctioneer_code_hash = SHA2(@code, 256)
WHERE room_code = 'ROOM_ID' AND auctioneer_code_hash IS NULL;
SELECT IF(ROW_COUNT() = 1, @code, NULL) AS private_auctioneer_code;
SET @code = NULL;
```

The auctioneer can then issue team codes using **Recover a team**. For a lost auctioneer code in a new room, an administrator can rotate it using the same procedure without the null check after verifying ownership. Restart the instance to clear old sessions.

## Client contract

- POST /api/rooms accepts auctioneerName to reserve that name, keeps the room code in the response body and returns the private owner code once in X-Auctioneer-Code. Never place codes in URLs, public topics or logs.
- On every STOMP connection subscribe to /topic/room/{roomId}/state and /user/queue/{joined,errors,reset} as separate destinations. Send displayName, role and optional rejoinCode to /app/rooms/{roomId}/join. The private joined reply contains teamId and an issuedCode for new teams. Wait for confirmation before enabling controls.
- Send pause or resume under /app/rooms/{roomId}/. Only RUNNING auctions accept player actions. Send playerId, teamId and bidAmount for place-bid. Errors return privately as a message field. OCCUPIED indicates an active tab and REVOKED indicates an auctioneer reset. The reset-team-code operation accepts teamId and replies privately with teamId and code.
- GET /api/rooms/{roomId}/state and public room topics remain readable by room code. These do not grant control of a team or the auction.

## Trading after the auction

Trading opens automatically on ENDED and stays available when participants rejoin. There is no automatic deadline. Use **Join room** with the original team, or select **Rejoin for weekly picks and trades** from the results page. An auctioneer can see updated squads and recover a team code but cannot accept trades.

Sending a one-for-one offer is the sender's approval. Only the recipient can accept or decline. The sender can withdraw while pending. Approval exchanges the two team_players ownership references in one transaction and expires any competing offers involving either player. Purses and auction prices stay fixed. Results show the current squad alongside the original auction bid totals. Fantasy points follow the squad at match start.

The React client subscribes to /user/queue/trades for its team's offers and history. The public /topic/room/{roomId}/trades signal only requests a refresh. Send these STOMP messages under /app/rooms/{roomId}/ using a joined participant session.

| Destination | Payload |
| --- | --- |
| trades | {} |
| trade-offer | recipientId, offeredPlayerId, requestedPlayerId |
| trade-decision | offerId and action (ACCEPT, DECLINE or WITHDRAW) |

The normal Hibernate update adds trade_offers and the nullable team_players.original_team_id column. A null original owner means the player has never moved. For manual MySQL deployments apply the migration in src/main/resources/db/trading.sql before deploying the server.

## Player changes

The auctioneer can open **Manage player sets** before starting. Add a player, edit a name or set, replace a withdrawal, or remove a player. Each change belongs to the current room. Other rooms and the shared players table keep their original catalog.

After the auction ends, use **Replace a squad player**. Select a team and player, then choose an unowned player or enter a new one. The new player keeps the squad slot and price. The purse stays unchanged. Pending trades for the outgoing player expire. Owners should review affected weekly picks.

Send the following fields to `/app/rooms/{roomId}/manage-player`. Subscribe to `/user/queue/players` for confirmation, `/user/queue/errors` for failures and the normal room state topic for updates.

| Action | Required fields |
| --- | --- |
| ADD | player |
| EDIT | outgoingId and player. The ID is preserved. |
| REMOVE | outgoingId |
| REPLACE before start | outgoingId and player |
| REPLACE after end | teamId, outgoingId and either existingId or player |

A player needs name, role, basePriceCr and setNumber. Supply id for CricketData matching. Leaving it blank generates a local ID. Optional fields include setContains, country, capped and franchise.

## Bid summary

After the auction, `GET /api/rooms/{roomId}/results` includes playersBidFor, playersBought, playersMissed and missedPlayers per team. Each missed entry has id, name and highestBidCr. Count one player across all accepted bids and re-auctions. Results preserve the auction outcome through trades and replacements. Purchases from older auctions still count. Their losing bids were never stored.

Hibernate update creates auction_bids, weekly_picks, player_replacements and the nullable room_state.player_overrides JSON column. On manually managed MySQL schemas apply `src/main/resources/db/auction-season.sql` once after the trading migration.
