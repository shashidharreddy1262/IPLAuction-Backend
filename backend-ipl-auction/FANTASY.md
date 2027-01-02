# Scheduled fantasy scorecard

Run from `backend-ipl-auction/` with Java 21. The scheduler is disabled by default.
To verify the timer, scoring and mocked HTTP call without MySQL or API credits, run
`sh mvnw -Dtest=MatchSyncSchedulerTests test`.

## Try a scheduled sample

With the application's local MySQL connection configured, start the server with

```sh
FANTASY_SAMPLE_FILE=src/test/resources/aus-nz-sample.json \
FANTASY_CRON='*/15 * * * * *' sh mvnw spring-boot:run
```

Every 15 seconds the scheduler reads the partial third Test fixture and replaces
`fantasy-output/5a984dfc-39ac-4833-9d0b-5b080533c12e-sample.json`.
Expect Travis Head 58 and Matt Henry 25. The sample contains just two records.
Stop with Ctrl-C. Keep short intervals confined to sample mode.

## Fetch live data

Supply CRICKET_API_KEY through the environment. Set fantasy.sample-file to an empty
value for live calls. Check config/application.properties for local overrides.
Never combine live calls with the 15-second sample schedule.
CRICKET_MATCH_ID defaults to the third Australia–New Zealand Test UUID above.
Change it for each new fixture. Start one instance with

```sh
FANTASY_CRON='0 35 23 * * *' FANTASY_SAMPLE_FILE='' sh mvnw spring-boot:run
```

The app must be running at 11:35 PM in FANTASY_ZONE (default Asia/Kolkata).
Each trigger requests one scorecard, including for previously completed matches.
The observed cost was ten hits per request. Set FANTASY_CRON to '-' and restart
to disable. There is no automatic fixture discovery, retry or missed-run recovery.

The latest successful report is FANTASY_OUTPUT_DIR/<match-id>.json (default
directory `fantasy-output/`). Mount persistent writable storage in containers.
Check processedAt and provisional before using scores. Failures leave the previous
file intact. The report includes match data, applied rules and player totals across
innings. The global settings `fantasy.points.run`, `fantasy.points.boundary`
and `fantasy.points.wicket` supply defaults for runs, fours and bowling wickets.

## Fantasy rules by room

Open **Leaderboard → Fantasy rules** to compare the default and room values.
The room's Google-linked auctioneer can choose **Edit rules**, change points
and rate minimums, then **Save & recalculate**. **Use defaults** stages a reset
until saved. Each room has independent overrides in `room_fantasy_rules`.
Hibernate update creates the table. For manual schemas use
`src/main/resources/db/room-fantasy-rules.sql`.

The next leaderboard read recalculates past matches with saved scorecards.
New match emails use the same calculation. Editing rules does not fetch a
scorecard, resend mail, change another room or modify the saved report.
Older reports without a raw scorecard retain their saved base points.
Open **Base points** under a player to see the scoring calculation. Each item in
`contributions` contains a label, calculation and signed points. The items sum to
`basePoints` before multipliers. The aggregate `breakdown` remains available for
older clients. Winning prices are shown in the squad and auction records.

| Event | Default points |
| --- | --- |
| Named starter, once per match | +4 |
| Each run, extra per four, extra per six | +1, +2, +4 |
| Dismissed for zero as a batter, keeper or all-rounder | −2 |
| 50–99 or 100+ runs | +8 or +16 |
| Strike rate after 10 balls, bands starting at 0, 60, 80, 130, 170 | −4, −2, 0, +2, +4 |
| Bowling wicket, maiden | +25, +8 |
| 3, 4 or 5+ wickets | +4, +8, +16 |
| Economy after two overs, bands starting at 0, 6, 7, 10, 12 | +4, +2, 0, −2, −4 |
| Catch, stumping, direct run-out, shared run-out per fielder | +8, +12, +12, +6 |

The scoring reference gives ranges and leaves some bands open. These are
initial choices. Only the highest milestone and haul apply per innings.
Bowling wickets come from `w`. Economy uses legal balls, so 1.5 overs means
11 deliveries. Missing rate inputs earn no rate adjustment.

