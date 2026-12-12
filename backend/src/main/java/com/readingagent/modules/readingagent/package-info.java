/**
 * Single unified conversational Reading Agent for Read-in (RFC v2.0).
 *
 * <p>Architecture boundaries:
 * <ul>
 *   <li><strong>Conversational Agent</strong> ({@code modules/readingagent}): handles all reader-facing
 *       companion interactions across {@code SELECTION}, {@code CHAPTER}, {@code READ_SO_FAR},
 *       {@code WHOLE_BOOK}, and {@code LIBRARY} granularities via native Spring AI 1.1 tool calling,
 *       scope-aware heterogeneous context assembly, spoiler-safe reading-position bounds, and
 *       Human-in-the-Loop action confirmation ({@code POST /api/agent/proposals/confirm}).</li>
 *   <li><strong>Deterministic Domain Workflows</strong> ({@code modules/echo}, {@code modules/profile},
 *       {@code modules/plan}, {@code modules/review}, {@code modules/graph}): non-conversational
 *       background pipelines and deterministic allocators invoked by events, schedules, or explicitly
 *       triggered through the Reading Agent's tools.</li>
 * </ul>
 */
package com.readingagent.modules.readingagent;
