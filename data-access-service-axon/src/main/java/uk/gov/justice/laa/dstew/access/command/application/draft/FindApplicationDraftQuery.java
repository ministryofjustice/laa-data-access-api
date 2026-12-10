package uk.gov.justice.laa.dstew.access.command.application.draft;

import java.util.UUID;

/** Requests the open draft reconstructed from its event stream. */
public record FindApplicationDraftQuery(UUID applicationId) {}