Check the first IPL response for provider IDs, dismissal codes, lineup and
fielding detail. The saved Australia–New Zealand example has no explicit
starting XI and only aggregate run-out counts. The scorer accepts named
players with IDs in `startingXI`, `playingXI` or `playing11`, or explicit
player flags. It never infers starters from batting or bowling. Direct and
shared counts use `runoutDirect` and `runoutAssist` when present. Remaining
`runout` counts earn the editable unclassified value, initially 0.
Duck penalties require a known role and an explicit dismissal. Check player ID
mappings before comparing local scores to CricketData.

`GET /api/rooms/{roomId}/fantasy-rules` returns rule definitions, value bounds
and room overrides. `POST` to the same path with the auctioneer's session cookie
and `X-Auction-Session` replaces all overrides with an object of integer values.
For example, `{"wicket":30,"minBalls":12}` customizes two settings and resets
the rest. Send `{}` to restore all defaults.

## Compare points with CricketData

Each live sync requests `match_scorecard`. Set `FANTASY_COMPARE_PROVIDER_POINTS=true`
to request `match_points` with ruleset 0 after validating the scorecard. The default
is false. In sample mode neither request runs. Only enable comparison when needed.
The free account used 10 hits per endpoint during testing, or 20 for a pair.
Check the log for the latest daily usage. If the provider reports fewer hits
remaining than the scorecard cost, the scheduler skips the second call.

In the saved JSON, `pointsComparison` joins the provider totals to local points
by player ID, before weekly multipliers. A missing provider total appears as null.
The comparison uses the common report before room-specific rules and roles.
The leaderboard and email continue using local scores. If comparison fails, the
scheduler still saves the scorecard and local scores.

To read an existing live report without scheduling calls or sending mail, run
the following from the backend directory. The command-line options also override
a local profile configured for a sample every 15 seconds.

```sh
sh mvnw spring-boot:run \
  "-Dspring-boot.run.arguments=--fantasy.sample-file= --fantasy.cron=- --fantasy.email.enabled=false"
```

## Email a match leaderboard

Restart after changing settings. The existing sample scheduler generates a
leaderboard HTML preview in fantasy-output even with delivery disabled. With no
room selected, the bundled sample assigns Head to Participant 1 and Henry to
Participant 2. Participants 3–10 tie at zero. No demo records are written to MySQL.

Configure fantasy.email.recipient in the ignored config/application.properties for sample messages only.
For Gmail set these environment variables in the local run configuration.

- MAIL_USERNAME is the sender's Gmail address.
- MAIL_APP_PASSWORD is a Google app password for that account.
- FANTASY_EMAIL_ENABLED=true enables SMTP delivery.
- FANTASY_EMAIL_SEND_SAMPLE=true also permits the labeled sample email.

For real matches, turn sample delivery off and clear fantasy.sample-file. Leave
fantasy.email.room blank to send each completed room its own match leaderboard.
Set it to one room code to restrict delivery to that room. Only completed matches
and ENDED rooms qualify. Auctioneers and participants can opt in
to receive updates at their verified Google address when creating or joining
a room. Delivery is separate for each address, with one copy per room.
Existing subscriptions are preserved. The leaderboard is also available in the app.

Map each CricketData UUID to its purchased player ID in the
local config, for example (replace p1 with the actual player ID)

```properties
fantasy.email.player-ids.d6720897-e81d-4703-bf33-d2b60c973d30=p1
```

Unmapped players are matched by exact ID only. Review mappings and the preview
before enabling delivery. The table shows match points only.

The output directory must persist across restarts. Each real match delivery
uses a .sent marker per room, match and hashed recipient address after SMTP acceptance.
Samples retain their single test marker. A .pending
marker blocks repeats after an uncertain failure. Verify delivery before removing
a pending marker for a manual retry. Use one scheduler instance per output directory.

## Frontend leaderboard API

Choose **Leaderboard** on the home page and enter your room ID to view standings and squads.

The scheduler processes one configured match at a time. Set `fantasy.league=WPL` (or `FANTASY_LEAGUE=WPL`) alongside the WPL match ID and matching player mappings to score that league. The default is `IPL`. Reports store their league and legacy reports count as IPL. Rooms in the other league receive no email and the API returns `REPORT_NOT_READY` for them.

