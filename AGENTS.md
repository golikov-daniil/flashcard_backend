# Working on Flashcard Backend

This repository contains the Spring Boot API for a vocabulary flashcard app. See [README.md](README.md) for the app overview, API surface, and review schedule.

## Where to make changes

Application code lives under `src/main/java/com/flashcardgroup/flashcard_backend/`. Start at `FlashcardBackendApplication` and follow the relevant request path:

- **HTTP and serialization:** `controllers/` handles requests and responses. Check the corresponding records in `dto/`, including `FlashcardForm` for multipart input and the `fromEntity` methods for output. Use DTOs for API responses.
- **Persistence:** `service/DataService` coordinates the DynamoDB repositories in `repo/`. Keep writes conditional and verify deck ownership in card transactions. User and deck keys are Strings. Cards use a numeric `deckId` partition key and the exact `back` String as the sort key. Store translations as a map on the card. Check schema changes against an isolated DynamoDB instance.
- **Review logic:** `FlashcardController.updateCard` changes the stage and timestamp. `DataService.getReviewableCards` filters the deck using `Flashcard.shouldReview()`. Keep these paths consistent: `LastReviewed` is Unix **seconds**, not milliseconds, and stages range from 1 to 6.
- **Authentication:** `AuthController` handles registration and login. `UserRepository` stores users by exact username and creates the user and email claim in one transaction. `security/SecurityConfig` defines public routes. `JwtAuthenticationFilter` sets a `SignedInUser` principal with the stable user ID and username. Use the ID for authorization and preserve imported IDs as strings. Keep password hashing behind `PasswordEncoder`.
- **External services:** `OpenAIWebLookupService` builds the web-search and card-preview prompts and parses their responses. Keep the prompt, parser, and DTO aligned. For images, use `ImageStorageService`; `S3ImageStorageService` handles validation and storage. `ImageNo` is an object key, not a URL.
- **Discord:** The `discord-bot` Gradle module owns Discord's interaction protocol and chat presentation. The API's `discord/` package handles the Spring endpoints and adapts them to the existing lookup, deck, and card services. `repo/DiscordRepository` stores links, one-time codes, and previews.

## Preserve the client contract

- Keep existing routes and field casing unless the task explicitly changes the API. Login takes `username` and `password`. Reviews require `DeckID`, `Back` and `Remembered`.
- Card creation uses multipart fields, including lowercase `image`. `Translations` arrives as JSON text and is returned as a map. When adding a card field, trace it through the form, controller, entity, and response DTO.
- Keep runtime settings in `src/main/resources/application.properties` and test overrides in `src/test/resources/application-test.properties`. Never commit `.env`, credentials, or tokens. Update this file when changing required configuration or deployment procedures, and update the README when changing app or API behavior.

## Verify changes

Use JDK 21 and the Gradle wrapper from the repository root. Tests mirror the application package under `src/test/java/`.

```sh
./gradlew test --tests '*FlashcardControllerTest'  # Focused MVC tests
./gradlew test --tests '*JwtServiceTest'           # Token tests
./gradlew test                                    # Full test suite
./gradlew clean build                             # CI build, including tests
```

- Add regression coverage for changed behavior, including the relevant error or boundary case. `FlashcardControllerTest` uses MockMvc with filters disabled, so it does not verify authentication. Use a filter-enabled test for access rules.
- Keep tests independent of live cloud services. Gradle selects the `test` profile. `config/TestS3Config` supplies mock `DynamoDbClient`, `S3Client` and `OpenAIWebLookupService` beans. The Docker image build skips tests, so it is not a substitute for the Gradle checks.
- `DiscordFlowTest` uses signed requests and the real security filters. To also exercise the link and draft schema, run `DISCORD_TEST_DYNAMODB_PORT=<local-port> ./gradlew test --tests '*DiscordRepositoryLocalTest' --rerun-tasks` against DynamoDB Local. The test creates and removes its own temporary table on loopback.
- [CI](.github/workflows/ci.yml) builds the application. Shared AWS infrastructure is maintained in the separate `flashcard-infra` repository. Do not apply infrastructure changes as part of routine verification.

The GitHub Actions workflow builds and tests on pushes to `main`, pushes a uniquely tagged image to ECR, and invokes `/opt/flashcard/deploy.py` through Systems Manager. Repository variables `AWS_ACCOUNT_ID` and `EC2_INSTANCE_ID` identify the target; repository secrets `AWS_ACCESS_KEY_ID` and `AWS_SECRET_ACCESS_KEY` supply AWS credentials, with `AWS_SESSION_TOKEN` required only for temporary credentials. Use a dedicated least-privilege identity in the same account with ECR push permissions, `ssm:SendCommand` for `AWS-RunShellScript` and the target instance, and `ssm:GetCommandInvocation`. Run Command can execute commands on the instance, so protect the credentials and `main` branch. The workflow verifies the API's local health endpoint after deployment. Changes to EC2 bootstrap-generated files still need to be installed separately on the running instance.

## Local development

