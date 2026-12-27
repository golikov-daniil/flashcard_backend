# Flashcard Backend

This Java 21 / Spring Boot API helps language learners build vocabulary decks and review cards using spaced repetition. A client can ask Google Gemini for a definition, example, synonyms, and translations, then save the result as a flashcard with an optional image. Amazon DynamoDB stores users, decks, cards, and review progress. Amazon S3 stores the images.

## Build and test

With JDK 21 installed, use the included Gradle wrapper from the repository root:

```sh
./gradlew test          # Run the test suite
./gradlew clean build   # Run checks and produce build/libs/app.jar
```

Gradle activates the `test` profile automatically. The tests mock DynamoDB, S3 and Gemini and run without Docker, a `.env` file or cloud credentials.

## Run locally with Docker Compose

The API connects to **live DynamoDB tables** in `us-west-2` by default. Registration, card creation and reviews write to those tables. Select development tables for testing.

1. Create or edit the private `.env` file in the repository root. Use an [IAM access key](https://docs.aws.amazon.com/IAM/latest/UserGuide/access-key-self-managed.html) for a dedicated development user with the [DynamoDB permissions below](#dynamodb-setup). Avoid root and administrator keys. `JWT_SECRET` must be Base64 encoding at least 32 bytes. Generate one with `openssl rand -base64 32`. Changing it invalidates existing sessions.

   ```dotenv
   AWS_REGION=us-west-2
   AWS_ACCESS_KEY_ID=<development-access-key-id>
   AWS_SECRET_ACCESS_KEY=<development-secret-access-key>
   JWT_SECRET=<generated-secret>
   AWS_S3_BUCKET_NAME=unused
   GEMINI_MODEL=unused
   GEMINI_API_KEY=unused
   ```

2. Start the API on [localhost:3000](http://localhost:3000/ping).

   ```sh
   docker compose up --build
   ```

Run `docker compose up` again after changing keys so Compose recreates the container with the new values. Stop the API with `docker compose down`. On EC2, use the instance role and omit the access keys.

To run on the host, set the application settings and AWS credentials in your shell or IDE and run `./gradlew bootRun`. You can also select a local AWS profile with `AWS_PROFILE`. The default host port is `8080` (override with `PORT`). Compose reads `.env` automatically, while Gradle uses the shell environment.

Image requests require the bucket name, region and S3 read/write access. Word lookups require a working Gemini model and API key. The `unused` placeholders allow startup while those services are unconfigured.

## DynamoDB setup

Use existing tables or provision these resources before starting the app. The API returns user IDs as strings and deck IDs as numbers. A card is identified by its deck and exact back text.

| Default table | Override | Partition key | Sort key | Other fields |
| --- | --- | --- | --- | --- |
| `flashcard-users` | `DYNAMODB_USERS_TABLE` | `username` (String) | — | `userId`, `email`, `passwordHash` |
| `flashcard-user-identifiers` | `DYNAMODB_USER_IDENTIFIERS_TABLE` | `value` (String, exact email) | `type` (String, always `EMAIL`) | `userId` (String) |
| `flashcard-decks` | `DYNAMODB_DECKS_TABLE` | `deckId` (String) | — | `userId` (String), `name`, `cardCount` (Number), optional `description` |
| `flashcard-cards` | `DYNAMODB_CARDS_TABLE` | `deckId` (Number) | `back` (String) | `front`, `stage`, `lastReviewed`, `translations` (Map), optional card fields |

Registration generates a UUID and writes the user and email claim in one conditional transaction. A duplicate username or email returns HTTP 409 and leaves both items unchanged. Login reads the user directly by username. Username and email matching is case- and accent-sensitive. Enter your exact username at login.

Listing decks uses a paginated scan of the decks table filtered by owner. Every deck requires a numeric `cardCount`. Set it to `0` when creating an empty deck. Creating a card increments this counter and checks ownership in the same transaction as the conditional card insert. Duplicate cards and reviews leave the count unchanged.

Cards are returned in DynamoDB sort key order by `back`. Card writes check deck ownership in the same transaction as the write. No secondary index is required.

Grant the runtime identity these DynamoDB actions on the corresponding resources.

| Resource | Actions |
| --- | --- |
| Users table | `GetItem`, `PutItem` |
| User identifiers table | `PutItem` |
| Decks table | `GetItem`, `Scan`, `ConditionCheckItem`, `UpdateItem` |
| Cards table | `Query`, `GetItem`, `PutItem`, `UpdateItem` |

## Using the API

Routes are relative to the server root, without an `/api` prefix. Register and log in with JSON:

```sh
base=http://localhost:3000
curl -X POST "$base/register" -H 'Content-Type: application/json' \
  -d '{"username":"learner","email":"learner@example.com","password":"local-example-only"}'
curl -X POST "$base/login" -H 'Content-Type: application/json' \
  -d '{"username":"learner","password":"local-example-only"}'
```

Use the `token` from the login response as `Authorization: Bearer <token>` for all routes below.

| Method and path | Purpose |
| --- | --- |
| `GET /get-username` | Get the signed-in user's ID and username. |
| `GET /user-decks` | List the user's decks with the stored `CardCount` for each deck. |
| `GET /lookup/{word}` | Generate suggested card fields without saving them. Optional query parameters: `responseLanguage` (default `en`) and `translationLanguages` (language codes). |
| `POST /flashcards` | Create a card using `multipart/form-data` with `DeckID`, `Front`, `Back`, and optional fields such as `Translations` (JSON text) and `image` (file). |
| `GET /all-cards/{deckId}` | List every card in a deck. |
| `GET /reviewable-cards/{deckId}` | List only the cards due for review. |
| `POST /update-card` | Record a review with `{"DeckID":101,"Back":"schlüpfte","Remembered":true}`. |
| `GET /images/{*imageId}` | Retrieve the image using the full `ImageNo` object key, including any slashes. |

**User IDs** — Treat `userId` from `/get-username` and `UserID` from `/user-decks` as strings, even for imported users with IDs like `"1"`. The JWT subject is the user ID used for deck ownership. `/get-username` reads the ID and username from the verified token.

**First deck** — After registration, copy `userId` from `/get-username`. In the DynamoDB console create an item in `flashcard-decks` with an unused positive integer deck ID and that owner ID, both stored as strings. For example, in the console's plain JSON view use the following shape and substitute your IDs.

```json
{"deckId":"104","userId":"33a3fe52-5397-4d31-985e-bf09d1d099fc","name":"Vocabulary","description":"Words to review","cardCount":0}
```

Use the `DeckID` from `/user-decks` when adding cards. Each deck can have only one card with a given exact `Back`. Case, accents and whitespace are significant. For example, `schon` and `schön` can coexist. A card back must be nonblank and fit in 1,024 UTF-8 bytes.

**Reviews** — Send `DeckID` and `Back` exactly as returned by the card list. Set `Remembered` to `true` for a correct answer or `false` for a missed one. All three fields are required. A missing field returns HTTP 400. If the stage or review timestamp changes between reading and writing, the API returns HTTP 409. Refresh the card before retrying.

**Review timing:** New cards start at stage 1 and are first due after one day. A remembered card moves up one stage and a forgotten card moves down one, bounded by stages 1 and 6. Each review resets the timer. The intervals for stages 1–6 are **1, 4, 7, 14, 60, and 180 days**, respectively.

For a guide to the codebase, API conventions, and focused tests, see [AGENTS.md](AGENTS.md).
