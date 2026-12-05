# Read-in

Spring Boot 3 backend with PostgreSQL, MyBatis-Plus, Flyway, JWT authentication and S3-compatible object storage.

## Requirements

- JDK 21 (set `JAVA_HOME` to the JDK).
- Docker with Linux containers running.
- Maven is provided by `backend/mvnw` and `backend/mvnw.cmd`.

## Run Locally (PowerShell)

From the repository root:

```powershell
docker compose up -d --wait
$env:JWT_SECRET = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
cd backend
.\mvnw.cmd spring-boot:run
```

The server listens at `http://localhost:8080`. Flyway creates the `users` and `books` tables on first startup.
Keep the same secret across restarts to preserve token validity. Never commit a real secret.
`JWT_SECRET` is a Base64-encoded random key of at least 32 bytes; `JWT_EXPIRATION` is in seconds (default: 3600).

The Compose defaults are for local development only and expose PostgreSQL only on `127.0.0.1`.
Override `POSTGRES_HOST`, `POSTGRES_PORT`, `POSTGRES_DB`, `POSTGRES_USER` and `POSTGRES_PASSWORD` as needed.
Set matching environment variables in the shell that starts Compose and Spring Boot. A Compose `.env` file is not automatically loaded by Spring Boot.

## Object Storage

SeaweedFS provides the local S3 API at `http://localhost:8333` and persists data in the `seaweedfs_data` volume.
The port is bound to loopback only. Its development credentials are in `infra/seaweedfs/s3.json` and are not suitable for production.
Override `S3_ENDPOINT`, `S3_ACCESS_KEY`, `S3_SECRET_KEY`, `S3_BUCKET`, `S3_REGION`, `S3_PATH_STYLE_ACCESS` and
`S3_PRESIGNED_URL_TTL` for other environments. If credentials change, update both the SeaweedFS JSON identity and the Spring environment.

The `read-in-books` bucket is created lazily on the first upload. The backend accesses storage only through
`FileStorageService`; SeaweedFS-specific details stay inside `S3StorageService`.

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
