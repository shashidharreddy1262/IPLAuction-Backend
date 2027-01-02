# Pausing and rejoining an auction

Deploy the backend and React client together. Use HTTPS in deployment. Keep each room on one server instance because live sessions and room locks are process-local.

## Google Sign-In

1. Select or create a project in [Google Cloud](https://console.cloud.google.com/). Under **Google Auth Platform**, set up the app name, support email and audience. Choose **External** for friends with personal Google accounts.
2. Open [Clients](https://console.cloud.google.com/auth/clients), choose **Create client**, then **Web application**. Add `http://localhost` and `http://localhost:5173` as authorized JavaScript origins. This app uses the Google Identity Services popup with a JavaScript callback. Leave redirect URIs empty.
3. Copy the public client ID ending in `.apps.googleusercontent.com`. Set `GOOGLE_CLIENT_ID` in the backend run configuration or put `auction.google-client-id=YOUR_WEB_CLIENT_ID` in the ignored `config/application.properties`. No client secret is needed. Restart Spring Boot, run the React app at `http://localhost:5173` and refresh the page. Room entry requires a configured client ID.
4. For deployment, add the exact HTTPS frontend origin in Google Cloud and set `FRONTEND_ORIGIN` to it. Use the same site for the frontend, backend and WebSocket endpoint so the browser sends the HTTP-only session cookie. Configure secure cookies for HTTPS. See [Google's setup instructions](https://developers.google.com/identity/gsi/web/guides/get-google-api-clientid).

## Enter and return to a room

1. Choose a league under **Available leagues**, then **Enter the auction room**. You can explore **Create room** and **Join room** on `/auction` before signing in with Google. Sign in to submit. You can host or play in many rooms. Each room allows one seat per account and email, including the auctioneer.
2. In **Create room**, confirm the league and enter your auctioneer name. Set **Participants** to the number of team owners (1–10), excluding yourself. Squad limits default to 20–25 for IPL and 8–18 for WPL. The default purse is ₹120 Cr. Share the room ID or link.
3. Participants choose **Join room** and enter a team name and room ID. A shared link fills in the room ID. The room determines the league for every participant. Email updates are optional for either role.
4. **Start the auction** becomes available once every team has registered. Only the auctioneer can start. A returning owner keeps their existing seat, even in a full room. The registration count includes disconnected teams. The minimum squad size and purse checks still apply.
5. Choose **Pause auction** to stop bids. Closing a tab leaves the auction status unchanged. The server saves accepted actions, including the current player, leading bid, squads, budgets and remaining pool. A running room can still receive bids while the auctioneer is away.
6. Sign in with the same Google account on any device. In **My rooms**, auctioneers choose **Resume** and participants choose **Join**. Only the auctioneer can resume a paused auction. Close the previous tab first. After a network failure, allow time for the previous connection to expire.
7. Finish the active lot and meet each squad minimum before choosing **End auction**. This action is final and returns everyone home. Choose **Leaderboard** or **Team management** to open a separate entry page with the room ID filled in. To return later, enter the ID on that page or select a completed room under **My rooms**.
8. After the auction, the auctioneer opens **Team management → Trading window** and sets the dates in IST. Use **Add another window** for each additional date range, then **Publish trading dates**. Published dates are final. Choose **Add trading window** to schedule more at any time.


## Upgrading existing rooms

The room creation request to `POST /api/auth/rooms` and live auction state include `participantCount`. The server restores this count on restart. Rooms without a configured count retain the previous rule allowing a start with 1–10 registered teams.

Existing Google-linked seats continue to work. Private rejoin codes and team resets have been retired. Legacy seats without a Google subject cannot sign in to control a team or auction. A name, contact email or room ID alone does not establish ownership. Room results remain readable. The upgrade leaves obsolete code-hash columns untouched.

Hibernate schema update adds the new columns at startup. On a manually managed MySQL database, apply only missing columns.

```sql
ALTER TABLE rooms ADD COLUMN league VARCHAR(8) NULL;
ALTER TABLE rooms ADD COLUMN participant_count INT NULL;
ALTER TABLE rooms ADD COLUMN auctioneer_name VARCHAR(100);
ALTER TABLE rooms ADD COLUMN auctioneer_email VARCHAR(254);
ALTER TABLE rooms ADD COLUMN auctioneer_google_subject VARCHAR(255);
ALTER TABLE rooms ADD COLUMN auctioneer_google_email VARCHAR(254);
ALTER TABLE rooms ADD COLUMN trade_opens_at DATETIME(6);
ALTER TABLE rooms ADD COLUMN trade_closes_at DATETIME(6);
ALTER TABLE rooms ADD COLUMN second_trade_opens_at DATETIME(6);
ALTER TABLE rooms ADD COLUMN second_trade_closes_at DATETIME(6);
ALTER TABLE rooms ADD COLUMN trade_setup_pending BIT(1) NULL;
ALTER TABLE teams ADD COLUMN leaderboard_email VARCHAR(254);
ALTER TABLE teams ADD COLUMN google_subject VARCHAR(255);
ALTER TABLE teams ADD COLUMN google_email VARCHAR(254);
ALTER TABLE room_state ADD COLUMN reauction_player_ids TEXT;
```

## Client contract

- Use credentials with `GET /api/auth/session`. It returns 204 when Google is unconfigured, a public client ID and nonce before sign-in, or the current account and memberships. POST the credential to `/api/auth/google`. The backend verifies the signature, issuer, audience, expiration, verified email and nonce. Sign in again after server restart or session expiry.
- Send the session cookie and `X-Auction-Session` header for `POST /api/auth/rooms` and `POST /api/auth/logout`. The old unauthenticated `POST /api/rooms` returns 401. Keep credentials, email and session keys out of URLs, public topics and logs.
- `GET /api/players/leagues` lists each league, latest season and available player count. `GET /api/players?league=WPL` reads `wpl_players`. It must contain the same auction columns as `players`. Additional columns such as `category` are ignored. A missing or empty WPL catalog prevents WPL room creation.
- Send `league` as `IPL` or `WPL`. Omitting it selects IPL. Existing rooms with no league also use IPL. Memberships, auction state and results carry the room’s league. Restoring a room reads the original player IDs from that league even after a season change.
- Room creation returns a plain room ID. Omit `auctioneerEmail` to skip leaderboard email. Schedule trading separately after the auction.

```json
{
  "league": "IPL",
  "auctioneerName": "Host",
  "minPlayersPerTeam": 20,
  "maxPlayersPerTeam": 25,
  "budgetCrPerTeam": 120
}
```

- Subscribe to `/topic/room/{roomId}/state`, `/user/queue/joined` and `/user/queue/errors`. Send `displayName`, `role` and `sessionKey` to `/app/rooms/{roomId}/join` using the same browser session. Participants can supply their verified `email` for updates. Wait for the joined reply with `teamId` before enabling controls.
- `OCCUPIED` indicates another active tab. Live entry into a completed room returns `ENDED`. Send `results: true` only for an existing seat in a completed room.
- Send `start` with `{}`, `pause` or `resume` under `/app/rooms/{roomId}/`. Both limits come from room creation. Only running auctions accept bids. Send `playerId`, `teamId` and `bidAmount` for `place-bid`.
- The room ID grants read access to public state, results and leaderboard. Team or auctioneer actions require a verified seat.

## Catalog changes after an auction

Completed rooms restore squads and winning prices from saved purchases. Missing available or unsold players are omitted from the replacement list. Booster cards and trades use the linked Google account. An unfinished bid in an older completed room does not count as a purchase.

Purchases and replacements save the franchise in `team_players.player_franchise`. On restart, older purchases recover missing franchises by player ID from the room's league catalog. The room state uses `teams[].players[].franchise` for weekly captain choices and match previews. Hibernate update adds the nullable column. For manually managed MySQL apply `src/main/resources/db/purchase-franchise.sql` once.

For an auction that has not ended, restore any missing pool or current player records under their original IDs before resuming.

## Trading windows

New rooms report `AWAITING_SETUP` until the auctioneer publishes dates. After joining the ended room with `results: true`, the auctioneer sends one or more new windows to `/app/rooms/{roomId}/schedule-trading`. Use local times in Asia/Kolkata without an offset.

```json
{
  "windows": [
    {"opensAt": "2027-03-15T09:00", "closesAt": "2027-03-27T18:00"},
    {"opensAt": "2027-04-25T19:00", "closesAt": "2027-04-25T19:30"},
    {"opensAt": "2027-05-02T10:00", "closesAt": "2027-05-03T18:00"}
  ]
}
```

Send only new windows in chronological order, even when the last window has closed. Each window must open at or after the previous closing time and close in the future after it opens. Opening is inclusive and closing is exclusive. The server validates the entire request before appending it. An invalid window rejects the batch. There is no fixed window count.

The trade board reports all published dates in `window.intervals`. The phase is `SCHEDULED` with the next `opensAt` between windows. During a window, `closesAt` is set and the phase is `FIRST_WINDOW`, `SECOND_WINDOW` or `OPEN` for later windows. After the final published window the phase is `CLOSED`. The client refreshes at the next boundary.

Hibernate update creates `room_trade_windows` at startup. For manually managed MySQL apply [room-trade-windows.sql](src/main/resources/db/room-trade-windows.sql) before starting the updated server. Deploy the backend before the frontend. Existing rooms retain their dates. When a window is appended, the server copies the original dates into the new table without sending their notifications again. Older clients can still use the original `tradeOpensAt` and `tradeClosesAt` fields and the optional `secondTradeOpensAt` and `secondTradeClosesAt` pair. Do not combine those fields with `windows`.

Publishing a window queues one opening email per participating team in the same database transaction. The header shows the next opening or active closing time. Announcements include the room link and closing time in IST. The sender uses each participant’s Google address, falling back to their saved leaderboard contact for older accounts. The leaderboard subscription checkbox applies only to match reports.

`auction.trading-email.enabled` defaults to `fantasy.email.enabled` and uses the existing SMTP credentials. The sender checks every 15 seconds and retries failed deliveries after five minutes while trading remains open. Newly published windows and manually opened legacy midseason windows queue notices. Dates published before this update are not backfilled. For manually managed MySQL schemas apply `src/main/resources/db/trade-window-notices.sql` before deployment.

For older rooms without custom dates, the server uses `ipl_fixtures` for `fantasy.season` (default 2027). Import the [test fixtures](src/main/resources/db/README-ipl-2027.md) if needed. Times use Asia/Kolkata.

- Pre-season trading opens when the auction ends and closes at 6 PM the day before match 1, March 27 for the 2027 test calendar.
- Mid-season trading requires the auctioneer to confirm match 35 has finished on the results page. The schedule only contains start times. The server accepts confirmation once, after the scheduled start of match 35 and before match 36 starts. With the dummy fixtures that interval is April 25 from 3:30 PM to 7:30 PM. Trading closes at the start of match 36.

Select one or more players from each side. Both squads must stay within room limits. There is no trade count limit. The sender may withdraw until the recipient accepts or declines. Offers without explicit acceptance expire at closing.

Acceptance starts a six-hour vote. Each other registered team gets one vote, including offline teams. The auctioneer and the two owners cannot vote. Five of eight approvals are needed in a ten-team room. A tie fails. The decision takes effect as soon as the outcome is certain. With only two teams the swap is immediate.

A vote already underway continues after closing. At six hours, each missing vote counts as approval. The server checks deadlines on every trade request and every 30 seconds, including after a restart. Settlement rechecks both rosters and transfers all players in one transaction. Competing offers involving those players expire. Purses, original auction totals and past match ownership stay intact.

### WebSocket messages

Send messages under `/app/rooms/{roomId}/` after joining. Subscribe to `/user/queue/trades` for the private board. The public `/topic/room/{roomId}/trades` signal requests a refresh. The board includes the window, eligible and required vote counts, visible offers, deadlines, vote totals and the caller’s vote. An open offer has status `PENDING`. Its `voting` flag distinguishes a ballot from a private proposal.

| Destination | Payload |
| --- | --- |
| `trades` | `{}` |
| `schedule-trading` | Schedule above, from the auctioneer after the auction ends |
| `open-midseason` | `{}` from the auctioneer for legacy fixture-based rooms |
| `trade-offer` | `{"recipientId":2,"offeredPlayerIds":["p1"],"requestedPlayerIds":["p2","p3"]}` |
| `trade-decision` | `{"offerId":42,"action":"ACCEPT"}` with `ACCEPT`, `DECLINE`, `WITHDRAW`, `APPROVE` or `REJECT` |

Hibernate schema update adds the columns on startup. For manual MySQL deployments, use `src/main/resources/db/trading.sql` if the original trading tables are missing, then apply `trade-voting.sql` once. Previous one-for-one deals still use their original player IDs.

## Player changes

The auctioneer can open **Manage player sets** before starting. Add a player, edit a name or set, replace a withdrawal, or remove a player. Each change belongs to the current room. Other rooms and the shared players table keep their original catalog.

After the auction ends, the auctioneer opens **Manage players** and chooses **Replace a squad player**. Select a team and player, then choose an unowned player or enter a new one. For a new player, enter their base price. The replacement keeps the squad slot and the original final bid. The purse stays unchanged. Pending trades for the outgoing player expire. Owners should review affected weekly picks.

Send the following fields to `/app/rooms/{roomId}/manage-player`. Subscribe to `/user/queue/players` for confirmation, `/user/queue/errors` for failures and the normal room state topic for updates.

| Action | Required fields |
| --- | --- |
| ADD | player |
| EDIT | outgoingId and player. The ID is preserved. |
| REMOVE | outgoingId |
| REPLACE before start | outgoingId and player |
| REPLACE after end | teamId, outgoingId and either existingId or player |

A player needs name, role, basePriceCr and setNumber. Supply id for CricketData matching. Leaving it blank generates a local ID. Optional fields include setContains, country, capped and franchise.

## Room results

The home page links to `/leaderboard` and `/team-management`. Each page accepts a room ID or a saved room from the signed-in account. Opening a room keeps you in the selected section. Old `/results/{roomId}` links redirect according to their `view` parameter.

- **Leaderboard** at `/leaderboard/{roomId}` shows season standings and **My squad**. Expand a team, week and match for the points breakdown from `GET /api/rooms/{roomId}/leaderboard/season`. Select any squad to see its purse, spending, roster and auction bids. Role filters affect only the roster.
- **Team management** at `/team-management/{roomId}` contains **Booster cards** and **Trading window**. The auctioneer sees **Manage players** in place of **Booster cards**. Sign in with the account used in the auction. IPL rooms also show the test fixture schedule.

For a walkthrough without an account, scroll below the live bidding demo on the home page. Expand the rules, swap the sample captain and vice-captain, or try a trade vote. These examples run in the browser and leave room data unchanged.

`GET /api/rooms/{roomId}/results` returns each player's role, base price (`basePriceCr`) and final purchase price (`soldPriceCr`). The server uses room-specific prices, the opening bid or the original catalog entry for older purchases. If none exists, the base price is unknown.

Each team's `playersBidFor`, `playersBought` and `playersMissed` count distinct players at auction, even after trades and replacements. Each entry in `missedPlayers` includes `id`, `name`, `highestBidCr`, `winningBidCr` and `runnerUp`. **Missed by one bid** means this team placed the bid immediately before the sale-winning bid. **Outbid earlier** contains the remaining misses. Earlier rooms without bid history can show purchases but cannot reconstruct losing bids.

Hibernate update creates auction_bids, weekly_picks, player_replacements and the nullable room_state.player_overrides JSON column. On manually managed MySQL schemas apply `src/main/resources/db/auction-season.sql` once after the trading migration.

For single-use cards, Hibernate update creates `booster_plays` and nullable country columns on purchases and replacements. On manually managed MySQL schemas, apply `src/main/resources/db/booster-cards.sql` once after `auction-season.sql`. Deploy the backend before the updated frontend. See `FANTASY.md` for the private picks messages and scoring rules.

For room schedules and match-specific boosters, Hibernate update adds `room_fixtures`, `booster_plays.match_number` and `booster_plays.match_starts_at`. Manually managed schemas need `src/main/resources/db/room-fixtures-and-boosters.sql` once after `booster-cards.sql`. Fetch `GET /api/rooms/{roomId}/schedule` for both the schedule and card picker. A season card requires a future `matchNumber` from the chosen week. Refresh picks and fixtures when `/topic/room/{roomId}/fixtures` changes.

The schedule response includes `deadlines`. To update them, the signed-in auctioneer sends `{"captainMinutes":60,"boosterMinutes":60}` to `POST /api/rooms/{roomId}/schedule/deadlines` with the same credentials and `X-Auction-Session` header as a schedule edit. These nonnegative minute offsets apply to the week's first fixture and the card's chosen fixture respectively. Save captain picks and boosters independently so a closed captain deadline cannot block a later match. Hibernate update adds nullable `rooms.captain_lock_minutes` and `rooms.booster_lock_minutes`. Manually managed schemas need `src/main/resources/db/room-pick-deadlines.sql` once. Existing rooms default to 60 minutes for both settings.