The API connects to **live DynamoDB tables** in `us-west-2` by default. Registration, card creation and reviews write to those tables. Select development tables for testing.

1. Create or edit the private `.env` file in the repository root. Use an [IAM access key](https://docs.aws.amazon.com/IAM/latest/UserGuide/access-key-self-managed.html) for a dedicated development user with the [DynamoDB permissions below](#dynamodb-setup). Avoid root and administrator keys. `JWT_SECRET` must be Base64 encoding at least 32 bytes. Generate one with `openssl rand -base64 32`. Changing it invalidates existing sessions.

   ```dotenv
   AWS_REGION=us-west-2
   AWS_ACCESS_KEY_ID=<development-access-key-id>
   AWS_SECRET_ACCESS_KEY=<development-secret-access-key>
   JWT_SECRET=<generated-secret>
   AWS_S3_BUCKET_NAME=unused
   OPENAI_API_KEY=<openai-api-key-for-web-lookup>
   OPENAI_MODEL=gpt-6.1-terra
   ```

2. Start the API on [localhost:3000](http://localhost:3000/ping).

   ```sh
   docker compose up --build
   ```

Run `docker compose up` again after changing keys so Compose recreates the container with the new values. Stop the API with `docker compose down`. On EC2, use the instance role and omit the access keys.

To run on the host, set the application settings and AWS credentials in your shell or IDE and run `./gradlew bootRun`. You can also select a local AWS profile with `AWS_PROFILE`. The default host port is `8080` (override with `PORT`). Compose reads `.env` automatically, while Gradle uses the shell environment.

Image requests require the bucket name, region and S3 read/write access. Deck deletion also requires `s3:DeleteObject` on the image objects. The web lookup requires `OPENAI_API_KEY`; `OPENAI_MODEL` is optional and defaults to `gpt-6.1-terra`. Both HTTP lookup routes and Discord use this OpenAI configuration; a missing key leaves lookup unavailable but does not prevent startup. On EC2, add the OpenAI settings to the existing runtime Parameter Store value before using web lookup; model and search usage incur API charges.

## Deployment

The API deployment script and Compose file live in `deploy/ec2/`. The GitHub
Actions workflow builds and pushes an immutable API image and sends this
commit's deployment files to EC2 through Systems Manager. The deployment
script fetches runtime settings from Parameter Store and updates only the API
container. Caddy and hostnames are managed by the infrastructure repository.

Terraform, Caddy and the shared Compose configuration live in the separate
[flashcard-infra](https://github.com/golikov-daniil/flashcard-infra) repository. See its README for the infrastructure layout,
state, bootstrap and shared-configuration update procedure. The frontend
repository owns its own deployment script and Compose configuration.

Keep production IAM permissions and shared infrastructure reproducible in
`flashcard-infra`. When a feature requires an infrastructure change, include
the Terraform change in the same rollout. If a resource already exists in AWS,
import it into the existing Terraform state and review the plan before closing
the work. Keep runtime secrets in Parameter Store and document the settings
needed to recreate the deployment.

## Discord setup

Discord is optional and ships in the API image. To enable it:

1. In the [Discord Developer Portal](https://discord.com/developers/applications), create an application. Under **Installation**, enable **User Install**, select **Discord Provided Link**, and add the `applications.commands` scope to the User Install defaults. Use the application ID and public key from **General Information**.
2. Provision the optional Discord DynamoDB table below. On EC2, `aws_iam_role_policy.discord` in `flashcard-infra` grants the runtime identity access. Keep the Terraform `discord_table_name` input aligned with `DYNAMODB_DISCORD_TABLE`. Use a separate development table for testing. The bot checks expiry timestamps inside the `code` and `cardPreview` maps.
3. Set these values in the private `.env` for Compose, the shell for `bootRun`, or the API's existing runtime Parameter Store value on EC2. The public HTTPS origin must serve the API and the browser sign-in page. A local deployment needs a public HTTPS tunnel for Discord to reach it.

   ```dotenv
   DISCORD_ENABLED=true
   DISCORD_APPLICATION_ID=<application-id>
   DISCORD_PUBLIC_KEY=<public-key>
   DISCORD_PUBLIC_BASE_URL=https://api.example.com
   DYNAMODB_DISCORD_TABLE=flashcard-discord
   ```

4. After the API starts, set **Interactions Endpoint URL** to `https://api.example.com/discord/interactions` in **General Information**. Discord sends a signed ping to verify it.
5. Run `python3 scripts/register_discord_commands.py` from the repository root with `DISCORD_APPLICATION_ID` and the app's `DISCORD_BOT_TOKEN` in your shell environment. Keep the token private. The API only needs the application's public key and ID. The script creates or updates the three commands individually; rerun it after deploying changes to command options such as `/lookup`'s optional `word-language` and `context` inputs.
6. Open the generated install link and choose **Add to My Apps**. Try `/link` and `/lookup` from a Discord chat.

## DynamoDB setup

Use existing tables or provision these resources before starting the app. The API returns user IDs as strings and deck IDs as numbers. A card is identified by its deck and exact back text.

| Default table | Override | Partition key | Sort key | Other fields |
| --- | --- | --- | --- | --- |
| `flashcard-users` | `DYNAMODB_USERS_TABLE` | `username` (String) | — | `userId`, `email`, `passwordHash` |
| `flashcard-user-identifiers` | `DYNAMODB_USER_IDENTIFIERS_TABLE` | `value` (String, exact email) | `type` (String, always `EMAIL`) | `userId` (String) |
| `flashcard-decks` | `DYNAMODB_DECKS_TABLE` | `deckId` (String) | — | `userId` (String), `name`, `cardCount` (Number), optional `description` |
| `flashcard-cards` | `DYNAMODB_CARDS_TABLE` | `deckId` (Number) | `back` (String) | `front`, `stage`, `lastReviewed`, `translations` (Map), optional `etymology` (String), other optional card fields and transient `deleting` token |
| `flashcard-discord` (optional) | `DYNAMODB_DISCORD_TABLE` | `discordUserId` (String) | — | `flashcardUserId` (String), `code` (Map), `cardPreview` (Map). Each map includes its own `expiresAt` in Unix seconds. |

Registration generates a UUID and writes the user and email claim in one conditional transaction. A duplicate username or email returns HTTP 409 and leaves both items unchanged. Login reads the user directly by username. Username and email matching is case- and accent-sensitive. Enter your exact username at login.

Listing decks uses a paginated scan of the decks table filtered by owner. Every deck requires a numeric `cardCount`. Set it to `0` when creating an empty deck. Creating a card increments this counter and checks ownership in the same transaction as the conditional card insert. Deleting a card decrements the counter in the same transaction as its conditional removal; duplicate cards and reviews leave the count unchanged.

Cards are returned in DynamoDB sort key order by `back`. Card writes check deck ownership in the same transaction as the write. A card being deleted cannot be reviewed; if image removal fails, retry deletion to finish cleanup. No secondary index is required.

Grant the runtime identity these DynamoDB actions on the corresponding resources.

| Resource | Actions |
| --- | --- |
| Users table | `GetItem`, `PutItem` |
| User identifiers table | `PutItem` |
| Decks table | `GetItem`, `Scan`, `PutItem`, `DeleteItem`, `ConditionCheckItem`, `UpdateItem` |
| Cards table | `Query`, `GetItem`, `PutItem`, `UpdateItem`, `DeleteItem` |
| Discord table (when enabled) | `GetItem`, `UpdateItem`, `DeleteItem` |

## API examples and details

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
| `POST /decks` | Create a deck using JSON `Name` and optional `Description`. |
| `DELETE /decks/{deckId}` | Delete an owned deck, its cards and their referenced S3 images; retry if interrupted. |
| `GET /lookup-web/{word}` | Web lookup with inline sources and a card preview; the lookup itself does not save. Accepts the same language and context options as `/lookup/{word}`. |
| `GET /lookup/{word}` | Generate a flat compatibility response with suggested card fields, including `Etymology` when available, without saving them. Optional query parameters: `responseLanguage` (default `en`), `translationLanguages` (language codes), and `context` (a sentence showing how the word is used). |
| `POST /flashcards` | Create a card using `multipart/form-data` with `DeckID`, `Front`, `Back`, and optional fields such as `Etymology`, `Translations` (JSON text) and `image` (file). |
| `DELETE /flashcards` | Delete an owned card and its referenced image using JSON `DeckID` and exact `Back`; retry if interrupted. |
| `GET /all-cards/{deckId}` | List every card in a deck. |
| `GET /reviewable-cards/{deckId}` | List only the cards due for review. |
| `POST /update-card` | Record a review with `{"DeckID":101,"Back":"schlüpfte","Remembered":true}`. |
| `GET /images/{*imageId}` | Retrieve the image using the full `ImageNo` object key, including any slashes. |

**User IDs** — Treat `userId` from `/get-username` and `UserID` from `/user-decks` as strings, even for imported users with IDs like `"1"`. The JWT subject is the user ID used for deck ownership. `/get-username` reads the ID and username from the verified token.

**First deck** — Create a deck with `POST /decks` and a JSON body such as `{"Name":"Vocabulary","Description":"Words to review"}`.

Use the `DeckID` from `/user-decks` when adding cards. Each deck can have only one card with a given exact `Back`. Case, accents and whitespace are significant. For example, `schon` and `schön` can coexist. A card back must be nonblank and fit in 1,024 UTF-8 bytes.

**Reviews** — Send `DeckID` and `Back` exactly as returned by the card list. Set `Remembered` to `true` for a correct answer or `false` for a missed one. All three fields are required. A missing field returns HTTP 400. If the stage or review timestamp changes between reading and writing, the API returns HTTP 409. Refresh the card before retrying.

**Review timing:** New cards start at stage 1 and are first due after one day. A remembered card moves up one stage and a forgotten card moves down one, bounded by stages 1 and 6. Each review resets the timer. The intervals for stages 1–6 are **1, 4, 7, 14, 60, and 180 days**, respectively.
