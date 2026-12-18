package uk.gov.justice.laa.dstew.access.query.application.priorauthority;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import uk.gov.justice.laa.dstew.access.ExcludeFromGeneratedCodeCoverage;
import uk.gov.justice.laa.dstew.access.document.DocumentMetadata;

/** Read model for a prior-authority summary attached to an Application read. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@ExcludeFromGeneratedCodeCoverage
public class PriorAuthorityReadModel {

  private UUID priorAuthorityId;
  private String priorAuthorityType;
  private UUID applicationId;
  private String officeCode;
  private long dataVersion;
  private String status;
  private Instant createdAt;
  private Instant modifiedAt;
  private String decision;
  private UUID caseworkerId;
  private long assignmentVersion;
  @Builder.Default private List<DocumentMetadata> uploadedDocuments = List.of();
}
