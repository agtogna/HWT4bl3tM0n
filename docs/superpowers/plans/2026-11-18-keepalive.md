# Keep-alive polling Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The poll loop reuses one pooled TCP connection instead of opening a new one every 0.5 s.

**Architecture:** `HttpURLConnection` pools sockets when the body is fully read and `disconnect()` is not called. `fetch()` gets a `reuse` flag; only the poll call passes it, and it skips `disconnect()` only after a fully read, parsed 200.

**Tech Stack:** Kotlin, `java.net.HttpURLConnection` (API 24), Node `http` server (unchanged).

**Spec:** `docs/superpowers/specs/2026-11-18-keepalive-design.md`

## Global Constraints

- Scan probes keep `disconnect()` (254 hosts must not leave idle sockets).
- `disconnect()` stays on error, timeout, non-200 and oversize body paths.
- 3 s watchdog, 64 KiB body cap, no redirects: unchanged.
- No server change. No new unit test (connection lifecycle); verify on the tablet.

## Review Focus

- Oversize body (`readCapped` returns null): must still disconnect, never pool a half-read socket.
- Non-200 response: must still disconnect.
- Server restart: next poll fails or retries once, then recovers; backoff path unchanged.

---

### Task 1: Reuse the connection on successful polls

**Files:**
- Modify: `app/src/main/java/tech/gdservices/hwt4bl3tm0n/PrometheusMetricSource.kt:181-189` (`fetch`) and `:231` (poll call)

**Interfaces:**
- Produces: `private fun fetch(target: String, reuse: Boolean = false): Prom?`. `scan()` keeps calling `fetch(u)`; `metrics()` calls `fetch(base, reuse = true)`.

- [ ] **Step 1: Change `fetch`.** Add the `reuse` parameter. Inside the `try`, keep a local `var pooled = false`; set `pooled = reuse` only when the status is 200 and `readCapped` returned non-null (body read to EOF). In `finally`, always `abort.cancel(false)`, and call `c.disconnect()` only when `!pooled`. Add one comment line saying the socket goes back to the pool only after a fully read 200.

- [ ] **Step 2: Pass `reuse = true` at the poll call** (`val cur = fetch(base, reuse = true)`).

- [ ] **Step 3: Build and unit tests**

Run: `JAVA_HOME=/home/linuxbrew/.linuxbrew/Cellar/openjdk@17/17.0.21.0.3/libexec ./gradlew :app:assembleDebug :app:testDebugUnitTest` (via a visible terminal tab, teed to a logfile)
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Verify on the tablet.** Follow AGENTS.md "Manual test". With the app polling, run `ss -tn state established '( sport = :9100 )'` on the PC.
Expected: one connection from the tablet IP whose remote port stays the same across several seconds, and the server log shows the same remote port per request line. Then stop the server and restart it: cards go `n/a`, then recover.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/tech/gdservices/hwt4bl3tm0n/PrometheusMetricSource.kt
git commit -m "feat: reuse connection for metrics polling"
```
