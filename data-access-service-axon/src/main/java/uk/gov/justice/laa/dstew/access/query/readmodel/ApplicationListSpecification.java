package uk.gov.justice.laa.dstew.access.query.readmodel;

import jakarta.persistence.criteria.Predicate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.jpa.domain.Specification;
import uk.gov.justice.laa.dstew.access.query.application.FindAllApplicationsQuery;

/** Criteria predicates for the submitted application list. */
public final class ApplicationListSpecification {

  private ApplicationListSpecification() {}

  /** Applies the submitted-stage constraint and all requested filters. */
  public static Specification<ApplicationListReadTableRow> from(FindAllApplicationsQuery query) {
    return (root, criteriaQuery, builder) -> {
      List<Predicate> predicates = new ArrayList<>();
      predicates.add(builder.equal(root.get("stage"), "SUBMITTED"));
      if (query.status() != null) {
        predicates.add(builder.equal(root.get("status"), query.status()));
      }
      if (query.laaReference() != null) {
        predicates.add(builder.equal(root.get("laaReference"), query.laaReference()));
      }
      if (query.matterTypeCode() != null) {
        predicates.add(builder.equal(root.get("matterTypeCode"), query.matterTypeCode()));
      }
      if (query.clientFirstName() != null) {
        predicates.add(
            builder.like(
                builder.lower(root.get("clientFirstName")),
                query.clientFirstName().toLowerCase() + "%",
                '\\'));
      }
      if (query.clientLastName() != null) {
        predicates.add(
            builder.like(
                builder.lower(root.get("clientLastName")),
                query.clientLastName().toLowerCase() + "%",
                '\\'));
      }
      if (query.clientDateOfBirth() != null) {
        predicates.add(builder.equal(root.get("clientDateOfBirth"), query.clientDateOfBirth()));
      }
      if (query.autoGranted() != null) {
        predicates.add(builder.equal(root.get("autoGranted"), query.autoGranted()));
      }
      return builder.and(predicates.toArray(Predicate[]::new));
    };
  }
}
