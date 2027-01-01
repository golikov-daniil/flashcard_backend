# Flashcard Backend

A Java 21 / Spring Boot API for a vocabulary flashcard app. It stores decks and cards, schedules reviews using spaced repetition, and uses OpenAI web search to suggest definitions, etymologies, examples, synonyms and translations.

## What it does

- Registers users and authenticates requests with JWTs. Deck and card access is scoped to the signed-in user.
- Stores flashcards with a front, back, review stage, translations and optional images.
- Returns cards that are due for review and updates their schedules when a user remembers or forgets them.
- Provides AI-assisted word lookup when OpenAI is configured.
- Optionally lets users preview and save vocabulary cards from Discord.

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
| `GET /lookup-web/{word}` | OpenAI web-search lookup with inline citations and a card preview. |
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

The `GET /lookup-web/{word}` endpoint uses OpenAI web search to return a transient answer with inline citations and a card preview. It accepts the same word-language, response-language, translation-language and context options as `/lookup/{word}`. It marks answers without usable citations as unverified; a citation does not guarantee that the source supports every claim. The lookup page can save the card preview to a deck using the existing card endpoint; citations and the word check are not stored on the card. Set `OPENAI_API_KEY` in the private runtime environment; optionally set `OPENAI_MODEL` (default `gpt-6.1-terra`). OpenAI model and web-search charges apply.

Both HTTP lookup routes and Discord use the same OpenAI service. `/lookup-web/{word}` exposes the cited answer and card preview; `/lookup/{word}` retains its flat card fields, `WordCheck`, `Confidence`, `Grounding` and `WordLanguage` response keys for existing clients. `Confidence` is null and `Grounding.Status` is `unverified` because there is no separate source-verification assessment, even when source links are available. `WordLanguage.Status` is `selected` for an explicitly selected language and `unknown` otherwise. An unavailable source is not proof of a spelling error. A likely misspelling has no card preview and retains the exact input; look up the suggested spelling separately. A valid card preview may include `Etymology` and can be saved using the existing multipart card endpoint. Word checks and confidence are not saved on cards.

Web search may find Wikisource or other dictionaries, but the app does not separately query Wikisource or Wikidata. Check the linked sources: citations do not independently verify every generated detail.

For lookup, optional query parameters include `wordLanguage` (automatic if omitted), `responseLanguage` (default `en`), `translationLanguages` (language codes), and `context` (a sentence showing how the word is used). The context helps choose the intended meaning. For example:

```sh
base=http://localhost:3000
token='your-login-token'
curl -G "$base/lookup/bank" -H "Authorization: Bearer $token" \
  --data-urlencode 'context=She sat on the bank of the river.'
```

## Discord

1. Run `/link` and open **Connect Flashcard**. Sign in on the Flashcard site, then copy the one-time code into the `code` option of `/link` in Discord. The code expires after five minutes.
2. Run `/lookup word:schlüpfte` for a private preview, including synonyms when available. Optionally add `context` with a sentence containing the word (up to 1,000 characters) and select `word-language` to disambiguate the input. The definition defaults to the language of the word. Use the `response-language` menu to choose another definition language. Use the `translate-into` menu for one target language or choose **Multiple languages** to open a multi-select menu. Use **View sources** to inspect linked sources and **More details** when the preview spans multiple messages. A suspected misspelling offers a correction without a saveable card; retry buttons preserve the selected options for up to 15 minutes while the API is running. Choose a deck from **Choose a deck to save**. A preview is available for 15 minutes or until your next lookup; source links are stored only with the temporary preview, not with the card. Create your first deck in the Flashcard app.
3. Run `/unlink` to disconnect your Discord account.

The `discord-bot` Gradle module handles Discord interactions. The same Spring Boot process runs the bot and the API, and both use the same OpenAI lookup and card storage. [Discord setup and deployment](AGENTS.md#discord-setup)

After deploying an update to Discord command options, run `scripts/register_discord_commands.py` again to update the registered commands.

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
