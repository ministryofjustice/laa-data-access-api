package uk.gov.justice.laa.dstew.access.query.readmodel;

import java.util.Objects;
import org.springframework.data.jpa.domain.Specification;
import uk.gov.justice.laa.dstew.access.query.utils.security.OfficeCodeReadAccessScope;
import uk.gov.justice.laa.dstew.access.query.utils.security.ReadAccessScope;
import uk.gov.justice.laa.dstew.access.query.utils.security.UnrestrictedReadAccessScope;

/** Builds the row-visibility predicate for application read-table queries. */
public final class ApplicationReadAccessSpecification {

  private ApplicationReadAccessSpecification() {}

  /** Applies one of the supported access scopes; a missing scope is rejected. */
  public static Specification<ApplicationListReadTableRow> from(ReadAccessScope scope) {
    Objects.requireNonNull(scope, "Application read access scope is required");
    return switch (scope) {
      case UnrestrictedReadAccessScope unrestricted ->
          (root, query, builder) -> builder.conjunction();
      case OfficeCodeReadAccessScope officeScope ->
          (root, query, builder) -> root.get("officeCode").in(officeScope.permittedOfficeCodes());
    };
  }
}
