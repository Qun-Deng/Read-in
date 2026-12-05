# Read-in

Spring Boot 3 backend with PostgreSQL, MyBatis-Plus, Flyway and JWT authentication.

## Requirements

- JDK 21 (set `JAVA_HOME` to the JDK).
- Docker with Linux containers running.
- Maven is provided by `backend/mvnw` and `backend/mvnw.cmd`.

## Run Locally (PowerShell)

From the repository root:

```powershell
docker compose up -d --wait postgres
$env:JWT_SECRET = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
cd backend
.\mvnw.cmd spring-boot:run
```

The server listens at `http://localhost:8080`. Flyway creates the `users` table on first startup.
Keep the same secret across restarts to preserve token validity. Never commit a real secret.
`JWT_SECRET` is a Base64-encoded random key of at least 32 bytes; `JWT_EXPIRATION` is in seconds (default: 3600).

The Compose defaults are for local development only and expose PostgreSQL only on `127.0.0.1`.
Override `POSTGRES_HOST`, `POSTGRES_PORT`, `POSTGRES_DB`, `POSTGRES_USER` and `POSTGRES_PASSWORD` as needed.
Set matching environment variables in the shell that starts Compose and Spring Boot. A Compose `.env` file is not automatically loaded by Spring Boot.

## Endpoints

| Method | Path | Request |
| --- | --- | --- |
| POST | `/api/auth/register` | `username`, `password`, optional `nickname` |
| POST | `/api/auth/login` | `username`, `password` |
| GET | `/api/auth/me` | `Authorization: Bearer <token>` header |

Responses use `{code, message, data}`. Registration returns no user data; login returns a token and public user fields.
Usernames contain 3-20 characters; passwords contain 6-32 characters and must fit BCrypt's 72-byte UTF-8 limit.
Nicknames are optional and limited to 50 characters. Password hashes are never returned by these endpoints.
Invalid credentials return HTTP 400 with the same message for an unknown username and a wrong password.
Missing, invalid or expired JWTs return HTTP 401. Tokens expire naturally; logout/revocation is outside this module's scope.

## Tests

With Docker running, execute from `backend`:

```powershell
.\mvnw.cmd test
```

The tests use `@SpringBootTest`, MockMvc and a disposable PostgreSQL Testcontainer, not the local development database.
The test JWT key is generated in memory. No `JWT_SECRET` or running Compose database is required for tests.
Transactional tests roll back automatically; the concurrent-registration test explicitly cleans its user.
Coverage includes registration, BCrypt, duplicate/concurrent usernames, login, JWT validation, current-user isolation and context cleanup.
