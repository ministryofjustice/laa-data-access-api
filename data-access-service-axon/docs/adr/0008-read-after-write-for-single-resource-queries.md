# ADR 0008: Read-after-write for single-resource queries

- Status: Proposed
- Date: 2026-12-07
- Scope: `data-access-service-axon`

## Context

A caseworker who creates a Prior Authority (PA) needs to open it immediately. With a
projection-backed GET, the write can commit and the next request can still return `404` or
show the previous state: the GET reached the database before the projection processed the event.
Waiting for the projection on the write path adds latency and can still time out.

## Decision

When a caller needs to read a committed change by resource ID and the owning aggregate has
all the required facts, prefer reading that aggregate in the query handler. PA detail and
document metadata are the first use: they read the PA's events and the associated content
described in [ADR 0007](0007-event-content-is-stored-beside-its-event.md).

PA create returns `201 Created` and submit returns `200 OK` once the write commits. Both keep
the same response body and `Location` header as before: a GET at that URI can immediately see
the committed change. Submit no longer waits for the PA projection or returns `202 Accepted`
on a projection timeout. A `200` therefore does not guarantee that the parent Application's
details already include the PA summary. Application details omit summaries with projected status
`DRAFT`; the submitted PA appears there after its projection is updated.

Keep list, search and work-list queries on indexed, eventually consistent projections. A new
PA can be readable by ID before it appears in a list. This decision does not change how
concurrent commands conflict or retry, or promise a consistent view across multiple aggregates.

## Reconsider when

If detail latency or database load exceeds its target at representative stream lengths, compare
aggregate reads with a dedicated detail read model that can meet the same freshness requirement.
Decide how to compose details owned by more than one aggregate separately.
