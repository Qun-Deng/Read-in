# Read-in Web

Vue 3, TypeScript, Vite and Tailwind frontend for Read-in.

```powershell
npm install
npm run dev
npm test
npm run build
npm run test:e2e -- --project=desktop
```

## Current Scope

- Desktop login/registration with four horizontal quote marquees.
- Real `/api/auth/register`, `/api/auth/login` and `/api/auth/me` integration.
- Remembered sessions use localStorage; other sessions use sessionStorage.
- Refresh restores identity through `/me`. A 401 clears the session; network/server failures allow retry.
- Protected routes and an editorial bookshelf grid with title search, status filters, pagination and a reserved `/read/:bookId` entry.
- Cards show the author from EPUB `dc:creator` metadata and fall back to an explicit placeholder when it is missing.
- EPUB upload supports picker and drag/drop with upload progress. The backend sets the size limit via `EPUB_MAX_MB`.
- Cards support status updates and confirmed deletion. The reader loads EPUB content through a dev-safe storage proxy, restores and debounces reading progress, tracks active reading time with keepalive delivery, and includes a table-of-contents drawer, persisted font/theme controls and parse-status guidance.
- Selecting reader text opens a boundary-aware popover for four semantic highlight colors and optional annotations.
- Saved highlights are restored from the backend, can be revisited from the reader drawer, and support synchronized editing and deletion.
- `/notes` searches highlights across all owned books with keyword, semantic-color and book filters, then deep-links back to the exact CFI.
- Note pages and the reader drawer export a selected book as a UTF-8 Markdown attachment with safe object-URL cleanup.
- `/stats` shows four KOReader-style metrics and a dependency-free, date-complete 365-day reading heatmap.
- `/profile` manages explicit reader preferences and displays evidence-backed inferred facets with refresh and retry states.
- The plan tab creates and confirms initial plans, updates active plan-item status, evaluates manual replans, and renders future-only diffs with read-only prior versions.
- The reader AI companion combines whole-book chat with chapter review, restores owned conversation history, streams answers with stop/retry, and jumps back from verified citations.

Vite proxies `/api` to `http://localhost:8080` and local SeaweedFS URLs through `/storage`. Run the Spring Boot backend and its PostgreSQL/SeaweedFS dependencies
for real authentication. A stored token does not extend the backend JWT expiration; there is no refresh-token endpoint.
Only the token is persisted, not the password or user profile. Logout clears browser state and cached queries,
but does not revoke the stateless token on the server.

## Verification

Unit tests cover form validation, API contracts, persistence, 401 cleanup, bookshelf rendering/filtering, upload validation and parse polling.
Browser tests use mocked API responses by default and preserve the desktop visual/marquee checks.
Set `E2E_PORT` when the default dev port is already occupied, for example
`$env:E2E_PORT = "5174"; npm run test:e2e`.
The browser is Edge on Windows and Playwright's bundled Chromium elsewhere (`npx playwright install chromium` once);
set `PW_CHANNEL` (for example `chrome` or `msedge`) to override. CI runs the mocked suite on every PR.

For an opt-in real-backend browser smoke test, use a disposable local database and set `AUTH_SMOKE_USER` to a fresh
username (3-20 characters) before running the desktop tests. It creates that account and checks duplicate registration,
wrong-password login, successful login, refresh and logout. Remove the test account from the disposable database afterwards.
Without this variable, only the real-backend smoke test is skipped. Never run it against production.
