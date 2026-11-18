# PC Metrics over HTTP (Prometheus PoC) Design

- Intent: show live PC stats on the tablet dashboard; PoC, trusted LAN.
- Non-goals: auth/TLS, settings UI, SD card card for the PC, non-Linux server, Prometheus scraping features beyond `/metrics`.
- Approaches: (a) server exports counters, app computes rates **(chosen)**; (b) server computes rates (stateful, couples to app poll interval); (c) settings screen for host (more than a PoC needs).
- Left to builder: parser internals, timeouts (~1 s), file layout inside the files named below.

Decisions: same-LAN HTTP (cleartext, no auth); hardcoded URL constant; server exports cumulative counters, app computes rates.
