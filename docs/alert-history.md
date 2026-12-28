# Administrator alert history

The existing backend Discord alert path records a row for each accepted, cooldown-filtered event in `admin_alert`. HTTP 5xx, holiday sync failure, encryption backfill failure, and new alert categories share this path. A future administrative page can sort by `occurred_at DESC, id`; no public or user-facing query endpoint is introduced.

Only a generated event UUID, stable category code, UTC occurrence time, delivery status and completion time are retained. The webhook URL, request body, token, user identifier, exception and raw log are not persisted. The runtime role can read/insert and update delivery status/time only; it cannot rewrite occurrence details or delete alert history.

The worker inserts PENDING before the delivery attempt and records SENT, FAILED or DISABLED (webhook missing/invalid). PENDING after a restart means delivery is unconfirmed, not necessarily unsuccessful. The operation is best-effort: database errors cannot prevent sending a Discord alert, and Discord errors cannot erase stored history. Raw exception details are not logged. The same five-minute per-category cooldown and bounded queue are used; events coalesced or dropped by overload are not stored as individual rows. The request thread never waits on database or network I/O. A future retention policy and privileged admin endpoint are separate tasks; the table must not be mistaken for a complete audit log.

This independent change uses the next main migration V9. Unpublished parallel migrations must be rebased and renumbered after the first PR merges; do not edit already-applied migrations.
