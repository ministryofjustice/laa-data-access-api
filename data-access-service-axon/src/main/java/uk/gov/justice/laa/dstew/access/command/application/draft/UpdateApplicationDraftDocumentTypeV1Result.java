package uk.gov.justice.laa.dstew.access.command.application.draft;

import java.util.UUID;

/** Current document classification returned after a v1 Application draft update commits. */
public record UpdateApplicationDraftDocumentTypeV1Result(UUID documentId, String documentType) {}
