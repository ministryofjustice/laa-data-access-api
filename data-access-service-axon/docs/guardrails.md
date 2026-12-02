# Guardrails and Common Mistakes

These rules protect replay determinism, consistency boundaries, sensitive data, and asynchronous
query behaviour. Treat a proposed exception as an architectural decision, not a local convenience.

## Aggregate rules

### Do not perform I/O in an event-sourcing handler

An `@EventSourcingHandler` runs every time an aggregate is loaded. It must only derive aggregate
fields from the event.

Do not call:

- repositories or `ApplicationDataStore`;
- `CommandGateway` or `QueryGateway`;
- HTTP clients;
- the system clock;
- random ID generators.

External state may have changed since the event was originally recorded, making replay
nondeterministic.

### Do not directly mutate durable state in a command handler

A command handler checks rules and applies events. If it changes a field without an event-sourcing
handler making the same change, the value disappears when Axon next reloads the aggregate.

### Do not query projections from an aggregate

Tracking projections may lag. Aggregate decisions must use aggregate state, command-side immutable
data, or an explicitly coordinated consistency boundary—not a potentially stale query model.

### Use `CREATE_IF_MISSING` deliberately

Ordinary commands should let Axon reject a missing aggregate. Creation/link-validation handlers use
`CREATE_IF_MISSING` for specific idempotency and error-contract reasons and must guard the empty
aggregate case themselves.

### Keep one aggregate responsible for each invariant

`ApplicationAggregate` owns one application's lifecycle. `LinkedApplicationGroupAggregate` owns
group lead and membership. Do not duplicate group membership rules in controllers or projections.

## Event rules

### Events are persisted contracts

An event record is not an ordinary refactorable DTO. Its `@Event` name, serialized fields,
`@RetainedField` set, revision, and meaning may be stored for years. Read [Event evolution](event-evolution.md)
before renaming, moving, or changing one.

### Keep events thin and reviewed

Do not add application content, individuals, proceedings, certificates, note text, or free-text
descriptions to events as kept fields. Carry them as erasable content and, while readers still
hydrate from it, also append them to `application_data` and reference the new version. Do not
store raw serialized requests in events or data stores; carry a request fingerprint when a retry
must be recognised. Identifiers may still be personal data and also require review. A component
the event does not mark `@RetainedField` is content: it must be a plain `@Nullable` type on the
event and a nullable field with an `Optional` accessor in aggregate state; no decider rule may
depend on it. A retained field must be non-null on append
unless it is marked `@RetainedField(nullable = true)`; the separator rejects it otherwise. Never
delete an `event_content` row: erasure
replaces its content with `{}`, and a missing row fails loading (see
[ADR 0007](adr/0007-event-content-is-stored-beside-its-event.md)).

### Do not nest events inside events

Events should describe one fact using stable value fields. The architecture test rejects event
fields whose type is another event, preventing accidental coupling of two persisted schemas.

### Make event-sourcing handlers tolerant of history

Never assume replay sees only events produced by the current code. Old events keep their original
serialized shape and order.

## Processor and projection rules

### `sendAndWait` does not make tracking projections current

It waits for command completion. Tracking processors can still lag. For read-your-writes on a
single resource, read from its sourced aggregate, as the Application and Prior Authority detail
reads do. Use `ProjectionReadinessGateway` only where code must observe a projection itself.

### Do not use subscription queries to wait for projections

Without Axon Server, the query bus and `QueryUpdateEmitter` are local to each JVM. When several
replicas run, the instance that owns a processor segment emits the update, which a request waiting
on another instance never sees. `ProjectionReadinessGateway` polls the shared read model instead,
so projections do not need to emit query updates.

Readiness queries must be Boolean and answer exactly whether the projection reflects the command,
using a repository `exists...` check. Do not reuse entity-loading queries: the request's open
persistence context returns cached, stale entities on later polls, and a merely readable row (such
as a draft whose submission data is already written) can report ready before its event is
projected.

Readiness conditions must be monotonic: once true, a later event must not make them false. Check
for the target state or any later state (for example, `SUBMITTED` or `DECIDED`), not an exact
current status, or a fast follow-up event leaves the request waiting until timeout. The gateway
bounds each poll by the remaining deadline, so a stalled query times out rather than holding the
caller.

### Understand the split linking failure semantics

The subscribing linking router validates referenced applications in the originating command unit
of work. A slow handler slows the request, and a propagated validation failure rolls it back. Group
initialisation runs later on a pooled streaming processor because Axon 5 rejects re-entrant event
store writes. Keep the asynchronous initializer idempotent and replayable, and do not add external
or unreliable calls to either handler.

### Make tracking handlers replayable

Projection handlers should be deterministic for an event, tolerate retries, and have a reset
handler for owned tables. They must not emit irreversible external side effects during replay.

### Publish integration events only from an explicit live after-commit boundary

Do not publish SNS messages from aggregates, event-sourcing handlers, or tracking projections.
`ApplicationSubmittedEventRouter` is deliberately a subscribing processor and registers the SNS
call with Axon's `AFTER_COMMIT` phase. It catches and logs transport failures because the accepted
fire-and-forget guarantee must not turn a committed Application into a failed write response.

