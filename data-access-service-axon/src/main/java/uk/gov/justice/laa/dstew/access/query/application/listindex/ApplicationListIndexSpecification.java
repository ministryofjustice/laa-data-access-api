package uk.gov.justice.laa.dstew.access.query.application.listindex;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.jpa.domain.Specification;
import uk.gov.justice.laa.dstew.access.query.application.FindAllApplicationsQuery;

/**
 * Builds a JPA {@link Specification} from a {@link FindAllApplicationsQuery}.
 *
 * <p>All non-null filter fields produce a database predicate so that filtering and counting happen
 * entirely in PostgreSQL before any rows are returned to the application. Case-insensitive text
 * predicates use {@code lower()}; client-name predicates retain prefix matching for the functional
 * indexes created by the V15 migration.
 */
public final class ApplicationListIndexSpecification {

  private ApplicationListIndexSpecification() {}

  /** Returns a {@link Specification} that applies every non-null filter in the query. */
  public static Specification<ApplicationListIndexReadModel> from(FindAllApplicationsQuery query) {
    return (root, criteriaQuery, cb) -> {
      List<Predicate> predicates = new ArrayList<>();

      if (query.status() != null) {
        predicates.add(cb.equal(root.get("status"), query.status()));
      }
      if (query.laaReference() != null) {
        predicates.add(likeIgnoreCase(cb, root, "laaReference", "%" + query.laaReference() + "%"));
      }
      if (query.matterTypeCode() != null) {
        predicates.add(cb.equal(root.get("matterTypeCode"), query.matterTypeCode()));
      }
      if (query.clientFirstName() != null) {
        predicates.add(likeIgnoreCase(cb, root, "clientFirstName", query.clientFirstName() + "%"));
      }
      if (query.clientLastName() != null) {
        predicates.add(likeIgnoreCase(cb, root, "clientLastName", query.clientLastName() + "%"));
      }
      if (query.clientDateOfBirth() != null) {
        predicates.add(cb.equal(root.get("clientDateOfBirth"), query.clientDateOfBirth()));
      }
      if (query.autoGranted() != null) {
        predicates.add(cb.equal(root.get("autoGranted"), query.autoGranted()));
      }

      return cb.and(predicates.toArray(new Predicate[0]));
    };
  }

  /** Builds a case-insensitive LIKE predicate against the lowercase form of the column. */
  private static Predicate likeIgnoreCase(
      CriteriaBuilder cb, Root<ApplicationListIndexReadModel> root, String field, String pattern) {
    return cb.like(cb.lower(root.get(field)), pattern.toLowerCase());
  }
}
