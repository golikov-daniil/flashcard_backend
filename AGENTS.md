# Working on Flashcard Backend

This repository contains the Spring Boot API for a vocabulary flashcard app. See [README.md](README.md) for the app overview, API surface, and review schedule.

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
- Keep tests independent of live cloud services. Gradle selects the `test` profile. `config/TestS3Config` supplies mock `DynamoDbClient`, `S3Client` and `GeminiService` beans. The Docker image build skips tests, so it is not a substitute for the Gradle checks.
- [CI](.github/workflows/ci.yml) builds the application. The AWS infrastructure definitions in `terraform/java_backend/` are separate from local development. Do not apply infrastructure changes as part of routine verification.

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

## Deploy to EC2 with Caddy

The `terraform/java_backend` stack creates one Amazon Linux 2023 x86-64 instance, an Elastic IP, an ECR repository and an instance role. Caddy obtains and renews a free HTTPS certificate for your domain. There is no load balancer or Route 53 hosted zone. Docker restarts the containers after a reboot. This is a single-server deployment: instance failure and deployments can cause downtime. EC2, public IPv4, EBS, ECR and application services incur charges; an allocated Elastic IP is billed even while idle.

Review Terraform plans before applying them. An AMI change or an explicit instance replacement loses the instance's local files and Caddy certificate data.

Prerequisites: a domain you control, AWS CLI, Terraform, Docker with Buildx, the Session Manager plugin for the AWS CLI, and existing DynamoDB tables and S3 bucket in the selected region. The stack uses the default VPC and requires a subnet with an internet gateway and outbound access. It creates no tables, bucket or DNS records. The deploying AWS principal needs permissions to provision these resources, push to ECR and start an SSM session. The instance uses IMDSv2 and has no inbound SSH rule.

To check the infrastructure configuration without creating resources, run `terraform -chdir=terraform/java_backend test` after initialization. The mocked-provider tests require Terraform 1.7 or newer.

1. Create an untracked `terraform/java_backend/deployment.tfvars`:

   ```hcl
   region         = "us-west-2"
   s3_bucket_name = "your-existing-image-bucket"
   # Optional: set table_names if they differ from the defaults in variables.tf.
   ```

   Then review the plan and apply it when ready:

   ```sh
   cd terraform/java_backend
   terraform init
   terraform plan -var-file=deployment.tfvars -out=deployment.tfplan
   terraform apply deployment.tfplan
   ```

   Treat the state and saved plan as sensitive. At the DNS provider, add an **A record** for the API hostname pointing to `terraform output -raw public_ip` (the Elastic IP). For `api.example.com`, the record name is typically `api`. If this hostname has a stale AAAA record, remove it or point it at a working IPv6 endpoint. Do not disturb records for other services. DNS is managed outside Terraform. Allow time for propagation before starting Caddy; certificate issuance requires the hostname to resolve to this instance and ports 80 and 443 to be reachable. The Elastic IP remains stable across instance stops and starts while allocated; releasing or replacing it requires a DNS update.

   Create the non-secret SSM `String` parameter independently of Terraform, using the intended API hostname:

   ```sh
   aws ssm put-parameter --region us-west-2 \
     --name "$(terraform output -raw site_parameter_name)" --type String \
     --value "api.example.com"
   ```

   The deployment script reads this parameter on every deployment. To change the hostname later, update the SSM parameter with `--overwrite`, update DNS, then rerun the script with the current image tag. Terraform does not manage or restore the parameter value, and destroying the stack does not delete it. Caddy is recreated when its hostname changes; expect a short interruption while the certificate is issued.

2. Store runtime secrets as one SSM Parameter Store `SecureString`, using the default AWS-managed SSM encryption key. On your own machine, create a private temporary file containing only these lines, substituting your actual values:

   ```dotenv
   JWT_SECRET=<base64-secret-with-at-least-32-decoded-bytes>
   GEMINI_MODEL=<model>
   GEMINI_API_KEY=<api-key>
   ```

   Keep `JWT_SECRET` stable across deployments or existing sessions will become invalid. Do not include AWS access keys: the app uses the instance role. Store the file without committing it, then upload and securely remove your local copy according to your environment's practices:

   ```sh
   aws ssm put-parameter --region us-west-2 \
     --name "$(terraform output -raw app_parameter_name)" --type SecureString \
     --value file://path/to/private-app.env
   ```

   Use `--overwrite` when updating the parameter, then redeploy to refresh the running container. The default key is assumed; a customer-managed KMS key needs additional permissions. Do not put secrets in Terraform variables, user data, shell history, or Session Manager command logs.

3. From the repository root, build the tested app image for the instance's x86-64 architecture and push it. Use a new tag for every image; the ECR repository enforces immutable tags. Substitute your region and a unique tag:

   ```sh
   ./gradlew clean build
   repo=$(terraform -chdir=terraform/java_backend output -raw ecr_repository_url)
   tag="$(git rev-parse --short=12 HEAD)-$(date -u +%Y%m%d%H%M%S)"
   aws ecr get-login-password --region us-west-2 | docker login --username AWS --password-stdin "${repo%%/*}"
   docker buildx build --platform linux/amd64 --push -t "$repo:$tag" .
   printf 'Image tag: %s\n' "$tag"
   ```

4. Wait for cloud-init to finish and the instance to show as online in Systems Manager. Start a Session Manager session, then deploy the tag printed above:

   ```sh
   aws ssm start-session --region us-west-2 --target "$(terraform -chdir=terraform/java_backend output -raw instance_id)"
   # Inside the session:
   sudo /opt/flashcard/deploy.py YOUR_IMAGE_TAG
   sudo docker ps
   sudo docker logs --tail 100 flashcard-app-1
   ```

   The Compose project name is normally `flashcard`; confirm actual names with `sudo docker ps`. Check `https://api.example.com/actuator/health` using your own hostname. If startup fails, inspect the app and Caddy container logs and `/var/log/cloud-init-output.log`. Bootstrap installs Docker and Compose from the internet and runs only on first boot.

For later releases, repeat steps 3 and 4. Redeploy an earlier tag to roll back the image; this does not roll back data or secrets. Runtime configuration is fetched from Parameter Store at deployment time and written root-readable on the instance; existing containers restart from their stored configuration after a host reboot. Terraform intentionally ignores subsequent user-data changes to prevent routine edits from replacing the server. Update the running instance's bootstrap-generated files separately; a newly replaced instance receives the current bootstrap. Protect access to the instance, Parameter Store, ECR and Session Manager. Container logs are rotated locally; configure external monitoring and a host-patching routine for your needs.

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
