package uk.gov.justice.laa.dstew.access.command.application.draft;

import java.util.Map;
import java.util.UUID;

/** Draft envelope, or an absent result if no readable draft exists. */
public record ApplicationDraftResult(
    UUID applicationId,
    Map<String, Object> applicationContent,
    Map<String, Object> metadata,
    long draftVersion) {
  public static final ApplicationDraftResult NONE = new ApplicationDraftResult(null, null, null, 0);

  @Override
  public String toString() {
    return "ApplicationDraftResult[applicationId="
        + applicationId
        + ", draftVersion="
        + draftVersion
        + "]";
  }
}
