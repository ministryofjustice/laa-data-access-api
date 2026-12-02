package uk.gov.justice.laa.dstew.access.command.application.certificate;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Replaces an Application's certificate without changing its decision state. */
public record ReplaceApplicationCertificateCommand(
    UUID applicationId, Map<String, Object> certificate) {

  /** Copies the submitted object while preserving JSON null values and property order. */
  public ReplaceApplicationCertificateCommand {
    certificate = Collections.unmodifiableMap(new LinkedHashMap<>(certificate));
  }
}
