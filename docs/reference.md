# Reader and API Reference

[架构与边界](architecture.md) · [运行与演示](run-and-demo.md) · [入口清册](part6/entrypoints.md)

Read-in is a desktop web app for browser windows at least 1024 CSS pixels wide.
It pairs a paginated EPUB reader with a scope-aware reading agent. The reader always has a visible
boundary: **已读防剧透** (read so far), **当前章**, **整本书**, or **联查全书架**. The book companion and the
library assistant share the same streaming agent, evidence registry, citation filter and durable trace.

## Reader Features

- **Reading home**: open the last book, see its chapter when indexed, or upload an EPUB directly.
  With an empty shelf, opening the bundled three-chapter sample 《夜的图书馆》 explicitly imports it
  through the normal upload endpoint. This does not seed progress, annotations or chat. Read the
  first chapter, then select 林舟 in the second chapter to check the earlier introduction.
  The reader rechecks the 48-hour recap rule against the restored page before starting a requested recap.
- **EPUB reader**: paginated layout, virtual page numbers, progress restoration and chapter navigation.
- **Desktop reader tools**: search within the current reading boundary or explicitly search the full
  EPUB, preview hits, navigate jump history, filter highlights, save browser-local bookmarks and
  customize line spacing, text width and focus mode.
- **Citation previews**: both the inline answer and the full conversation keep the reading position
  and the conversation open while checking a source. A chapter-only match is labelled as such.
- **Inline companion**: in read-so-far mode the selection shortcuts open a short answer beside the text.
  Inspect a source, return to the original page or continue in the same conversation.
- **Resume recap**: after at least 48 hours away, a restored in-progress book offers a skippable recap.
  Only the reader's explicit request starts generation. See [reader behavior and limits](inline-reading.md).
- **Linked reading**: branch a cited passage or verified selection into a separate, explicitly authorized
  shelf conversation. Pick another book, compare passages with optional highlights, and review a
  reflection draft before saving it to the original book. See [workflow and limits](linked-reading.md).
- **Book companion**: per-book conversations with history, deletion, scope-specific quick prompts, and a
  spoiler guard that withholds later chapters and page positions.
- **Library assistant**: cross-book Q&A, notes, graph exploration and plans. It can be narrowed to one book
  as **整本** or **已读防剧透**.
- **Evidence labels**: each completed answer states whether it is supported by 书内原文, 读者笔记, 联网资料,
  or no book evidence (通识或推断).
- **Durable traces**: tool/node steps are stored in `agent_runs` / `agent_run_steps` and replayed when a
  conversation is reopened, using the same user-facing filter as the live stream.
- **Parse status**: each book exposes `parseStatus` (PENDING/PARSING/INDEXING/READY/FAILED); plan generation is
  blocked while an automatically included reading book is not READY.

## Endpoints

Book conversations and the library assistant use `POST /api/agent/stream` (`done.content`).
Chapter review still uses `POST /api/books/{bookId}/chat/stream` (`done.answer`).
For the unified Agent, retry a lost response with the same
`requestId` and unchanged input to replay a committed answer without running the model again.
SSE error 409 signals an active or incompatible request; 410 means that attempt failed and cannot be
replayed. Only explicit regeneration starts a new attempt. Clients confirming a card through
`POST /api/agent/proposals/confirm` send its originating `requestId` and zero-based `actionIndex`
alongside `type` and `payload` to receive the same receipt on repeat confirmation.
See [stream lifecycle and failure recovery](agent-lifecycle.md).

**Frozen compatibility APIs:** `/api/profile/**` and `POST /api/assistant/stream`. This does not retire
assistant session management or the separate chapter review protocol. See [consumers](cleanup.md).

