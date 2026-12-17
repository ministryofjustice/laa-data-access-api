package uk.gov.justice.laa.dstew.access.command.application.draft;

import java.util.UUID;
import uk.gov.justice.laa.dstew.access.query.utils.security.ReadAccessScope;

/** Requests the open draft reconstructed from its event stream. */
public record FindApplicationDraftQuery(
    UUID applicationId, ReadAccessScope accessScope, boolean versionedOnly) {

  public FindApplicationDraftQuery(UUID applicationId, ReadAccessScope accessScope) {
    this(applicationId, accessScope, false);
  }
}
