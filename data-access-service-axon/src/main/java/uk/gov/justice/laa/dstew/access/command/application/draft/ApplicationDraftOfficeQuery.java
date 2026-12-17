package uk.gov.justice.laa.dstew.access.command.application.draft;

import java.util.UUID;

/** Identifies the open draft whose owning office is needed for authorization. */
public record ApplicationDraftOfficeQuery(UUID applicationId) {}
