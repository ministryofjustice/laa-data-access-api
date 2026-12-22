package uk.gov.justice.laa.dstew.access.command.application.draft;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import uk.gov.justice.laa.dstew.access.document.DocumentMetadata;

/** Draft envelope, or an absent result if no readable draft exists. */
public record ApplicationDraftResult(
    UUID applicationId,
    Map<String, Object> applicationContent,
    Map<String, Object> stash,
    long version,
    List<DocumentMetadata> uploadedDocuments,
    Map<UUID, @Nullable String> documentFilenames) {
  public static final ApplicationDraftResult NONE =
      new ApplicationDraftResult(null, null, null, 0, List.of(), Map.of());

  /** Creates a draft result with no uploaded documents. */
  public ApplicationDraftResult(
      UUID applicationId,
      Map<String, Object> applicationContent,
      Map<String, Object> stash,
      long version) {
    this(applicationId, applicationContent, stash, version, List.of(), Map.of());
  }

  @Override
  public String toString() {
    return "ApplicationDraftResult[applicationId=" + applicationId + ", version=" + version + "]";
  }
}
