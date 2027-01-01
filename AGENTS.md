# Repository Guidelines

## Project Structure

The Java 21 Spring Boot application lives in `backend-ipl-auction/`. Paths below are relative to that directory. Production code starts at `src/main/java/com/ipl/backend_ipl_auction/`.

- Keep auction rules and room state transitions in `auction/service/AuctionRoomService.java`. Place domain types in `auction/model/` and transport payloads in `auction/dto/`.
- Handle HTTP requests in `rest/` and live auction messages in `websocket/`. Keep shared Spring configuration in `config/`.
- Put JPA entities and repositories in `persistence/`. Check `src/main/resources/db/` for migration scripts and instructions before changing the schema.

## Local Setup and Commands

Run `cd backend-ipl-auction` from the repository root. Before running tests or starting the server, set `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, and `SPRING_DATASOURCE_PASSWORD` for a dedicated local MySQL database. Hibernate can update the schema at startup. Keep credentials out of Git.

Invoke the Maven wrapper through `sh` because the script lacks execute permission.

- `sh mvnw spring-boot:run` starts the local server.
- `sh mvnw test` runs the test suite.
- `sh mvnw clean package` clears previous outputs, runs tests, and builds the executable JAR in `target/`.

## Coding Style

Use four spaces for new Java classes and preserve existing indentation when editing files. Use PascalCase for types and lowerCamelCase for methods and fields. Follow names such as `RoomRestController`, `RoomRepository`, and `PlaceBidMessage`. Match the controllers’ constructor injection pattern with final fields and Lombok’s `@RequiredArgsConstructor`.

## Testing

Mirror production packages under `src/test/java/` and name JUnit Jupiter classes `*Tests`. The existing `@SpringBootTest` checks that the application context loads. Add focused tests for behavior changes, such as verifying that a rejected bid leaves the highest bid unchanged. Maven enforces no coverage threshold.

## Commits and Pull Requests

Recent commits use short, plain-language subjects without a fixed prefix. Name the affected behavior, for example `Reject bids above the remaining team budget`.

In pull requests, summarize the behavior change, link relevant issues, and report test results. Flag schema changes and document any REST or WebSocket payload changes. Update `FRONTEND-RESUME-ROOM.md` when room recovery behavior changes.
