# Document Lifecycle

Application and Prior Authority documents share SDS storage and HTTP download behaviour. They keep
their own commands, aggregates, and dedicated document queries. The legacy filename-keyed Application
upload, update, and delete routes have been removed. Axon Application uploads use
`POST /api/v0/applications/{id}/documents`; Prior Authority document operations remain separate.

## Storage and identity decisions

- `documentId` identifies a document within its owning Application or Prior Authority.
- The SDS folder is the owner's ID. The object name is `documentId + original filename suffix`.
- `SdsService` builds that object name identically for upload, download, and deletion.
- The suffix is case-sensitive and comes from the original filename, not `contentType` or
  `documentType`. A classification change must not change the SDS key.
- Both upload events carry the case-sensitive `fileSuffix` and full original filename as erasable
  content, stored in `axon.event_content` apart from the kept event fields. Null suffix means
  unknown or erased; an empty string means a known extensionless upload. Prior Authority reads
  the filename from its aggregate, folded from that content. Submission
  preserves the filenames in immutable content storage. Filenames do not appear in kept event
  fields or projected `DocumentMetadata`.
- GET and delete prefer the recorded suffix even when the full filename is missing or differs.
  Only historical uploads with null suffix fall back to the original filename, or the bare UUID
  when no filename is available. Download responses use the document ID as a missing attachment
  filename. Do not guess a suffix or probe other owners' folders.

| Recorded filename | SDS object name | Download attachment name |
|---|---|---|
| `evidence.pdf` | `<documentId>.pdf` | `evidence.pdf` |
| `evidence.PDF` | `<documentId>.PDF` | `evidence.PDF` |
| `image.png` | `<documentId>.png` | `image.png` |
| `evidence` | `<documentId>` | `evidence` |
| Missing or blank, suffix `.PDF` persisted | `<documentId>.PDF` | `<documentId>` |
| Missing or blank, suffix unknown or empty | `<documentId>` | `<documentId>` |

These key rules support future formats without changing deletion logic. Prior Authority upload
validation still accepts PDF content only; this change does not broaden the accepted formats.

SDS operations are outside the database transaction. A file can remain in SDS if an upload
cannot be committed or cleanup fails.

## Application draft type correction and deletion

Both operations use `/api/v1/applications/{applicationId}/documents/{documentId}` and require
`X-Service-Name`. They use the draft-save access rules: the caller needs the caseworker role,
a non-blank authenticated name, provider scope, and entitlement to the recorded owning office.
They do not apply to legacy drafts or submitted Applications.

| Request | Result |
|---|---|
| `PATCH` with a `documentType` from the public enum | `200` with `documentId` and `documentType`. The file, filename and storage key are unchanged. Setting the current type writes no event. |
| `DELETE` | `204` with no body. The document is removed from draft evidence and is not carried into submission. Repeating the request on the open draft succeeds without another event or cleanup attempt. |

An authorised write to a submitted v1 Application returns `409` before checking document
membership. An unknown, legacy or erased draft or a document outside the draft returns `404`.
PATCH also returns `404` for a removed document.

The Application stream orders evidence changes with submission. These mutations do not advance
the public draft version. The existing v0 download reads the aggregate: it returns the corrected
`X-Document-Type` immediately, or `404` for a removed document without contacting SDS. The detail
and list projections retain their existing freshness. The corrected type is erasable event content.
Replaying after erasure does not recover the corrected type or fall back to the old type.
Replay does not repeat file cleanup.

After DELETE commits, the API attempts to remove the exact SDS object once. It does not follow
redirects or retry. Confirmed absence counts as success. The
`app.sds-api.draft-cleanup-timeout` setting defaults to `2s` and applies to this SDS client's
connection acquisition, connect and response timeouts. It does not change upload, download or
Prior Authority client settings. Timeouts and unconfirmed results are reported with the
Application and document IDs, without the storage key. `204` confirms logical removal, not
physical erasure. A download already in progress can finish.

## Prior Authority concurrency and retries

Draft-body saves and document upload, type update, and deletion append events tagged for the same
`PriorAuthorityAggregate` stream. A draft update replaces the body folded by the aggregate. It
advances stream concurrency, not the immutable submitted `dataVersion`.

