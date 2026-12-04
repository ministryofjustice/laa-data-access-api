package uk.gov.justice.laa.dstew.access.command.application.certificate;

import java.util.Objects;
import java.util.UUID;
import uk.gov.justice.laa.dstew.access.query.utils.security.ReadAccessScope;

/** Requests the latest certificate from an Application's event-sourced state. */
public record FindApplicationCertificateQuery(UUID applicationId, ReadAccessScope accessScope) {
  public FindApplicationCertificateQuery {
    Objects.requireNonNull(applicationId, "applicationId");
    Objects.requireNonNull(accessScope, "accessScope");
  }
}