| Method | Path | Request |
| --- | --- | --- |
| POST | `/api/auth/register` | `username`, `password`, optional `nickname` |
| POST | `/api/auth/login` | `username`, `password` |
| POST | `/api/auth/renew` | Active login required; returns a replacement token or null if no extension is available |
| GET | `/api/auth/me` | `Authorization: Bearer <token>` header |
| POST | `/api/books/upload` | Authenticated `multipart/form-data` with EPUB field `file` |
| GET | `/api/books` | Authenticated paginated bookshelf with `status` and `keyword` filters |
| GET | `/api/books/{id}` | Return one owned book's metadata |
| PATCH | `/api/books/{id}/status` | Authenticated JSON body with `status` |
| DELETE | `/api/books/{id}` | Authenticated deletion of the book and stored object |
| GET | `/api/books/{id}/url` | Authenticated temporary download URL |
| GET | `/api/books/{id}/file` | Authenticated EPUB byte stream for the in-browser reader |
| PUT | `/api/books/{bookId}/progress` | Upsert authenticated EPUB reading progress |
| GET | `/api/books/{bookId}/progress` | Return the latest authenticated reading progress |
| POST | `/api/books/{bookId}/sessions` | Append an idempotent authenticated reading session |
| GET | `/api/reading/stats/summary?tz=Asia/Shanghai` | Return authenticated total, today and session statistics; "today" is computed in the reader's IANA `tz` (default `reading.default-zone`) |
| GET | `/api/reading/stats/heatmap?days=30&tz=Asia/Shanghai` | Return authenticated daily reading totals ending on the reader's local today |
| GET | `/api/reading/stats/patterns?period=WEEK&date=2026-11-30` | Reading totals by day, book and local start hour |
| POST | `/api/reading/reviews` | Reflect on a day or week of reading |
| GET | `/api/profile` | Return the authenticated reader's profile and explicit preferences |
| POST | `/api/profile/preferences` | Create an idempotent explicit profile preference |
| PUT | `/api/profile/preferences/{facetId}` | Update an owned explicit profile preference |
| DELETE | `/api/profile/preferences/{facetId}` | Delete an owned explicit profile preference |
| POST | `/api/profile/refresh` | Refresh evidence-backed inferred profile facets |
| GET | `/api/profile/advice` | Return profile advice for legacy consumers |
| POST | `/api/plans/proposals` | Generate an idempotent initial reading-plan proposal |
| GET | `/api/plans/book-limit` | Combined limit for automatically included reading books and selected unread books |
| POST | `/api/plans/replan-proposals` | Evaluate adherence and draft a future-only re-plan |
| GET | `/api/plans/proposals/{proposalId}` | Return one owned proposal and its current status |
| POST | `/api/plans/proposals/{proposalId}/confirm` | Validate and activate an owned pending proposal |
| POST | `/api/plans/proposals/{proposalId}/reject` | Reject an owned pending proposal |
| GET | `/api/plans/active` | Return the authenticated user's active plan |
| GET | `/api/plans/{planId}` | Return one owned plan and its reading items |
| PATCH | `/api/plan-items/{itemId}` | Set one ACTIVE-plan item to `PLANNED`, `COMPLETED` or `SKIPPED` |
| POST | `/api/books/{bookId}/notes` | Create a private note on an owned book |
| GET | `/api/books/{bookId}/notes` | Page through private notes for an owned book |
| GET | `/api/books/{bookId}/notes/export` | Download one book's notes as UTF-8 Markdown |
| GET | `/api/notes` | Search the authenticated user's notes across books |
| PATCH | `/api/notes/{noteId}` | Update an owned note |
| DELETE | `/api/notes/{noteId}` | Delete an owned note |
| POST | `/api/books/{bookId}/reflections` | Write a 读后札记 for a chapter (`spineIndex`, reader 1-based) or the whole book (`spineIndex: null`) |
| GET | `/api/reflections?bookId=&page=1&size=20` | List the user's reflections, newest first, optionally for one book (size ≤ 50) |
| PATCH | `/api/reflections/{id}` | Rewrite an owned reflection |
| DELETE | `/api/reflections/{id}` | Delete an owned reflection |
| GET | `/api/books/{bookId}/parse-status` | Return the authenticated book AI-indexing status |
| POST | `/api/books/{bookId}/parse-retry` | Retry a failed AI-indexing job for an owned book |
| POST | `/api/books/{bookId}/chat` | Generate a grounded answer over the owned book index |
| POST | `/api/books/{bookId}/chat/stream` | Stream a grounded answer as authenticated SSE events |
| GET | `/api/books/{bookId}/chat/sessions` | List the authenticated user's recent conversations for one owned book |
| GET | `/api/books/{bookId}/chat/sessions/{sessionId}` | Return one owned conversation with messages and citations |
| GET | `/api/home?tz=Asia/Shanghai` | Reading home: recent activity, chapter and indexing state, last finished book when all are finished, notes, reflection, latest cross-book pair, concepts, counts and local reading rhythm |
| POST | `/api/assistant/stream?tz=` | **Deprecated, frozen.** 伴读助手 (SSE: `meta`, `context`, `token`, `done` \| `error`): one bounded, read-only agent run over the whole library — notes, reflections, passages, reading overview, knowledge graph — answered with `[N#]`/`[R#]`/`[C#]` citations; plan changes come back as a proposal to confirm |
| GET | `/api/assistant/sessions`, `/api/assistant/sessions/{id}` | 伴读助手 conversations and their messages with citations and proposed actions |
| PATCH | `/api/assistant/sessions/{id}` | Rename an owned 伴读助手 conversation (`title`, 1–100 chars) |
| DELETE | `/api/assistant/sessions/{id}` | Delete an owned 伴读助手 conversation and its messages |
| GET | `/api/graph?bookId=&concepts=40` | 互文图谱: without `bookId`, books, the concepts they share and book-to-book relation counts; with `bookId`, that book's notes, reflections, concepts and relations (far ends included). `concepts` is 1–120 |
| GET | `/api/notes/{noteId}/links` | Relations of one owned note, seen from that note |
| DELETE | `/api/graph/links/{linkId}` | Remove a relation; the same pair is not suggested again |
| GET | `/api/settings/deepseek` | Return whether personal DeepSeek chat is enabled, selected model and key suffix |
| PUT | `/api/settings/deepseek` | Save or update personal DeepSeek model (`deepseek-flash` / `deepseek-v4-pro`) and encrypted API key |
| DELETE | `/api/settings/deepseek` | Remove personal DeepSeek API key and restore the system chat model |
| GET | `/api/ai/usage/summary?days=30` | Authenticated AI Gateway usage, cost, TTFT, and breakdowns by phase, model, and task |
| GET | `/api/ai/usage/runs/{runId}` | Per-run AI Gateway call breakdown (foreground and async `TITLE`/`MEMORY` attribution) |
| GET | `/api/ai/budget` | Current user's daily/monthly spend vs configured budget limits and soft-degrade status |
| GET | `/api/agent/requests/{requestId}` | Read the current user's leased Agent turn state on any node |
| POST | `/api/agent/requests/{requestId}/cancel` | Idempotently request cancellation; a committed turn remains committed |
| GET | `/api/ai/gateway/status` | Active routing/budget flags, configured providers, routes, and per-provider circuit breaker states |

