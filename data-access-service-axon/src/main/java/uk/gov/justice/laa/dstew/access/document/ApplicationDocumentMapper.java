package uk.gov.justice.laa.dstew.access.document;

import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;

/** Hydrates application document metadata with its separately stored filename. */
public final class ApplicationDocumentMapper {
  private ApplicationDocumentMapper() {}

  /** Maps metadata and an optional filename to a downloadable document. */
  public static EvidenceDocument toEvidenceDocument(DocumentMetadata document, String fileName) {
    return new EvidenceDocument(
        document.documentId(),
        document.documentType(),
        fileName,
        null,
        document.contentType(),
        document.size(),
        document.uploadedAt(),
        document.sourceService(),
        document.checksum(),
        document.fileSuffix());
  }
}
