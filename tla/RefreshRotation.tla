---- MODULE RefreshRotation ----
EXTENDS Naturals, FiniteSets

\* AuthService.kt:67-94 and RefreshTokenRepository.kt:68-99.
\* A bounded batch of requests presents the same initially active, unexpired token.
\* Rotate represents the committed conditional SQL claim plus child insertion.
\* Reuse represents the committed family update despite the 401.
\* Logout is a committed family revocation, serialized with rotation and replay.
\* No expiry, downstream refresh, DB isolation internals, or JWT encoding.
CONSTANT Requests

VARIABLES claimed, issued, rejected, activeChildren, loggedOut
vars == <<claimed, issued, rejected, activeChildren, loggedOut>>

Init == /\ claimed = FALSE
        /\ issued = {}
        /\ rejected = {}
        /\ activeChildren = {}
        /\ loggedOut = FALSE

Rotate(r) == /\ r \notin (issued \cup rejected)
             /\ ~claimed
             /\ claimed' = TRUE
             /\ issued' = issued \cup {r}
             /\ activeChildren' = activeChildren \cup {r}
             /\ UNCHANGED <<rejected, loggedOut>>

Reuse(r) == /\ r \notin (issued \cup rejected)
            /\ claimed
            /\ rejected' = rejected \cup {r}
            /\ activeChildren' = {}
            /\ UNCHANGED <<claimed, issued, loggedOut>>

Logout == /\ ~loggedOut
          /\ loggedOut' = TRUE
          /\ claimed' = TRUE
          /\ activeChildren' = activeChildren \ activeChildren
          /\ UNCHANGED <<issued, rejected>>

Step == Logout \/ (\E r \in Requests : Rotate(r) \/ Reuse(r))
Done == /\ issued \cup rejected = Requests
        /\ UNCHANGED vars
Spec == Init /\ [][Step \/ Done]_vars

AtMostOneRotation == Cardinality(issued) <= 1
NoActiveChildAfterReuse == rejected = {} \/ activeChildren = {}
NoActiveChildAfterLogout == ~loggedOut \/ activeChildren = {}
====
