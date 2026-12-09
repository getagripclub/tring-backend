---- MODULE RefreshRotation ----
EXTENDS Naturals, FiniteSets

\* AuthService.kt:67-94 and RefreshTokenRepository.kt:68-99.
\* A bounded batch of requests presents the same initially active, unexpired token.
\* Rotate represents the committed conditional SQL claim plus child insertion.
\* Reuse represents the committed family update despite the 401.
\* No expiry, logout, downstream refresh, DB isolation internals, or access JWTs.
CONSTANT Requests

VARIABLES claimed, issued, rejected, activeChildren
vars == <<claimed, issued, rejected, activeChildren>>

Init == /\ claimed = FALSE
        /\ issued = {}
        /\ rejected = {}
        /\ activeChildren = {}

Rotate(r) == /\ r \notin (issued \cup rejected)
             /\ ~claimed
             /\ claimed' = TRUE
             /\ issued' = issued \cup {r}
             /\ activeChildren' = activeChildren \cup {r}
             /\ UNCHANGED rejected

Reuse(r) == /\ r \notin (issued \cup rejected)
            /\ claimed
            /\ rejected' = rejected \cup {r}
            /\ activeChildren' = {}
            /\ UNCHANGED <<claimed, issued>>

Step == \E r \in Requests : Rotate(r) \/ Reuse(r)
Done == /\ issued \cup rejected = Requests
        /\ UNCHANGED vars
Spec == Init /\ [][Step \/ Done]_vars

AtMostOneRotation == Cardinality(issued) <= 1
NoActiveChildAfterReuse == rejected = {} \/ activeChildren = {}
====