Responses use `{code, message, data}`. Registration returns no user data; login returns a token and public user fields.
Usernames contain 3-20 characters; passwords contain 6-32 characters and must fit BCrypt's 72-byte UTF-8 limit.
Nicknames are optional and limited to 50 characters. Password hashes are never returned by these endpoints.
Invalid credentials return HTTP 400 with the same message for an unknown username and a wrong password.
Missing, invalid or expired JWTs return HTTP 401. Tokens expire naturally; logout/revocation is outside this module's scope.
Initial plans use chapter and chunk ranges because EPUB page numbers are not stable. Reading minutes and character counts are explicit estimates, and proposals are never activated without confirmation.
Re-planning preserves past and current-day items, changes only future dates, keeps the original plan end date, and requires the base plan version to remain active when confirmed.

EPUB uploads default to 200 MiB (set `EPUB_MAX_MB` to a positive integer before starting the backend)
and require `application/epub+zip`. The backend validates the ZIP signature,
EPUB `mimetype`, `META-INF/container.xml`, and the ZIP structure before calculating a SHA-256 hash. Duplicate content
for the same user returns HTTP 409. The object key is generated by the backend; the original filename is display-only.
The title comes from the filename. The author is read best-effort from the package document's `dc:creator`
entries (deduplicated, joined with `, `, at most 255 characters); missing or malformed metadata leaves it `null`
without rejecting the upload. Books uploaded before this field existed keep a `null` author.

