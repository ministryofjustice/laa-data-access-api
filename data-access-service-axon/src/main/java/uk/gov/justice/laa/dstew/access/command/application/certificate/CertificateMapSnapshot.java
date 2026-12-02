package uk.gov.justice.laa.dstew.access.command.application.certificate;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Creates shallow immutable snapshots of certificate JSON objects. */
public final class CertificateMapSnapshot {

  private CertificateMapSnapshot() {}

  /** Preserves property order and JSON null values. */
  public static Map<String, Object> copyOf(Map<String, Object> certificate) {
    return Collections.unmodifiableMap(new LinkedHashMap<>(certificate));
  }
}
