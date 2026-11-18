# Keep-alive polling (design)

## Intent
The tablet polls `/metrics` every 0.5 s and opens a new TCP connection each time (`fetch()` always calls `c.disconnect()`). Reuse one connection for the poll loop.

## Goals / non-goals
- Goal: poll loop reuses a pooled connection.
- Non-goals: server-stamped timestamps, a new protocol, a changed `/metrics` format. Rate jitter from the tablet clock stays.

## Approaches
1. Keep-alive HTTP: chosen. `HttpURLConnection` already pools; stop disconnecting after a good response.
2. SSE / WebSocket stream: lower latency, but needs a new server path, reconnect logic and parser. Overkill at 0.5 s.
3. Raw TCP push: same cost as 2 plus a new discovery handshake.

## Design
- `PrometheusMetricSource.fetch()`: skip `c.disconnect()` after a fully read 200 response. Keep it on error, timeout, non-200 and oversize body, so a bad socket never returns to the pool. The 3 s watchdog still force-closes a hung socket.
- Scan probes keep `disconnect()`: each hits a different host, pooling would hold up to 254 idle sockets.
- Server unchanged: Node's default 5 s keep-alive idle timeout exceeds the 0.5 s poll.
- Failure detection unchanged: a stale or dead socket makes `fetch()` return null, so the existing `fails`/backoff path applies. After a backoff over 5 s the server has dropped the idle socket, so the first poll may fail once on a fresh connect; the loop treats that as a normal drop.
- Verify on the tablet: one ESTABLISHED connection persists across polls (`ss -tn` on the PC, or a constant remote port in the server's request log).

## Left to the builder
How `fetch()` tells scan from poll (a flag parameter is fine).
