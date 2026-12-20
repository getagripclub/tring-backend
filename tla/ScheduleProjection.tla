---- MODULE ScheduleProjection ----
EXTENDS Naturals, FiniteSets

CONSTANTS Users, Ids, February, March, Missing
ASSUME /\ Cardinality(Users) >= 2
       /\ Ids # {}
       /\ February # March

Months == {February, March}
Rows == [owner : Users, month : Months]
Keys == Users \X Months

VARIABLES rows, calendar, beforeDenied
vars == <<rows, calendar, beforeDenied>>

Init ==
    /\ rows = [i \in Ids |-> Missing]
    /\ calendar = [k \in Keys |-> {}]
    /\ beforeDenied = Missing

Create(u, i, m) ==
    /\ rows[i] = Missing
    /\ beforeDenied' = Missing
    /\ rows' = [rows EXCEPT ![i] = [owner |-> u, month |-> m]]
    /\ calendar' = [calendar EXCEPT ![<<u, m>>] = @ \cup {i}]

Move(u, i, m) ==
    /\ rows[i] # Missing
    /\ rows[i].owner = u
    /\ rows[i].month # m
    /\ beforeDenied' = Missing
    /\ LET old == rows[i].month IN
       /\ rows' = [rows EXCEPT ![i].month = m]
       /\ calendar' = [calendar EXCEPT ![<<u, old>>] = @ \ {i},
                                       ![<<u, m>>] = @ \cup {i}]

Delete(u, i) ==
    /\ rows[i] # Missing
    /\ rows[i].owner = u
    /\ beforeDenied' = Missing
    /\ rows' = [rows EXCEPT ![i] = Missing]
    /\ calendar' = [calendar EXCEPT ![<<u, rows[i].month>>] = @ \ {i}]

Reject(u, i) ==
    /\ IF rows[i] = Missing THEN TRUE ELSE rows[i].owner # u
    /\ beforeDenied' = [rows |-> rows, calendar |-> calendar]
    /\ UNCHANGED <<rows, calendar>>

Next ==
    \E u \in Users, i \in Ids:
        \/ Delete(u, i)
        \/ Reject(u, i)
        \/ \E m \in Months: Create(u, i, m) \/ Move(u, i, m)

Spec == Init /\ [][Next]_vars

\* Compare two API views after every request, including denied requests.
CalendarMatchesRows ==
    \A u \in Users, m \in Months:
        calendar[<<u, m>>] =
            {i \in Ids : rows[i] = [owner |-> u, month |-> m]}
DeniedPreservesViews ==
    beforeDenied = Missing \/ beforeDenied = [rows |-> rows, calendar |-> calendar]
====
