# Working on Flashcard Backend

This repository contains the Spring Boot API for a vocabulary flashcard app. See [README.md](README.md) for local setup, the API surface, and the review schedule.

## Where to make changes

Application code lives under `src/main/java/com/flashcardgroup/flashcard_backend/`. Start at `FlashcardBackendApplication` and follow the relevant request path:

- **HTTP and serialization:** `controllers/` handles requests and responses. Check the corresponding records in `dto/`, including `FlashcardForm` for multipart input and the `fromEntity` methods for output. Use DTOs for API responses.
- **Persistence:** `service/DataService` coordinates the DynamoDB repositories in `repo/`. Keep writes conditional and verify deck ownership in card transactions. User and deck keys are Strings. Cards use a numeric `deckId` partition key and the exact `back` String as the sort key. Store translations as a map on the card. Check schema changes against an isolated DynamoDB instance.
- **Review logic:** `FlashcardController.updateCard` changes the stage and timestamp. `DataService.getReviewableCards` filters the deck using `Flashcard.shouldReview()`. Keep these paths consistent: `LastReviewed` is Unix **seconds**, not milliseconds, and stages range from 1 to 6.
- **Authentication:** `AuthController` handles registration and login. `UserRepository` stores users by exact username and creates the user and email claim in one transaction. `security/SecurityConfig` defines public routes. `JwtAuthenticationFilter` sets a `SignedInUser` principal with the stable user ID and username. Use the ID for authorization and preserve imported IDs as strings. Keep password hashing behind `PasswordEncoder`.
- **External services:** `GeminiService` builds the lookup prompt and parses the response into `LookupDTO`. Keep the prompt, parser, and DTO aligned. For images, use `ImageStorageService`; `S3ImageStorageService` handles validation and storage. `ImageNo` is an object key, not a URL.

## Preserve the client contract

- Keep existing routes and field casing unless the task explicitly changes the API. Login takes `username` and `password`. Reviews require `DeckID`, `Back` and `Remembered`.
- Card creation uses multipart fields, including lowercase `image`. `Translations` arrives as JSON text and is returned as a map. When adding a card field, trace it through the form, controller, entity, and response DTO.
- Keep runtime settings in `src/main/resources/application.properties` and test overrides in `src/test/resources/application-test.properties`. Never commit `.env`, credentials, or tokens. Update the README when changing required configuration or API behavior.

## Verify changes

Use JDK 21 and the Gradle wrapper from the repository root. Tests mirror the application package under `src/test/java/`.

```sh
./gradlew test --tests '*FlashcardControllerTest'  # Focused MVC tests
./gradlew test --tests '*JwtServiceTest'           # Token tests
./gradlew test                                    # Full test suite
./gradlew clean build                             # CI build, including tests
```

- Add regression coverage for changed behavior, including the relevant error or boundary case. `FlashcardControllerTest` uses MockMvc with filters disabled, so it does not verify authentication. Use a filter-enabled test for access rules.
- Keep tests independent of live cloud services. Gradle selects the `test` profile. `config/TestS3Config` supplies mock `DynamoDbClient`, `S3Client` and `GeminiService` beans. The Docker image build skips tests, so it is not a substitute for the Gradle checks.
- [CI](.github/workflows/ci.yml) builds the application. The AWS infrastructure definitions in `terraform/java_backend/` (EC2) and `terraform/alb/` (load balancing and DNS) are separate from local development. Do not apply infrastructure changes as part of routine verification.