Bookshelf pagination is one-based with a default size of 10 and maximum size of 100. Optional `status` values are
`UNREAD`, `READING`, and `FINISHED`; `keyword` performs a case-insensitive title search. Every query is restricted to
the authenticated user and returned in newest-first order.
Reading status updates use the book ID and authenticated user ID together. Missing books and books owned by another
user both return HTTP 404 to avoid disclosing ownership.
Book deletion removes the object from SeaweedFS before deleting the database row. If object deletion fails, the row
remains available for retry; successful repeated deletes return 404.
Download URLs are generated on demand with the configured 15-minute lifetime and are never stored in PostgreSQL.
The configured S3 endpoint must also be reachable from the reader's browser for the signed URL to work.
The reader also has an authenticated same-origin EPUB stream endpoint so the browser does not depend on S3 CORS.
The production frontend uses this endpoint; local development keeps the Vite storage proxy for fast browser testing.

Reading progress stores an opaque EPUB CFI and completion percentage. Concurrent updates use client timestamps
for last-write-wins conflict resolution. A positive percentage moves `UNREAD` books to `READING`, while 99% or more
moves the book to `FINISHED`.

Pending reading positions are kept in local storage by user and book until acknowledged.
The reader retries failed saves three times, on reconnect, and when reopening the same book.
It compares the original timestamp against server progress before restoring a pending position.
If the initial progress request fails, opening at the beginning requires an explicit choice.
Unsent question text, annotations and reflection drafts are scoped to the user and editing context
in session storage; these drafts do not follow the reader to a different device or survive closing the tab.
Both mechanisms depend on browser storage being available.

Reading sessions accept a client-generated UUID, start instant, local `readDate` and 1-7200 second duration.
Retries with the same UUID are idempotent, while reusing it with different book, duration, date, start instant
or timezone offset returns HTTP 409.
New clients also report `timezoneOffsetMinutes` so the server can retain the session's local start time.
Legacy reports without an offset remain valid but store no inferred local time.

Reading statistics are scoped to the authenticated user. Heatmap ranges accept 1-365 days and return active local
calendar dates in ascending order with summed reading seconds.

Patterns require a local calendar `date` and `period=DAY|WEEK` (Monday through Sunday containing that date).
Active dates and local start hours are ascending; books are ordered by seconds descending, then ID.
Sessions count incremental reports, not visits. Each report contributes its duration to its start date and
hour. Legacy reports without a local start count toward all totals except `hours`.

Post `{"period":"DAY","date":"2026-11-30"}` (or `WEEK`) to generate a review. The response separates
`patterns` from the model's qualitative `reflection` (null for no reading). Only aggregate statistics and
the five most-read titles with durations go to the model, not notes or passages. One result per user and
calendar period is reused while the model input is unchanged. Concurrent generation returns 409.
Model failures and timeouts (default 30 seconds, `REVIEW_TIMEOUT_MS`) allow retry.

Reading notes are private, user-owned EPUB highlights attached to a book. Each note stores a CFI range, quoted text,
optional chapter title and annotation, plus one semantic color: `YELLOW` 核心观点 (default),
`BLUE` 概念定义, `GREEN` 实践方法, `RED` 存疑 / 反驳, `PURPLE` 佳句摘抄 or `GRAY` 辅助理解.
V42 widens the existing color constraint without rewriting old highlights. Upgrade the backend
before enabling the new colors in the reader. When the reading agent retrieves an authorized
highlight, it receives the color and its meaning separately from the quoted text. Highlighting
signals attention, not agreement; an explicit annotation takes precedence over the color.
Book ownership is checked before creation.
Note lists are one-based, default to 20 items and return newest notes first.
Patch requests leave omitted fields unchanged; sending an empty string clears optional CFI or quote fields.
Notes that do not belong to the current user return HTTP 404 for update or deletion.

