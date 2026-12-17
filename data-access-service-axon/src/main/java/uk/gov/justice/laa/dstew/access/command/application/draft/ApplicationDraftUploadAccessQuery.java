package uk.gov.justice.laa.dstew.access.command.application.draft;

import java.util.UUID;

/** Requests authoritative open-draft ownership facts for an evidence upload. */
public record ApplicationDraftUploadAccessQuery(UUID applicationId) {}
