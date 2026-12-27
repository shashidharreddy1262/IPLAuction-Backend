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
innings. Change fantasy.points.run, boundary and wicket in application.properties
or set FANTASY_POINTS_RUN, FANTASY_POINTS_BOUNDARY and FANTASY_POINTS_WICKET.
Both fours and sixes earn the boundary bonus. Only bowling rows award wickets.

## Compare points with CricketData

Each live sync requests `match_scorecard`. Set `FANTASY_COMPARE_PROVIDER_POINTS=true`
to request `match_points` with ruleset 0 after validating the scorecard. The default
is false. In sample mode neither request runs. Only enable comparison when needed.
The free account used 10 hits per endpoint during testing, or 20 for a pair.
Check the log for the latest daily usage. If the provider reports fewer hits
remaining than the scorecard cost, the scheduler skips the second call.

In the saved JSON, `pointsComparison` joins the provider totals to local points
by player ID, before weekly multipliers. A missing provider total appears as null.
A fielding-only player can earn provider points and zero local points. The
leaderboard and email continue using local scores. If comparison fails, the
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

Choose **Leaderboard** on the room results page to load standings on demand.
**Refresh** reads the latest saved report. The page labels sample and provisional
scores and preserves tied ranks. When no report is ready or a sample has only
zero scores, a **Test scores** preview uses the room's team names. For an
all-zero real report, the preview is optional. These synthetic scores exist
only in the browser and never affect room data or email.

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

## Weekly captain and vice-captain

After the auction, open **Leaderboard** on the home page, enter the room ID and choose **Team management**. Sign in with the Google account you used for the auction. Under **Weekly picks**, choose a week or match date and two different players on your squad. Weeks run Monday through Sunday in Asia/Kolkata. Each new week starts without multipliers unless you saved picks for it in advance.

The joined session determines the team. Send `{}` to `/app/rooms/{roomId}/picks` to read selections and use `/app/rooms/{roomId}/save-picks` to save a pair. Both reply privately on `/user/queue/picks` with currentWeek and selections. Use the Monday date for weekStart.

```json
{"weekStart":"2027-03-29","captainId":"virat","viceCaptainId":"rajat"}
```

The room leaderboard and email use squad ownership and the latest pair saved by match start. A captain earns 2×, a vice-captain 1.5× and everyone else 1×. For 200 and 100 raw points the pair contributes 400 + 150 = 550. Half-points are preserved. Trades and replacements do not transfer captaincy. Review your selections after a roster change.

Scoring uses CricketData dateTimeGMT. Date-only reports use midnight India time. Undated reports, including the bundled sample, use the saved processing timestamp. For reliable historical scoring provide a match start time. The leaderboard continues to show one configured match at a time. The fictional demo ignores room selections.

## IPL 2027 test schedule

In room results, open **Team management → IPL 2027 schedule** to filter matches by franchise. After an auction, the **Weekly picks** selector marks weeks with fixtures. Select a match week and expand its list to check the games before picking a captain and vice-captain. Weeks begin on Monday in India.

The dummy calendar copies the 2026 month, day, opponent and IST start for each fixture into 2027. Weekdays change because the year changes. The 74 games span 62 dates and 11 calendar weeks. All four playoff pairings are also test data. They do not depend on the results of any room.

For another database, use Hibernate schema update or apply `src/main/resources/db/ipl-fixtures-schema.sql`. Load `src/main/resources/db/ipl-2027-dummy-fixtures.sql` once. The unique season and match number prevent overwriting an existing schedule. When official fixtures are available, replace only the dummy rows in a transaction. Review any picks saved for weeks whose fixtures moved.

`GET /api/seasons/2027/schedule` returns season, timeZone and matches in chronological order. Each match includes matchNumber, stage, teamOne, teamTwo, venue, startsAt with its UTC offset, weekStart and dummy. A season without fixtures returns an empty matches array. The schedule has no CricketData match IDs. Loading it never starts a sync, sends email, changes the configured match or awards points.

The sibling project `IPL-2026-API-Free` at commit `52d94a3` reads [Sportskeeda's schedule](https://www.sportskeeda.com/go/ipl/schedule). Its match card selectors no longer matched, so the published league table supplied the 70 fixtures. The [IPL venue revision](https://www.iplt20.com/news/article/gt-csk-fixtures-swapped-for-april-26-and-may-21) updates Chennai and Ahmedabad. The [IPL playoff announcement](https://www.iplt20.com/news/article/schedule-for-tata-ipl-2026-playoffs-announced-ahmedabad-to-host-grand-finale) and [2026 results](https://www.cricbuzz.com/cricket-series/9241/indian-premier-league-2026/matches) supplied the playoff dates, venues and pairings. No external schedule service is required at runtime.
