package uk.gov.justice.laa.dstew.access.command.application.draft;

import java.util.UUID;

/** Requests the retained owner of an open Application draft from its event stream. */
public record ApplicationDraftUploadAccessQuery(UUID applicationId) {}
