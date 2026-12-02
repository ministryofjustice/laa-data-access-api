package uk.gov.justice.laa.dstew.access.query.application;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

/** Persistence interface for the current Application projection. */
public interface ApplicationReadRepository
    extends JpaRepository<ApplicationReadModel, UUID>,
        JpaSpecificationExecutor<ApplicationReadModel> {

  List<ApplicationReadModel> findAllByStatus(String status);

  List<ApplicationReadModel> findAllByLinkedGroupId(UUID linkedGroupId);

  /** Returns whether the Application's submission has been projected; always queries the table. */
  boolean existsByApplicationIdAndSubmittedAtIsNotNull(UUID applicationId);

  /**
   * Returns whether the projection has reached the Application version; always queries the table.
   */
  boolean existsByApplicationIdAndApplicationVersionGreaterThanEqual(
      UUID applicationId, long applicationVersion);
}
