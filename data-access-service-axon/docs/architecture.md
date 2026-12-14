# Architecture Overview

The module uses Axon to separate writes from reads. Commands are handled by event-sourced
aggregates; events update independently rebuildable query projections.

```mermaid
flowchart LR
    Client --> Controller[HTTP controllers]
    Controller --> CG[CommandGateway]
    CG --> AA[Application aggregate]
    CG --> GA[Linked group aggregate]
    AA --> ES[(Axon event store)]
    GA --> ES
    AA <--> AD[(application_data)]
    ES --> AP[Application projection]
    ES --> LP[Lifecycle stream projection]
    ES --> GP[Linked group projection]
    AP <--> AD
    LP -->|event pointers| H[Application history query]
    ES -->|referenced events| H
    AD -->|note and decision descriptions| H
    PA[(prior_authority_data)] -->|PA decision details| H
    J[(linked_group_justification)] -->|group descriptions| H
    AP --> Query[Query controllers]
    H --> Query
    GP --> Query
```

## Write path

1. A controller maps the generated API request to a command.
   For assignment and manual decisions it first converts the authenticated Entra `oid` claim to a
   UUID; request JSON cannot choose an actor or assignee.
2. `CommandGateway` routes the command using its `@TargetAggregateIdentifier`.
3. Axon loads the aggregate by replaying its events. A command targeting a missing aggregate fails
   with `AggregateNotFoundException` unless the handler uses `CREATE_IF_MISSING`.
4. The aggregate checks its rules and applies an event.
5. Axon persists the event and publishes it to event processors.

`ApplicationExceptionHandler` translates command failures into the public HTTP contract. For
example, a missing aggregate becomes a stable application-not-found response without exposing Axon
terminology.

Creation and linking handlers use `CREATE_IF_MISSING` because they need idempotent creation or a
custom missing-link response. Those handlers must explicitly distinguish a new empty aggregate from
a rebuilt existing one. Ordinary commands such as decision, assignment, and unassignment let Axon
fail naturally if the application stream does not exist.

## Consistency boundaries

There are two aggregate types:

- `ApplicationAggregate` owns one application's lifecycle, optimistic-lock version, current
  Entra-OID assignment, and pointer to its sensitive-data version.
- `LinkedApplicationGroupAggregate` owns one group's identity, single lead, and membership.

Caseworker identity is authenticated Entra identity, not Axon reference data. Assignment UUID
columns and events retain the OID for ownership, projections, responses, and history; no
`caseworkers` table lookup is made. If workload rules are later needed, they require a separately
designed consistency boundary rather than an identity registry.

## Read path

Tracking event processors update database projections asynchronously. Queries read those
projections rather than loading aggregates. The application projection contains thin state.
For [application history](projections-and-replay.md#application-history), only the event
pointers are projected. The query loads the referenced events, maps them to public entries
and hydrates descriptions when needed. There is no stored history response.

Single-resource reads of an Application or Prior Authority (detail, by id, notes and documents)
are answered from the sourced aggregate, so they see a write as soon as its command commits.
Creating, saving or submitting either therefore returns `201 Created` or `200 OK` without waiting
for a projection. List, search and work-list reads still come from tracking projections and can
lag. In an Application's detail, the linked group and Prior Authority summaries also come from read
models, because group events are not sourced by the Application aggregate.

Code that must wait for a projection, such as the `ApplicationSubmitted` integration-event router,
uses `ProjectionReadinessGateway` to poll a Boolean readiness query (for example
`ApplicationSubmissionProjectedQuery`) against the shared read model with a capped backoff. Polling is used instead of subscription queries because, without Axon Server,
subscription updates are in-memory: with multiple replicas the instance that owns the processor
segment is often not the one handling the request. Each wait is recorded on the `projection.await`
timer, tagged by query and `ready`/`timeout` outcome.

## The two version numbers

These versions solve different problems and should not be combined:

| Field | Meaning | Changes when |
|---|---|---|
| `applicationVersion` | Public optimistic-lock version for application changes | An Application update, decision, manual-ready outcome, assignment, or unassignment succeeds |
| `applicationDataVersion` | Internal pointer to an immutable `application_data` row | Sensitive/audit payload changes, including notes |

Decision requests supply the expected `applicationVersion` to prevent one caller silently
overwriting a decision based on stale state. The aggregate chooses the next
`applicationDataVersion`; callers never manage this internal storage detail.

## Auto-grant outcome and manual visibility

`autoGrant` is a tri-state outcome independent of Application Status:

- `null` means automatic assessment has not recorded an outcome, so the submitted Application is
  excluded from manual-task queries;
- `false` means assessment completed without an automatic grant, so the Application can be
  selected with `autoGranted=MANUAL` for manual work;
- `true` means an automatically granted Decision was recorded, so the Application remains outside
  manual work.

Caseworkers can make a Decision only after the manual outcome has been recorded. The general
decision command rejects Applications with a `PENDING` or `AUTOGRANTED` autoGrant state.

`PATCH /api/v0/applications/{id}/auto-grant-outcome` records either terminal outcome. The
`MANUAL` variant records the false outcome without changing `APPLICATION_SUBMITTED`; the
`AUTOGRANTED` variant records the complete granted Decision and sets the true outcome. Both require
the current Application version and reject a conflicting terminal outcome. Replaying their thin
events restores the aggregate outcome and advances the disposable projection to the referenced
immutable data version.

## Transaction and processing choices

- The command bus uses Spring's transaction manager, so application-data appends and event writes
  participate in command processing.
- Normal projections use tracking processors. They may lag and can be reset and replayed.
- The linking router uses a subscribing processor with propagating errors so referenced
  applications are validated in the originating request.
- Group initialisation uses a pooled streaming processor after the request event commits, avoiding
  the re-entrant event-store write that Axon 5 rejects.
- `ApplicationSubmittedEventRouter` uses a subscribing processor only for live submission events
  and registers SNS publication in Axon's `AFTER_COMMIT` phase. It is excluded from tracking replay,
  and a transport failure is observable without rolling back committed Application state.

See [Linked applications](linked-applications.md) and
[Projections and replay](projections-and-replay.md) for the detailed consequences.
