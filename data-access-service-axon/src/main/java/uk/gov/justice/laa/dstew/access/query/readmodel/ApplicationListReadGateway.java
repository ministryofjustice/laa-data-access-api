package uk.gov.justice.laa.dstew.access.query.readmodel;

import java.util.List;
import java.util.Objects;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadModel;
import uk.gov.justice.laa.dstew.access.query.application.FindAllApplicationsQuery;
import uk.gov.justice.laa.dstew.access.query.utils.security.OfficeCodeReadAccessScope;
import uk.gov.justice.laa.dstew.access.query.utils.security.ReadAccessScope;

/** Enforces read scope and runs the Criteria-backed application-list query. */
@Component
public class ApplicationListReadGateway {

  private final ApplicationListReadTableRepository repository;

  public ApplicationListReadGateway(ApplicationListReadTableRepository repository) {
    this.repository = repository;
  }

  /** A page of thin application rows and the total matching the same query predicates. */
  public record ReadPage(List<ApplicationReadModel> applications, long total) {}

  /** Runs a scoped, filtered page query. The read scope is required at this boundary. */
  public ReadPage find(FindAllApplicationsQuery query, ReadAccessScope scope) {
    Objects.requireNonNull(query, "Application list query is required");
    Objects.requireNonNull(scope, "Application read access scope is required");
    if (scope instanceof OfficeCodeReadAccessScope officeScope
        && officeScope.permittedOfficeCodes().isEmpty()) {
      return new ReadPage(List.of(), 0);
    }

    Page<ApplicationListReadTableRow> page =
        repository.findAll(
            ApplicationListSpecification.from(query)
                .and(ApplicationReadAccessSpecification.from(scope)),
            PageRequest.of(query.page() - 1, query.pageSize(), sort(query)));
    return new ReadPage(
        page.getContent().stream().map(ApplicationListReadGateway::toReadModel).toList(),
        page.getTotalElements());
  }

  private static Sort sort(FindAllApplicationsQuery query) {
    String primaryProperty =
        "LAST_UPDATED_DATE".equalsIgnoreCase(query.sortBy()) ? "modifiedAt" : "submittedAt";
    Sort.Direction direction =
        "DESC".equalsIgnoreCase(query.orderBy()) ? Sort.Direction.DESC : Sort.Direction.ASC;
    return Sort.by(new Sort.Order(direction, primaryProperty), Sort.Order.asc("applicationId"));
  }

  private static ApplicationReadModel toReadModel(ApplicationListReadTableRow row) {
    return ApplicationReadModel.builder()
        .applicationId(row.getApplicationId())
        .status(row.getStatus())
        .officeCode(row.getOfficeCode())
        .caseworkerId(row.getCaseworkerId())
        .assignmentVersion(row.getAssignmentVersion())
        .applicationVersion(row.getApplicationVersion())
        .applicationDataVersion(row.getApplicationDataVersion())
        .schemaVersion(row.getSchemaVersion())
        .createdAt(row.getCreatedAt())
        .submittedAt(row.getSubmittedAt())
        .modifiedAt(row.getModifiedAt())
        .uploadedDocuments(List.of())
        .build();
  }
}
