# ADR 0009: The service owns Application status

- Status: Accepted
- Date: 2026-12-07
- Scope: `data-access-service-axon`

## Context

Consumers currently supply Application status on create and update. The service can therefore
record a submitted Application as in progress or as granted or refused without a decision.
These states can prevent assessment, misrepresent an outcome and suppress the submission
notification.

## Decision

The service determines **Application status** from lifecycle actions:

- Direct creation and submission of an Application draft set `APPLICATION_SUBMITTED`.
- A decision, including an automatic decision, can set `APPLICATION_GRANTED` or
  `APPLICATION_REFUSED`.
- An ordinary Application update preserves the existing status.

For compatibility, the top-level request status remains accepted temporarily but is optional,
deprecated and ignored. Consumers may omit it or send a valid enum value; invalid enum values are
rejected. Status does not distinguish create retries. The separate
`applicationContent.status` field is not part of this decision.

Coordinate the deprecation with Pact consumers and remove the top-level field in a separate
change after Civil Apply stops sending it.

## Alternatives considered

- **Keep consumer-controlled status:** rejected because status could continue to disagree with
  the decisions and submission actions recorded by the service.
- **Validate consumer-requested transitions:** rejected because consumers would still need to
  choose and coordinate a status that the service can determine from the action.
- **Remove the field immediately:** rejected because existing consumers still send it.

## Consequences

- Submitted Applications can enter manual assessment and use the existing submission
  notification mechanism. This decision does not strengthen notification delivery guarantees.
- A PATCH can no longer repair an incorrectly recorded status. Existing inconsistent
  Applications and their repair are outside this change.
- Existing events retain their recorded meaning on replay; this decision applies to new commands,
  not a rewrite of history.
- Pre-production data is assumed to be cleared before deployment. Compatibility with old
  status-sensitive create fingerprints is outside this change; the clear-down is not authorized
  or scheduled by this decision.