### Do not edit tracking tokens manually

Use Axon's processor lifecycle and reset APIs. Editing `token_entry` while a processor owns a token
can create duplicate processing, gaps, or conflicting ownership.

### Keep query and command directions separate

The architecture tests prohibit aggregates depending on `QueryGateway` and query packages depending
on `CommandGateway`. Queries should not cause writes.

## API and error rules

### Do not expose Axon messages as API contracts

Controllers accept generated OpenAPI types and map them to internal commands. Events and commands
can evolve for domain reasons without directly changing the public schema.

### Keep document API types at the HTTP adapter

Application and Prior Authority evidence use the common OpenAPI `DocumentType` enum. Controllers
convert it to a string before invoking document use cases; response mappers convert stored strings
back to the enum. There is no separate internal enum or aggregate-level enum validation. Internal
commands retain lifecycle and ownership checks, while REST binding rejects unknown document types.

The `document` package owns shared `DocumentMetadata` and `DocumentUploadResult` records;
`content.priorauthority` owns `EvidenceDocument`, and `query.application.priorauthority` owns
`EvidenceDocumentDownload`. Prior Authority query use cases live in `usecase.application.priorauthority`.
Persisted metadata remains filename-free; document query handlers hydrate filenames from sensitive
content storage. Both Application and Prior Authority use dedicated document queries. An active,
owned document remains downloadable when its filename is missing: SDS lookup uses the persisted
`fileSuffix`, while the HTTP attachment name falls back to the document ID. Older uploads with
an unknown suffix fall back to the filename or bare ID. Application-specific queries and authorization stay in
their owning use cases. SDS document responses use internal records rather than generated API DTOs.

Persist the full original filename in sensitive draft content during upload and preserve it on
submission. SDS upload, download, and deletion must use the same exact suffix, including case,
rather than infer an extension from content type. Persist the non-sensitive `fileSuffix` in upload
events and `DocumentMetadata`, including an empty string for extensionless uploads. Missing historical
suffixes remain null. Prior Authority deletion uses the suffix returned from aggregate metadata,
with a captured filename fallback for historical uploads, commits logical deletion, then attempts SDS cleanup. See
[Document lifecycle](document-lifecycle.md) for the sequence diagrams and decision points.

Regenerated clients use `DocumentType` instead of `ApplicationDocumentType` or
`PriorAuthorityDocumentType`. Application document responses now also use this enum. Historical
stored strings remain replayable, but values outside the public enum must be resolved before release;
response mappers do not silently replace or omit them.

### Translate infrastructure language at the HTTP boundary

Clients should receive application-oriented errors, not aggregate, stream, token, serializer, or
processor details. Keep exception translation in `ApplicationExceptionHandler`.

### Distinguish rejection from projection delay

A command exception means no successful commit. A successful response with a list view that does
not yet show the change means the command committed and its projection is still catching up.

## Data and transaction rules

### Linked-group assignment locks

Linked-group assignment and membership writers lock the relevant `application_group_route` rows
with `PESSIMISTIC_WRITE`, in ascending application ID order, in one statement. They re-read
membership after acquiring the locks. If membership changed while waiting, they return 409 rather
than taking additional locks in another pass. A coordinator then dispatches one command; its
handler loads the aggregate state, calls a pure decider and appends all resulting events together.

Do not lock `work_item_route` before appending to an application. A decision appends to the
application stream before its route projection removes the work-item route. Taking the route lock
first could deadlock against that event append.

The enforcement is part of the implementation:

- The ArchUnit rule permits route `…ForUpdate` queries only in `ApplicationGroupRouteResolver` and
  `ApplicationGroupRouteProjection`.
- A second ArchUnit rule permits only `*Coordinator` classes to send the commands that rely on
  route locks: establish, add, remove and change lead; linked-group assign and unassign; direct
  application assign and unassign; and readiness. Each coordinator must call the resolver before
  sending, in the same transaction.

Add any new command that reads or changes a linked group's membership or an application's
assignment to `ROUTE_LOCKED_COMMANDS` in `AxonArchitectureTest`, and send it from a coordinator.
Tests may send these commands directly when they deliberately bypass coordinators. Route locking is still required when a handler only reads a
member's state and does not append to that member's stream.

### Append; never update `application_data`

Each detailed change creates a complete next version. PostgreSQL rejects update, direct delete, and
truncate operations. Callers never choose the data version.

### Apply the event only after the data append succeeds

The event must never point to a version that was not written. Shared transaction management then
rolls back the insert if event commit fails.

### Missing data is not automatically retention

Until ADR 0003 is implemented, an absent referenced payload could be deletion, corruption, or an
incomplete operation. Do not silently convert every missing row to a retention outcome.

## Automated guardrails

`AxonArchitectureTest` currently enforces that:

- command and event messages in command packages are records;
- events do not contain other event-typed fields;
- aggregates do not depend on `QueryGateway`;
- query classes do not depend on `CommandGateway`.

When a rule is important and mechanically detectable, prefer adding an architecture test rather
than relying only on this document.
