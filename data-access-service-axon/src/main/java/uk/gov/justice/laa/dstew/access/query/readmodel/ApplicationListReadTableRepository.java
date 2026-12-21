package uk.gov.justice.laa.dstew.access.query.readmodel;

import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.repository.Repository;

/** The paged, read-only repository operation used by the application-list gateway. */
public interface ApplicationListReadTableRepository
    extends Repository<ApplicationListReadTableRow, UUID> {

  Page<ApplicationListReadTableRow> findAll(
      Specification<ApplicationListReadTableRow> specification, Pageable pageable);
}