**Refresh** reads saved reports. The page labels sample and provisional
scores and preserves tied ranks. When no report is ready or a sample has only
zero scores, a **Test scores** preview uses the room's team names. For an
all-zero real report, the preview is optional. These synthetic scores exist
only in the browser and never affect room data or email.

`GET /api/rooms/{roomId}/leaderboard/season` aggregates saved CricketData reports in `fantasy.output-dir` by match UUID, room league and kickoff year in India (`fantasy.season`, default 2027). Retain the reports for the season. A fresh sync for an existing match replaces its previous score. Provisional results count and are marked. In sample mode this endpoint uses only the configured sample. Refreshing makes no provider requests.

Expand a team, week and match to inspect each player's base score, batting and bowling statistics and bonuses. Each entry includes `weeks[].matches[].players[]`. Scoring follows the room’s match weeks in India. Without custom or league dates, weeks start on Monday. Only weeks with reports appear. Each player total equals `basePoints + captainBonus + viceCaptainBonus + boosterBonus`. The season booster adds the eligible subtotal including captain bonuses. The auction price does not award points. Players without a mapped scorecard entry contribute zero.

GET /api/rooms/{roomId}/leaderboard takes the auction room code used by the
results endpoint. It reads the configured match's latest saved report and
ranks that room's purchased squads using the email player mappings. No sync
or email is triggered. Room codes alone grant access, as with room results.

GET /api/fantasy/leaderboard/demo returns the ten fictional teams in sample
mode only. Demo roomId and teamId values are null. Use teamName for display.
Both responses contain roomId, matchId, matchName, processedAt (UTC), sample,
provisional and leaderboard. Each leaderboard row has rank, teamId, teamName
and points for this match. Display rank directly to preserve ties. Label
sample and provisional scores in the UI. Refresh after a new report is saved.

Handle 404 for unknown rooms or a disabled demo, 409 for unfinished auctions
or empty squads with no teams, and 503 for missing or invalid reports.

## Weekly picks

After an auction, sign in as a participant and open **Team management → Weekly picks**. You can plan any scheduled week in advance, even before the season starts. Choose two different squad players whose franchises play that week. Your captain earns 2× and your vice-captain earns 1.5×. Trades and replacements do not transfer captaincy.

Captain picks close **60 minutes before the first match of the week** by default. Each booster closes **60 minutes before the selected match**. For a 7:30 pm IST match, save before 6:30 pm IST. The server rejects submissions at or after the deadline. The auctioneer can change these two lead times independently under **Schedule → Pick deadlines**. Both apply across the room and zero closes picks at match time.

Save captain picks and boosters separately. You can still use a booster on a later match after captain picks close. Each team can use each special card once per season in its room, with at most one card per week. Choose a week, select one card, then confirm one match featuring at least one player from your squad. The card doubles eligible points for that match only, including on doubleheader days. A saved card cannot be moved by the participant.

| Card | Players earning 2× |
| --- | --- |
| Double Power | All players on your team at match start |
| Indian Stars (`INDIAN_WARRIOR`) | Indian players |
| Overseas Stars | Overseas players |

An eligible captain earns 4× and an eligible vice-captain earns 3×. For example, Double Power with a 200-point captain and a 100-point vice-captain contributes 800 + 300 = 1,100. Both email and in-app rankings use these multipliers and preserve fractional points. Missing countries receive neither nationality bonus. New purchases and replacements retain country for scoring. Older squads fall back to room overrides and the league catalog.

The participant session identifies the team. Send `{}` to `/app/rooms/{roomId}/picks` or send the following to `/app/rooms/{roomId}/save-picks`. Use the selected week’s start date for `weekStart`. Omit both `booster` and `matchNumber` to save only the pair. Omit both player IDs to lock only the card. Use the match number from the room schedule.

```json
{"weekStart":"2027-03-29","captainId":"virat","viceCaptainId":"rajat","booster":"DOUBLE_POWER","matchNumber":3}
```

Both responses go privately to `/user/queue/picks`. The response includes `currentWeek`, current and future captain `selections`, and `boosterWeeks` and `boosterMatches` mapping each card name to its week start date and room match number. Each room gets its own cards. Old weekly reservations without a match cannot award points. Choose a match to activate each such card.

