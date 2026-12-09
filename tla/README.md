# Model checks

`RefreshRotation` models a batch of requests for the same valid refresh token: at most one request issues a replacement, and reuse leaves no active replacement in that family. It treats a committed database transaction as one step; it is not a check of JDBC or database locking. `AuthEndpointTest` separately checks the real HTTP and database behavior.

Download the official [TLC 1.7.4 JAR](https://github.com/tlaplus/tlaplus/releases/tag/v1.7.4) to `~/.cache/tla/tla2tools-v1.7.4.jar` (or set `TLC_JAR`), then run `./scripts/check-tla.sh` with Java on your path. The runner verifies the pinned checksum and checks one and three callers.

The required pull-request `build` check runs both cases and fails if TLC reports an error or an invariant violation.

To verify that the properties reject plausible defects, use the optional `formal-verify` mutation runner:

```sh
python3 <skill-dir>/scripts/mutate.py "$PWD/tla/RefreshRotation.mutations"
```

The mutations remove the exclusive claim and simulate rollback of the family revocation.
