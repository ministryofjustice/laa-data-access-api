package uk.gov.justice.laa.dstew.access.command.application.draft;

import java.util.UUID;

/** Requests a document directly from the open Application draft event stream. */
public record FindDraftDocumentQuery(UUID applicationId, UUID documentId) {}