The draft write and event append share the command transaction. If two commands read stale state,
a competing stream append can reject one attempt and roll back its draft write.
`RetryingCommandDispatcher` retries once by dispatching the command again against current state.
The deterministic PostgreSQL tests verify that upload, type update, and deletion racing with a
draft save retain both accepted changes after one rolled-back/retried attempt.

The dispatcher recognises `ConcurrencyException`, `AppendEventsTransactionRejectedException`,
and Spring's `OptimisticLockingFailureException`, including these failures when nested in a runtime
exception. It also recognises a top-level `DataIntegrityViolationException` caused by a
unique-constraint violation (SQL state `23505`). Other failures propagate without this retry. If the
single retry also fails, the existing generic HTTP response is `500 Internal Server Error`. This
persistence-only version does not add a client version parameter or a `409 Conflict` mapping.
Internal command retry does not repeat SDS upload or make SDS cleanup transactional.

This fix does not make queries immediately consistent, wait for deletion projection, or make
repeated DELETE idempotent. It leaves the kept fields unchanged and does not retag historical stored
events or recover previously lost content. See
[Event evolution](event-evolution.md#prior-authority-draft-update-stream-tagging) for compatibility
and [Conflicts and retries proposal](document-conflicts-and-retries-proposal.md) for deferred policies.

## Upload

```mermaid
sequenceDiagram
    participant Client
    participant HTTP as HTTP adapter
    participant UseCase as Upload use case
    participant SDS
    participant Command as Command handler
    participant Draft as Draft check
    participant Events as Event store
    participant Projection
    Client->>HTTP: POST document with file
    HTTP->>UseCase: Owner ID, file, source service
    Note over UseCase: Application requires a delegated provider or caseworker scope
    UseCase->>Draft: Require draft
    Note over UseCase: PA also validates PDF content and parent Application grant
    UseCase->>UseCase: Generate document ID and timestamp
    UseCase->>SDS: Save owner/documentId + exact suffix
    SDS-->>UseCase: Checksum
    UseCase->>Command: Upload command including full original filename
    Command->>Command: Check draft lifecycle and unique document ID
    Command->>Events: Append upload event; filename and fileSuffix stored as erasable content
    Events-->>Projection: Eventually project document metadata
    UseCase-->>HTTP: Shared upload result
    HTTP-->>Client: 201 Created
```

The Application draft check is `ApplicationDraftExistsQuery`, answered by loading the aggregate; an
erased draft counts as absent. Prior Authority pre-checks its aggregate's open draft and keeps a
synchronous sensitive draft copy for public reads.
Application upload assigns `documentType` immediately. Prior Authority upload leaves it unset for
the separate type-update endpoint. Full filename persistence already occurs during upload; the
optional `fileSuffix` is now also persisted in both upload events. There is no suffix-normalisation
step or database migration. See [Event evolution](event-evolution.md#document-upload-suffix) for
the compatibility defaults and replay limitations.

SDS upload occurs before command dispatch. If an Application command fails after SDS accepts the
file, the use case attempts to delete that exact object, then returns the original command failure.
It logs a cleanup failure with the Application and document IDs. Cleanup does not retry, so an
object can remain in SDS. Prior Authority upload compensation is separate and unchanged.

## Application submission handoff

Replacing an open Application draft changes its business content and consumer metadata, but keeps
the filenames recorded by document upload events. Submission writes those filenames into immutable
submitted Application content. It does not contact SDS, copy an object, or upload the file again.
A missing SDS object does not prevent submission: a dedicated download returns `404` for a missing
object or the existing server-error response when SDS is unavailable.

Submission removes consumer draft metadata and draft filenames from normal draft reads. Submitted
document queries hydrate filenames from submitted content only; they do not recover a draft filename
when submitted content is absent. Filenames and their exact suffixes remain erasable upload-event
content, not retained event facts or projected `DocumentMetadata`. Replay after upload-content erasure
cannot restore them.

Retrying submission with the successfully submitted Application version does not append another
submission or change the document handoff. Stale replacements and submissions still fail the
version check.
Open Application draft downloads require provider scope and entitlement to the recorded owning
office. This applies to versioned and legacy drafts. A missing office denies access. User scope does
not grant access or bypass the office check when both scopes are present. After endpoint checks,
inaccessible draft documents return `404` without an SDS read. Submitted downloads retain the
existing submitted-Application access policy. Prior Authority authorization is unchanged.

## Application read URI

`GET /api/v0/applications/{id}` retains its submitted-only `ApplicationResponse` contract. Open
legacy and versioned drafts return `404` on that route.

The v1 create response returns a `Location` for `GET /api/v1/applications/{applicationId}`.
Submission and a successful submit retry return that same URI. The read uses the Application
aggregate, so a committed draft or submission can be read without waiting for the Application
projection.

An open versioned draft returns `lifecycle: DRAFT`, its saved content, stash, active
`uploadedDocuments` (excluding deleted documents, with recorded filenames when available), and
version only to a provider with access to the recorded owning office. Inaccessible drafts and open
legacy drafts return `404`, including drafts without a recorded office. After submission, the
recorded submission selects `lifecycle: SUBMITTED` under the existing submitted-Application read
policy, regardless of how the Application was created. Submitted responses omit draft stash. If
submitted content has been erased, the read remains unavailable and does not fall back to draft
content.

## Dedicated document GET

Application draft downloads read committed events directly. Submitted Application downloads use
`FindApplicationDocumentQuery`, and Prior Authority uses `FindPriorAuthorityDocumentQuery`. The
download use case checks access and retrieves an SDS-backed resource; the controller streams it
without buffering the file.

```mermaid
flowchart TD
    Request[GET owner/documentId] --> Auth{Authorized for this owner?}
    Auth -->|No| Denied[401 or 403, or 404 for inaccessible Application drafts]
    Auth -->|Yes| Query[Dedicated owner-specific document query]
    Query --> Owned{Owner contains active document?}
    Owned -->|No| Missing[404 Not Found]
    Owned -->|Yes| Hydrate[Read filename from sensitive content]
    Hydrate --> Suffix{Persisted fileSuffix present?}
    Suffix -->|Yes, including empty| Recorded[Use document ID plus persisted suffix]
    Suffix -->|No, historical upload| Legacy{Original filename available?}
    Legacy -->|Yes| Exact[Derive exact suffix from original filename]
    Legacy -->|No| Bare[Use bare document ID]
    Recorded --> Attachment[Use original attachment filename or UUID fallback]
    Exact --> Attachment
    Bare --> Attachment
    Attachment --> SDS[Request signed SDS URL for owner and object name]
    SDS --> Exists{SDS object available?}
    Exists -->|No| Missing
    Exists -->|Yes| Stream[200 streamed resource with metadata headers]
```

Application downloads read the aggregate for both draft and submitted evidence. For open drafts,
the download use case checks provider scope and entitlement to the recorded owning office before
requesting the file from SDS. Submitted downloads retain the existing caseworker access rules.
Prior Authority drafts use their draft filename map. Submitted Prior Authorities use the content
version referenced by their projection. Unknown or deleted documents are rejected before SDS is
called.

Both controllers return `Content-Disposition: attachment`, the stored content type (or
`application/octet-stream` when absent or invalid), size when available, `X-Document-Uploaded-At`,
and `X-Document-Type` when assigned.
Application downloads also return `X-Document-File-Suffix`, `X-Document-Source-Service`, and
`X-Document-Checksum` when recorded. An empty suffix denotes an extensionless upload.

### Missing filename is not missing ownership

An active document ID and recorded suffix are sufficient to identify the SDS object; the full
filename is optional display metadata. Historical metadata with neither suffix nor filename still
uses the bare-ID fallback, which cannot recover an object stored with an unknown suffix. Missing sensitive content
rows are a separate storage-integrity problem, not automatically a retention outcome.

Application upload succeeds only after the metadata event commits. A draft download can read it
immediately, even if the projection is behind. SDS availability still determines whether the
download succeeds.

Prior Authority queries remain eventually consistent. After logical deletion, GET can briefly see
an active document in the projection and use its recorded suffix. Once deletion is projected, GET
returns 404 without SDS.

## Prior Authority type update

```mermaid
flowchart TD
    Patch[PATCH documentType] --> Enum{Valid public DocumentType?}
    Enum -->|No| Invalid[400 Bad Request]
    Enum -->|Yes| Map[HTTP adapter maps enum to internal string]
    Map --> Draft{Aggregate is a draft?}
    Draft -->|No| Reject[Reject document mutation]
    Draft -->|Yes| Active{Owned active document exists?}
    Active -->|No| Missing[404 Not Found]
    Active -->|Yes| Save[Persist request in sensitive draft content]
    Save --> Event[Append document-type update event]
    Event --> Response[200 with document ID and timestamp]
    Event --> Projection[Eventually update projected type]
```

`documentType` classifies evidence; it is not the file format. Updates preserve the filename map,
SDS key, content type, and uploaded timestamp. The aggregate and projection apply the event without
calling SDS. Replay does not upload, download, or delete files.

## Prior Authority deletion

```mermaid
sequenceDiagram
    participant Client
    participant UseCase as Delete use case
    participant Draft as Aggregate draft query
    participant Command as Command handler
    participant Events as Event store
    participant SDS
    participant Projection
    Client->>UseCase: DELETE owner/documentId
    UseCase->>Draft: Find draft and capture historical filename fallback
    UseCase->>Command: Delete command with document ID and timestamp
    Command->>Command: Require draft and owned active document
    Command->>Events: Append filename-free deletion event
    Note over Draft,Events: Commit logical deletion before external cleanup
    Command-->>UseCase: Command completed with document metadata and fileSuffix
    UseCase->>SDS: Delete documentId + persisted suffix, or historical fallback
    alt SDS throws an exception
        UseCase->>UseCase: Log cleanup failure, keep logical deletion
    else SDS completes
        SDS-->>UseCase: Per-file deletion results
    end
    UseCase-->>Client: 204 No Content
    Events-->>Projection: Eventually mark document deleted
```

The command returns the active document metadata, including its replayed suffix. Capturing the
filename before dispatch is needed only for historical uploads whose suffix is null, because the
handler removes that filename. The same suffix rule handles `.pdf`, `.PDF`, extensionless names,
and future formats. Cleanup can therefore work without a sensitive filename. Only historical
uploads with neither a suffix nor a filename target the bare UUID; no MIME inference occurs.

Logical deletion, including filename removal and the deletion event, commits before SDS cleanup
starts. If command validation or persistence fails, SDS deletion is not attempted. If SDS cleanup
throws an exception, the failure is logged; the committed logical deletion is not reversed and the
successful response remains `204 No Content`, but the object may remain in SDS. Cleanup has no
background retry, and existing per-file result handling is unchanged. The shared SDS client keeps
its existing HTTP retry policy. Events retain deleted metadata for replay, and read queries
exclude it.

DELETE does not wait for the projection before returning `204`; it does not currently return `202`
for projection lag. An unknown, wrong-owner, or already-deleted document returns `404`, without a
new deletion event or SDS cleanup. Deletion of a submitted Prior Authority is also rejected because
its draft no longer exists. Awaited deletion and idempotent repeated deletion remain proposals,
not guarantees of this implementation.

## Verification boundaries

- Upload handler tests assert exact suffixes are persisted in events and sensitive filenames remain separate.
- SDS tests compare upload, GET, and delete keys for uppercase, extensionless, and future suffixes.
- Projection tests cover draft/submitted hydration, missing filenames, ownership, deleted documents,
  and idempotent replay of metadata events.
- Download use-case and controller tests cover suffix-only lookup and attachment-name fallback.
- Compatibility tests deserialize historical event and metadata JSON with unknown suffixes.
- Aggregate tests deserialize the original draft-update JSON and apply its fold before a
  following document-type event, preserving identity, lifecycle, and document metadata.
- PostgreSQL-backed draft tests verify persisted suffixes, deletion without a full filename,
  submitted downloads, ownership rejection, and logical deletion despite SDS cleanup failure.
- Forced PostgreSQL event-insert failures prove upload, type-update, and deletion draft writes
  roll back with their events; failed deletion does not call SDS cleanup.
- Forced Application upload event-insert failures return an error, leave the document unavailable,
  and trigger exact-object cleanup outside the database transaction.
- Gated stale-read tests prove a concurrent draft save and document mutation retry safely, with
  both accepted changes and two owner-stream events retained. Separate races cover parallel
  uploads, duplicate deletion, type update versus deletion, and late upload after submission.

See [Testing Axon code](testing-axon-code.md) and [Projections and replay](projections-and-replay.md)
for processor recovery and transaction coverage.