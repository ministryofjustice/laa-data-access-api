package uk.gov.justice.laa.dstew.access.command.application.certificate;

import java.util.Map;
import java.util.UUID;

/** Replaces an Application's certificate without changing its decision state. */
public record ReplaceApplicationCertificateCommand(
    UUID applicationId, Map<String, Object> certificate) {

  public ReplaceApplicationCertificateCommand {
    certificate = CertificateMapSnapshot.copyOf(certificate);
  }
}
