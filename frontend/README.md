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
