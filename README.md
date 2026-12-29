# Flashcard Backend

A Java 21 / Spring Boot API for a vocabulary flashcard app. It stores decks and cards, schedules reviews using spaced repetition, and can use Google Gemini to suggest definitions, examples, synonyms and translations.

## What it does

- Registers users and authenticates requests with JWTs. Deck and card access is scoped to the signed-in user.
- Stores flashcards with a front, back, review stage, translations and optional images.
- Returns cards that are due for review and updates their schedules when a user remembers or forgets them.
- Provides AI-assisted word lookup when Gemini is configured.

Amazon DynamoDB stores users, decks, cards and review progress. Amazon S3 stores card images. The API runs in a container; its AWS deployment uses EC2, Docker Compose and Caddy for HTTPS.

## API

Routes are relative to the server root. Registration and login accept JSON; authenticated routes use `Authorization: Bearer <token>`.

| Method and path | Purpose |
| --- | --- |
| `POST /register` | Register a user. |
| `POST /login` | Sign in with a username and password. |
| `GET /get-username` | Get the signed-in user’s ID and username. |
| `GET /user-decks` | List the signed-in user’s decks. |
| `POST /decks` | Create a deck with JSON `Name` and optional `Description`. |
| `DELETE /decks/{deckId}` | Delete an owned deck and all its cards. |
| `GET /lookup/{word}` | Suggest card fields for a word. |
| `POST /flashcards` | Create a card using multipart form data. |
| `DELETE /flashcards` | Delete an owned card using JSON `DeckID` and exact `Back`. |
| `GET /all-cards/{deckId}` | List a deck’s cards. |
| `GET /reviewable-cards/{deckId}` | List cards due for review. |
| `POST /update-card` | Record whether a card was remembered. |
| `GET /images/{*imageId}` | Retrieve a stored card image. |
| `GET /ping` | Check whether the API is responding. |

Deleting a card removes its record and referenced S3 image and decrements its deck’s count. If deletion fails, retry it; the card cannot be reviewed while deletion is pending. A concurrent change returns HTTP 409.

Deleting a deck removes its cards and the S3 objects referenced by them. If deletion fails, retry it to finish removing the remaining cards and images. S3 versioning, if enabled, retains older object versions.

Card creation accepts `Translations` as JSON text and returns translations as a map. A review requires `DeckID`, `Back` and `Remembered`. User IDs are strings; a card is identified by its numeric deck ID and exact, case-sensitive back text.

## Review schedule

New cards start at stage 1 and are first due after one day. Remembering a card advances it by one stage; forgetting it moves it down one, with stages bounded between 1 and 6. Each review resets the timer.

| Stage | Days until review |
| --- | ---: |
| 1 | 1 |
| 2 | 4 |
| 3 | 7 |
| 4 | 14 |
| 5 | 60 |
| 6 | 180 |

Development, deployment and data-schema details are in [AGENTS.md](AGENTS.md).
