# Read-in Web

Vue 3, TypeScript, Vite and Tailwind frontend for the reading workspace.

## Commands

```powershell
npm install
npm run dev
npm test
npm run build
npm run test:e2e
```

The Vite development server proxies `/api` to `http://localhost:8080`.
Set `VITE_API_BASE_URL` only when the API is served from a different origin.

## Structure

- `src/app`: router and layouts
- `src/shared`: typed HTTP/SSE clients and reusable UI
- `src/features/auth`: session lifecycle and authentication screen
- `src/features/library`: bookshelf experience
- `src/features/notes`: reading notes
- `src/features/stats`: reading statistics

Authentication is hydrated from `/api/auth/me`; a `401` clears the persisted session once and returns to the login route.

The library connects to the real bookshelf endpoints and supports paginated title search, reading-status filters,
EPUB upload, deletion, status updates, parse-status polling and failed-parse retries. Parse and progress details are
fetched once for the visible page rather than creating one timer per card.

`npm run test:e2e` expects the Spring Boot API on `http://localhost:8080`; the test creates isolated users and books.

The reader lazy-loads `epub.js` behind `EpubReaderEngine`. It restores CFI progress, saves relocated pages after a
debounce, records active reading sessions with idempotency keys, persists theme/font preferences locally, and exposes
the EPUB table of contents without leaking reader-library APIs into the rest of the application.

The notes center searches across books, edits/deletes existing notes and exports the active filtered page as Markdown.
The statistics page combines summary metrics, finished-book counts and a locally date-filled reading heatmap.
