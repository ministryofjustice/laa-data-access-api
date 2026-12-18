package uk.gov.justice.laa.dstew.access.document;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.UUID;
import lombok.With;
import org.jspecify.annotations.Nullable;

/** Filename-free, replayable document metadata shared by application types. */
@With
public record DocumentMetadata(
    UUID documentId,
    @Nullable String documentType,
    Instant uploadedAt,
    Long size,
    String contentType,
    String checksum,
    String sourceService,
    boolean deleted,
    @JsonInclude(JsonInclude.Include.NON_NULL) String fileSuffix) {

  /** Creates historical document metadata whose storage suffix is unknown. */
  public DocumentMetadata(
      UUID documentId,
      String documentType,
      Instant uploadedAt,
      Long size,
      String contentType,
      String checksum,
      String sourceService,
      boolean deleted) {
    this(
        documentId,
        documentType,
        uploadedAt,
        size,
        contentType,
        checksum,
        sourceService,
        deleted,
        null);
  }

  /** Applies a classification change only to the matching active document. */
  public DocumentMetadata updateTypeIfActive(UUID targetId, @Nullable String updatedType) {
    return documentId.equals(targetId) && !deleted ? withDocumentType(updatedType) : this;
  }

  /** Marks this document deleted only if it matches the deletion target. */
  public DocumentMetadata deleteIfMatching(UUID targetId) {
    return documentId.equals(targetId) ? withDeleted(true) : this;
  }
}
