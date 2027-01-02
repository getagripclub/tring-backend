# Upcoming notification snapshot

GET /notifications?days=30 (public API prefix /dday); bearer authentication required.
Optional days must be 1–30 and defaults to 30.
The response is a complete, uncached snapshot for the half-open time window
[from, until), computed from the server clock. A response is not a log of
previous sends. For example:

```json
{
  "from": "2027-01-02T12:00:00+09:00",
  "until": "2027-02-01T12:00:00+09:00",
  "notifications": [
    {
      "ddayId": "6f1b1c3e-8a0d-4e2a-9c3b-1d2e3f4a5b6c",
      "occurrenceDate": "2027-01-03",
      "scheduledAt": "2027-01-03T00:00:00+09:00",
      "name": "Trip"
    }
  ]
}
```

All active notification preferences are evaluated from the caller's schedules
(not the worker's next-occurrence queue). Recurrence bounds and KST notification
times follow existing dispatch semantics; no time means midnight. Hidden
schedules still notify when enabled, as with existing push dispatch. The list
is sorted by scheduledAt, then ddayId. It includes every occurrence within the
window, including multiple occurrences of the same recurring schedule.

For local synchronization, namespace the identifier (ddayId, occurrenceDate)
by account. On a successful complete response, add absent identifiers,
replace changed scheduledAt/name, and cancel existing identifiers absent
within the returned window. Do not reconcile against errors, a partial
response, or an older/out-of-order snapshot. Remove old-account reservations
on logout/account switch. Refresh on app startup/reconnect and schedule
changes; future occurrences outside the window are not a deletion signal.
Clients must respect platform reservation limits and refresh the window.

This read endpoint does not change the delivery mode, FCM queue, preference
or database schema. Do not activate local user-visible scheduling on a device
that is still receiving the existing server's user-visible pushes for the
same occurrences. Mode coordination and real device verification belong to
a separate integration step.
