package uk.gov.justice.laa.dstew.access.query.readmodel;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import lombok.Getter;
import org.hibernate.annotations.Immutable;
import uk.gov.justice.laa.dstew.access.command.application.AutoGrantedState;

/** Immutable mapping of the application projection table used by the list query. */
@Entity
@Immutable
@Table(name = "application", schema = "data_access_read_model")
public class ApplicationListReadTableRow {

  @Id
  @Column(name = "application_id", nullable = false)
  @Getter
  private UUID applicationId;

  @Column(name = "stage", nullable = false)
  @Getter
  private String stage;

  @Column(name = "status")
  @Getter
  private String status;

  @Column(name = "office_code")
  @Getter
  private String officeCode;

  @Column(name = "laa_reference")
  @Getter
  private String laaReference;

  @Column(name = "client_first_name")
  @Getter
  private String clientFirstName;

  @Column(name = "client_last_name")
  @Getter
  private String clientLastName;

  @Column(name = "client_date_of_birth")
  @Getter
  private LocalDate clientDateOfBirth;

  @Column(name = "matter_type_code")
  @Getter
  private String matterTypeCode;

  @Enumerated(EnumType.STRING)
  @Column(name = "auto_granted")
  @Getter
  private AutoGrantedState autoGranted;

  @Column(name = "caseworker_id")
  @Getter
  private UUID caseworkerId;

  @Column(name = "assignment_version", nullable = false)
  @Getter
  private long assignmentVersion;

  @Column(name = "application_version", nullable = false)
  @Getter
  private long applicationVersion;

  @Column(name = "application_data_version", nullable = false)
  @Getter
  private long applicationDataVersion;

  @Column(name = "schema_version", nullable = false)
  @Getter
  private int schemaVersion;

  @Column(name = "created_at")
  @Getter
  private Instant createdAt;

  @Column(name = "submitted_at")
  @Getter
  private Instant submittedAt;

  @Column(name = "modified_at")
  @Getter
  private Instant modifiedAt;

  @Column(name = "version", nullable = false)
  @Getter
  private long streamSequence;

  protected ApplicationListReadTableRow() {}
}
