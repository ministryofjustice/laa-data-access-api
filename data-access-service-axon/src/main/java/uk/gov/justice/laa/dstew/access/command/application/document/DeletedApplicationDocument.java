package uk.gov.justice.laa.dstew.access.command.application.document;

import uk.gov.justice.laa.dstew.access.document.DocumentMetadata;

/** Metadata and original filename captured at logical deletion. */
public record DeletedApplicationDocument(DocumentMetadata metadata, String originalFilename) {}
