package uk.gov.justice.laa.dstew.access.document;

import java.util.List;
import java.util.Set;
import uk.gov.justice.laa.dstew.access.validation.ValidationException;

/** Validates the optional type accepted for an Application document upload. */
public final class ApplicationDocumentType {
  private static final Set<String> TYPES =
      Set.of(
          "GATEWAY_EVIDENCE",
          "MERITS_REPORT",
          "MEANS_REPORT",
          "STATEMENT_OF_CASE",
          "COURT_APPLICATION",
          "COURT_ORDER",
          "EXPERT_REPORT",
          "COURT_APPLICATION_OR_ORDER",
          "PARENTAL_RESPONSIBILITY",
          "LOCAL_AUTHORITY_ASSESSMENT",
          "GROUNDS_OF_APPEAL",
          "COUNSEL_OPINION",
          "JUDGEMENT",
          "PLF_COURT_ORDER",
          "LETTER_OF_INSTRUCTION",
          "ESTIMATE_OF_COSTS",
          "ALTERNATIVE_QUOTE",
          "OTHER_PARTY_CERTIFICATE_REFERENCE",
          "OTHER_SUPPORTING_DOCUMENT",
          "PRIMARY_QUOTE",
          "ADDITIONAL_QUOTE");

  private ApplicationDocumentType() {}

  /** Returns null for an unassigned type and rejects unknown non-empty values. */
  public static String normalize(String value) {
    if (value == null || value.isEmpty()) {
      return null;
    }
    if (!TYPES.contains(value)) {
      throw new ValidationException(List.of("Invalid document type"));
    }
    return value;
  }
}