**Weekly history** shows saved weeks with their week numbers and dates, including weeks with a special card alone. Expand **Earlier picks** to review changes. **Upcoming weeks** shows advance selections. Each history entry includes `picks`, `booster`, `lockedAt`, `matchNumber` and `matchStartsAt`. Times display in India.

The fixture list has no CricketData UUIDs. For a season bonus, the report's explicit `dateTimeGMT` must match the unique kickoff instant saved for that room's fixture. Use matching kickoffs in test reports. Weekly picks still use midnight IST for date-only reports and processing time for undated reports. Neither fallback awards a season bonus. Email shows one configured match at a time. The fictional demo ignores room selections.

## Room schedules

Open **Team management** and select the IPL or WPL schedule to filter by franchise. The signed-in auctioneer can add matches or edit teams, venue, stage and IST start time before kickoff. The server assigns new match numbers. Edits preserve match numbers and affect only this room. Rescheduling moves the attached boosters and rejects a move that would put two cards for a team in the same week. Weekly captain picks remain in their original week.

Read the room calendar with `GET /api/rooms/{roomId}/schedule`. The shared calendar at `GET /api/seasons/{season}/schedule` defaults to IPL. Add `?league=WPL` for WPL. To save, send `POST /api/rooms/{roomId}/schedule` with the signed-in auctioneer's session cookie and `X-Auction-Session` header. Omit `matchNumber` to add, or include an existing number to edit. Connected room clients receive a refresh notification on `/topic/room/{roomId}/fixtures`.

```json
{"stage":"Final","teamOne":"RCB","teamTwo":"MI","startsAtIst":"2027-06-01T19:30","venue":"Mumbai"}
```

Use **Set match weeks** or `POST /api/rooms/{roomId}/schedule/weeks` with the same credentials to override the room’s calendar. Send an ordered array of week objects with inclusive `start` and `end` dates and a `playoffs` flag. Each match must fit its stage.

### WPL 2027

The bundled calendar has 20 league matches, an Eliminator and a Final, all at 7:30 PM IST. The league weeks run January 14–15, January 16–22, January 23–29 and January 30–February 3. The playoff week runs February 5–7 with a rest day on February 6. Existing WPL rooms use these dates until the auctioneer saves custom weeks. No fixture import is needed.

Matches 1–11 take place in Vadodara. Matches 12–20 and both playoffs take place in Mumbai.

Edit matches 21 and 22 when the teams are known. The Eliminator starts with `2nd` and `3rd`. The Final starts with `1st` and `ELW` (Eliminator winner). Replace each slot with DC, GG, MI, RCB or UPW to include those teams in the player picker.

### IPL 2027 test schedule

The dummy calendar copies the 2026 month, day, opponent and IST start for each fixture into 2027. Weekdays change because the year changes. The 74 games span 62 dates and 11 calendar weeks. All four playoff pairings are also test data. They do not depend on the results of any room.

For another database, use Hibernate schema update or apply `src/main/resources/db/ipl-fixtures-schema.sql`. Load `src/main/resources/db/ipl-2027-dummy-fixtures.sql` once. The unique season and match number prevent overwriting an existing schedule. When official fixtures are available, replace only the dummy rows in a transaction. Review any picks saved for weeks whose fixtures moved.

`GET /api/seasons/2027/schedule` returns season, timeZone and matches in chronological order. Each match includes matchNumber, stage, teamOne, teamTwo, venue, startsAt with its UTC offset, weekStart and dummy. A season without fixtures returns an empty matches array. The schedule has no CricketData match IDs. Loading it never starts a sync, sends email, changes the configured match or awards points.

The sibling project `IPL-2026-API-Free` at commit `52d94a3` reads [Sportskeeda's schedule](https://www.sportskeeda.com/go/ipl/schedule). Its match card selectors no longer matched, so the published league table supplied the 70 fixtures. The [IPL venue revision](https://www.iplt20.com/news/article/gt-csk-fixtures-swapped-for-april-26-and-may-21) updates Chennai and Ahmedabad. The [IPL playoff announcement](https://www.iplt20.com/news/article/schedule-for-tata-ipl-2026-playoffs-announced-ahmedabad-to-host-grand-finale) and [2026 results](https://www.cricbuzz.com/cricket-series/9241/indian-premier-league-2026/matches) supplied the playoff dates, venues and pairings. No external schedule service is required at runtime.