The note integration suite covers full note lifecycle, two-user authorization, book ownership and cascading cleanup
when the underlying book is deleted.

Uploading creates a PENDING parse job. Publication happens after commit; a broker failure leaves the job
PENDING for recovery. Use parse-retry for FAILED jobs, not to duplicate an outstanding job.

The pipeline integration suite covers PENDING, PARSING, INDEXING and READY transitions, duplicate-message
idempotency, ownership isolation and deletion during indexing against real pgvector and SeaweedFS services.

Legacy book chat (not the unified Agent) accepts a client-generated `requestId`, optional `sessionId`, `question` and optional `maxChunkIndex`.
For a chapter reflection, send `reviewSpineIndex` (1-based EPUB spine item) with the reader's thought as
`question` on either chat endpoint. The server samples up to six passages within that item, at or before
the optional inclusive book-wide `maxChunkIndex`, without embedding the question. The input token budget
may omit whole samples. This is excerpt-based, not a claim to cover every page. Reusing a request ID
with a different spine or reading boundary returns a conflict; pre-V12 questions have unknown (null) bounds.
Requests are idempotent per user and request ID. Answers are grounded in the user's own indexed chunks and persist
only citations that still belong to that user and book. Missing supporting text returns a deterministic answer
without a model call.

The streaming endpoint emits `meta`, `token`, `done` and `error` SSE events. The stream timeout is configured by
`CHAT_STREAM_TIMEOUT_MS` (default 90 seconds). Client disconnect, completion, timeout or error disposes the active
model subscription.

Follow-up questions in the same chat session include at most four recent completed messages. Conversation history is
treated as untrusted data and shares the existing input-token budget with retrieved passages. Conversation reads are
limited to the latest 20 sessions per book and the latest 100 messages per session.

Creating a note publishes a domain event through the transactional outbox. A bounded read-only agent collects
evidence from the user's other books and notes, and the model judges whether a cross-book echo is worth suggesting.

`book_chunks.embedding` is declared as `vector(1536)`. Changing `EMBEDDING_MODEL` to one with a different dimension
requires a new Flyway migration and re-indexing; `EMBEDDING_DIMENSIONS` alone only changes validation.

The model API key is backend-only. Set `OPENAI_API_KEY` in the backend process environment; never expose it through
`VITE_*` variables or collect it in the browser.

The reading integration suite exercises EPUB upload, progress conflict resolution, automatic book status changes,
idempotent session reporting, summary and heatmap aggregation, cross-user denial and cascading cleanup.

## Knowledge Graph

Every created or edited note, and every reflection, is queued through the outbox
(`KNOWLEDGE_SOURCE_SAVED` → `knowledge.source.saved.queue`). The worker asks the chat model
for up to five concepts, merges them with the reader's existing concepts by name or, with an
embedding model, by similarity (`GRAPH_CONCEPT_MERGE_SIMILARITY`, default 0.9), and skips text
that has not changed. New notes are also judged against the reader's other notes (same book and
other books) and other books' passages; relations at or above `GRAPH_LINK_MIN_CONFIDENCE`
(default 0.6) join the graph without review. A background job (`GRAPH_BACKFILL_ENABLED`,
`GRAPH_BACKFILL_INTERVAL_MS`, `GRAPH_BACKFILL_BATCH_SIZE`) indexes sources that predate the graph
or whose event was dead-lettered. Migration V19 carried saved and pending 跨书回声 over as
relations, and ignored ones as removed relations; the old `/api/echoes` endpoints are gone and
`cross_book_echoes` is kept read-only for now.
