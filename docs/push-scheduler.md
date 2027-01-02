# Server-side push scheduling

The PostgreSQL reservation remains the source of truth. Each enabled schedule has one
durable next occurrence. V19 adds an indexed earliest-time lookup and a
payload-free PostgreSQL notification on queue changes and delivery state updates.
The listener registers before reading the queue; notifications are hints and
are delivered after commit. On reconnection or five seconds without a signal,
the scheduler checks the database again. It wakes earlier when an actual
deadline is closer. The fixed reconciliation timeout is not a promised delivery SLA.

One dedicated scheduling thread acquires due work only up to the available
in-flight capacity. It does not wait for FCM responses. The current conservative
per-instance starting limit is 32 concurrent claims including result persistence,
with four dedicated HTTP executor threads and two dedicated database completion threads. Tune these independently using
load tests and FCM project quotas rather than the Firebase SDK list limit.
A PostgreSQL listener consumes one autocommit pool connection; reserve capacity
for scheduling, completion and API traffic. No separate worker server or message
broker is needed initially.

Validate the claim immediately before sending, including current schedule,
account ownership, session and deadline. No external HTTP I/O takes place in
a DB transaction. A bounded HTTP request timeout and TTL prevent intentionally
sending a stale alert. The existing policy retries explicit 429 responses
eligible under Retry-After using 60/120-second delays, at most three attempts
and never beyond expiry. Invalid UNREGISTERED targets are removed only when
the subscription still matches; other failures, including ambiguous transport
failures, are terminal to avoid blind duplicate sends. A crash after claim
does not repeat the ambiguous send; unresolved claimed/retry rows become terminal
failures after expiry and the durable job advances.
A crash before the claim leaves the original due reservation intact.

Callbacks persist each result using its claim ID, release capacity only after
persistence, and record batch total, sent, retry, failed and skipped counts.
Failure/retry rows log the random batch correlation ID, one-based position and
attempt number without any user, device, title or token data. Final failures
and uncertain result persistence invoke the existing Discord alert path with
its cooldown. No live push or webhook tests are performed against real users.

Metrics measure scheduled-to-request-start and scheduled-to-FCM-acceptance lag
(tring.push.dispatch.lag, tring.push.accepted.lag) and result counts; these do
not measure delivery time at the device. Tune pool sizes and eventual process
separation from measured lag, backlog and resource usage. The DB claim/notification
boundary permits moving the dispatch module into its own process later, without
making the HTTP API own the execution lifecycle. Multiple instances must retain
the same database fencing and rate/concurrency controls. V19 does not change
old V18 app columns, functions or delivery identity; older instances can continue
to read/write the queue under the additional transactional wake triggers.
