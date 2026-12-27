# Model checks

`RefreshRotation` models a batch of requests for the same valid refresh token: at most one request issues a replacement, and reuse or logout leaves no active replacement in that family. It treats a committed database transaction as one step; it is not a check of JDBC or database locking. `AuthEndpointTest` separately checks the real HTTP and database behavior.

Download the official [TLC 1.7.4 JAR](https://github.com/tlaplus/tlaplus/releases/tag/v1.7.4) to `~/.cache/tla/tla2tools-v1.7.4.jar` (or set `TLC_JAR`), then run `./scripts/check-tla.sh` with Java on your path. The runner verifies the pinned checksum and checks one and three callers for refresh rotation, then checks the schedule model.

The required pull-request `build` check runs all cases and fails if TLC reports an error or an invariant violation.

To verify that the properties reject plausible defects, use the optional `formal-verify` mutation runner:

```sh
python3 <skill-dir>/scripts/mutate.py "$PWD/tla/RefreshRotation.mutations"
```

The mutations remove the exclusive claim and simulate rollback of the family revocation and a logout that misses the active descendant.

`ScheduleProjection` models the D-Day list and monthly calendar as two public
views of the same records. TLC interleaves creation, month moves, deletion,
and rejected foreign/missing-record requests for two users with one and two
D-Days. The invariant compares every user's calendar in each month to the
rows visible in that user's list. The calendar variable is an abstraction,
not a claim that the application maintains a separate cache or index.

`ApiContractTest` checks the same transitions through HTTP against the real
test database. The model does not cover date parsing, paging, JDBC isolation,
or recurrence rules not yet merged into main. Use the same mutation runner
with `tla/ScheduleProjection.mutations` to verify that the invariant catches
a stale result after a move or a denied request that changes both views consistently.
