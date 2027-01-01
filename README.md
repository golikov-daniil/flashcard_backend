# Flashcard Backend

A Java 21 / Spring Boot API for a vocabulary flashcard app. It stores decks and cards, schedules reviews using spaced repetition, and can use Google Gemini to suggest definitions, etymologies, examples, synonyms and translations.

## What it does

- Registers users and authenticates requests with JWTs. Deck and card access is scoped to the signed-in user.
- Stores flashcards with a front, back, review stage, translations and optional images.
- Returns cards that are due for review and updates their schedules when a user remembers or forgets them.
- Provides AI-assisted word lookup when Gemini is configured.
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

Lookup responses retain the `Etymology` field; HTTP lookup leaves it empty until origins can be supported by evidence. Pass `Etymology` as an optional multipart field when creating a card to save it; card lists return it for future reference. Existing cards may have no etymology.

The HTTP lookup first estimates the word’s language using Gemini and the optional context. For ambiguous or unknown words, it does not guess a dictionary and the meaning remains unverified. Callers can supply `wordLanguage` as a two-letter ISO 639-1 code (for example, `uk` or `de`) to choose the word’s language explicitly. The response `WordLanguage` contains `Code` and `Status` (`detected`, `selected`, or `unknown`); detection is an estimate, not proof. The lookup searches Wikidata lexemes (CC0) for exact forms in that language and searches Yavornytsky’s 1920 Ukrainian dictionary on Wikisource (public domain) only when the word language is Ukrainian. When neither finds evidence, it also checks exact, language-matched Wikidata item labels with descriptions; items describe concepts and are not necessarily dictionary entries. Exact matching entries with meanings are supplied to Gemini as evidence; availability and coverage vary. The second Gemini request assesses the word and whether the proposed meaning is supported by those entries. `Grounding.Status` is `supported` only when source material exists and the model judges that it supports the definition; otherwise it is `unverified`. `Grounding.Sources` lists retrieved source titles and links even if the meaning remains unverified. This is not a guarantee of correctness, and only the definition is assessed; examples, synonyms, grammar, and translations may still be wrong. HTTP lookup leaves `Etymology` empty because these evidence sources do not currently verify origins. Discord lookup is unchanged.

`WordCheck.Status` is `valid`, `possible_misspelling`, or `uncertain`, with nullable `Suggestion` and a short `Reason`. `Confidence` is null unless a source supports a valid word’s meaning; otherwise it contains `Level` (`high`, `medium`, or `low`) and `Reason`. These are model estimates, not probabilities. If a misspelling is suspected, `Back` retains the exact input and generated card fields are cleared; look up the suggested spelling separately. If sources fail or no relevant evidence is found, the result is unverified, not automatically a spelling error. If the assessment fails, the generated card is returned unverified with no confidence. If sources are found but do not support the generated definition, the card fields are withheld; try adding context or choosing the word language. Evidence and assessments are not saved to the database.

For lookup, optional query parameters include `wordLanguage` (automatic if omitted), `responseLanguage` (default `en`), `translationLanguages` (language codes), and `context` (a sentence showing how the word is used). The context helps Gemini choose the intended meaning. For example:

```sh
base=http://localhost:3000
token='your-login-token'
curl -G "$base/lookup/bank" -H "Authorization: Bearer $token" \
  --data-urlencode 'context=She sat on the bank of the river.'
```

## Discord

1. Run `/link` and open **Connect Flashcard**. Sign in on the Flashcard site, then copy the one-time code into the `code` option of `/link` in Discord. The code expires after five minutes.
2. Run `/lookup word:schlüpfte` for a private preview, including synonyms when available. Optionally add `context` with a sentence containing the word (up to 1,000 characters) to help choose its meaning. The definition defaults to the language of the word. Use the `response-language` menu to choose another definition language. Use the `translate-into` menu for one target language or choose **Multiple languages** to open a multi-select menu. Choose a deck from **Choose a deck to save**. A preview is available for 15 minutes or until your next lookup. Create your first deck in the Flashcard app.
3. Run `/unlink` to disconnect your Discord account.

The `discord-bot` Gradle module handles Discord interactions. The same Spring Boot process runs the bot and the API, and both use the same Gemini lookup and card storage. [Discord setup and deployment](AGENTS.md#discord-setup)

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
