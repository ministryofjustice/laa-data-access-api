package uk.gov.justice.laa.dstew.access.query.application.listindex;

import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;
import org.axonframework.messaging.core.annotation.Namespace;
import org.axonframework.messaging.core.annotation.SequencingPolicy;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.replay.annotation.ResetHandler;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.applicationcontent.ApplicationClient;
import uk.gov.justice.laa.dstew.access.applicationcontent.DecisionValue;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentUploadedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDraftDocumentDeletedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDraftDocumentTypeUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.AutoGrantedState;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataPayload;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataStore;
import uk.gov.justice.laa.dstew.access.command.application.decision.ApplicationDecisionMadeEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupDissolvedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupLeadChangedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.MemberAddedToGroupEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.MemberRemovedFromGroupEvent;
import uk.gov.justice.laa.dstew.access.command.application.note.NoteCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ready.ApplicationReadyForManualAssessmentEvent;
import uk.gov.justice.laa.dstew.access.command.application.update.ApplicationUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemAssigned;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemType;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemUnassigned;
import uk.gov.justice.laa.dstew.access.model.ApplicationStatus;

/**
 * Independently replayable tracking projection that maintains {@code application_list_index}.
 *
 * <p>This projection writes PII filter columns ({@code client_first_name}, {@code
 * client_last_name}, {@code client_date_of_birth}) and other filter/sort fields into the index row
 * at event-handling time, reading them once from {@code application_data}. This means the list
 * query can push all filters and paging to the database and only bulk-load {@code application_data}
 * payloads for the page of results returned to the caller.
 *
 * <p>Each event handler reads from {@link ApplicationDataStore} at most once per event. There is no
 * N+1 risk: the query path reads {@code application_data} only for the page, not for every
 * candidate row.
 */
@Component
@SequencingPolicy
@Namespace("application-list-index-projection")
public class ApplicationListIndexProjection {

  private final ApplicationListIndexReadRepository listIndexRepository;
  private final ApplicationDataStore applicationDataStore;

  /** Constructs the projection with its repository and data store. */
  public ApplicationListIndexProjection(
      ApplicationListIndexReadRepository listIndexRepository,
      ApplicationDataStore applicationDataStore) {
    this.listIndexRepository = listIndexRepository;
    this.applicationDataStore = applicationDataStore;
  }

  /**
   * Inserts the initial index row from an Application's creation event.
   *
   * <p>Reads the referenced {@code application_data} version once to populate PII filter columns
   * and filter fields that are not carried on the thin event.
   */
  @EventHandler
  public void on(ApplicationCreatedEvent event, EventMessage message) {
    ApplicationDataPayload data =
        applicationDataStore.get(event.applicationId(), event.applicationDataVersion());

    ApplicationClient client = data.client();

    listIndexRepository.save(
        ApplicationListIndexReadModel.builder()
            .applicationId(event.applicationId())
            .status(event.status())
            .laaReference(data.laaReference())
            .caseworkerId(null)
            .matterType(data.matterType() == null ? null : data.matterType())
            .categoryOfLawCode(data.categoryOfLawCode())
            .matterTypeCode(data.matterTypeCode())
            .autoGranted(AutoGrantedState.PENDING)
            .submittedAt(event.occurredAt())
            .modifiedAt(event.occurredAt())
            .leadApplicationId(null)
            .clientFirstName(client != null ? client.getFirstName() : null)
            .clientLastName(client != null ? client.getLastName() : null)
            .clientDateOfBirth(client != null ? client.getDateOfBirth() : null)
            .officeCode(officeCode(data))
            .streamVersion(event.applicationVersion())
            .projectionPosition(message.identifier().hashCode())
            .build());
  }

  /** Updates application index rows when a linked group is established explicitly. */
  @EventHandler
  public void on(LinkedApplicationGroupCreatedEvent event, EventMessage message) {
    event
        .memberApplicationIds()
        .forEach(
            memberApplicationId ->
                updateLeadApplicationId(
                    memberApplicationId,
                    memberApplicationId.equals(event.leadApplicationId())
                        ? null
                        : event.leadApplicationId(),
                    event.occurredAt(),
                    message));
  }

  /** Updates the added member index row when it joins an existing linked group explicitly. */
  @EventHandler
  public void on(MemberAddedToGroupEvent event, EventMessage message) {
    updateLeadApplicationId(
        event.memberId(), event.leadApplicationId(), event.occurredAt(), message);
  }

  /** Updates every list-index row affected by a linked-group lead change. */
  @EventHandler
  public void on(LinkedApplicationGroupLeadChangedEvent event, EventMessage message) {
    var members =
        new ArrayList<>(
            listIndexRepository.findAllByLeadApplicationId(event.previousLeadApplicationId()));
    listIndexRepository.findById(event.previousLeadApplicationId()).ifPresent(members::add);
    members.forEach(
        row -> {
          row.setLeadApplicationId(
              row.getApplicationId().equals(event.newLeadApplicationId())
                  ? null
                  : event.newLeadApplicationId());
          row.setModifiedAt(event.occurredAt());
          row.setProjectionPosition(message.identifier().hashCode());
          listIndexRepository.save(row);
        });
  }

  /** Clears the list-index lead reference when a member leaves a group. */
  @EventHandler
  public void on(MemberRemovedFromGroupEvent event, EventMessage message) {
    updateLeadApplicationId(event.memberId(), null, event.occurredAt(), message);
  }

  /** Clears list-index lead references when a group is dissolved. */
  @EventHandler
  public void on(LinkedApplicationGroupDissolvedEvent event, EventMessage message) {
    event
        .memberApplicationIds()
        .forEach(memberId -> updateLeadApplicationId(memberId, null, event.occurredAt(), message));
  }

  /**
   * Updates {@code status}, {@code is_auto_granted}, and {@code stream_version} when a decision is
   * made.
   */
  @EventHandler
  public void on(ApplicationDecisionMadeEvent event, EventMessage message) {
    ApplicationStatus applicationStatus;
    if (event.overallDecision() == null || event.overallDecision().isBlank()) {
      applicationStatus = null;

    } else {
      applicationStatus =
          DecisionValue.valueOf(event.overallDecision()).equals(DecisionValue.REFUSED)
              ? ApplicationStatus.APPLICATION_REFUSED
              : ApplicationStatus.APPLICATION_GRANTED;
    }
    listIndexRepository
        .findById(event.applicationId())
        .ifPresent(
            row -> {
              row.setStatus(applicationStatus != null ? applicationStatus.name() : row.getStatus());
              row.setAutoGranted(event.autoGranted());
              row.setStreamVersion(event.applicationVersion());
              row.setModifiedAt(event.occurredAt());
              row.setProjectionPosition(message.identifier().hashCode());
              listIndexRepository.save(row);
            });
  }

  /** Records that automatic assessment completed with a manual-assessment outcome. */
  @EventHandler
  public void on(ApplicationReadyForManualAssessmentEvent event, EventMessage message) {
    listIndexRepository
        .findById(event.applicationId())
        .ifPresent(
            row -> {
              row.setAutoGranted(AutoGrantedState.MANUAL);
              row.setStreamVersion(event.applicationVersion());
              row.setModifiedAt(event.occurredAt());
              row.setProjectionPosition(message.identifier().hashCode());
              listIndexRepository.save(row);
            });
  }

  /** Refreshes filter and sort fields from the new immutable application-data version. */
  @EventHandler
  public void on(ApplicationUpdatedEvent event, EventMessage message) {
    listIndexRepository
        .findById(event.applicationId())
        .ifPresent(
            row -> {
              ApplicationDataPayload data =
                  applicationDataStore.get(event.applicationId(), event.applicationDataVersion());
              ApplicationClient client = data.client();
              row.setStatus(event.status());
              row.setLaaReference(data.laaReference());
              row.setMatterType(data.matterType() == null ? null : data.matterType());
              row.setCategoryOfLawCode(data.categoryOfLawCode());
              row.setMatterTypeCode(data.matterTypeCode());
              row.setAutoGranted(data.autoGranted());
              row.setClientFirstName(client != null ? client.getFirstName() : null);
              row.setClientLastName(client != null ? client.getLastName() : null);
              row.setClientDateOfBirth(client != null ? client.getDateOfBirth() : null);
              row.setOfficeCode(officeCode(data));
              row.setStreamVersion(event.applicationVersion());
              row.setModifiedAt(event.occurredAt());
              row.setProjectionPosition(message.identifier().hashCode());
              listIndexRepository.save(row);
            });
  }

  /**
   * Mirrors generic direct application assignment without making this search index authoritative.
   */
  @EventHandler
  public void on(WorkItemAssigned event, EventMessage message) {
    if (event.workItemType() != WorkItemType.APPLICATION) {
      return;
    }
    listIndexRepository
        .findById(event.workItemId())
        .ifPresent(
            row -> {
              row.setCaseworkerId(event.caseworkerId());
              row.setStreamVersion(event.itemVersion());
              row.setModifiedAt(event.occurredAt());
              row.setProjectionPosition(message.identifier().hashCode());
              listIndexRepository.save(row);
            });
  }

  /**
   * Mirrors generic direct application unassignment without making this search index authoritative.
   */
  @EventHandler
  public void on(WorkItemUnassigned event, EventMessage message) {
    if (event.workItemType() != WorkItemType.APPLICATION) {
      return;
    }
    listIndexRepository
        .findById(event.workItemId())
        .ifPresent(
            row -> {
              row.setCaseworkerId(null);
              row.setStreamVersion(event.itemVersion());
              row.setModifiedAt(event.occurredAt());
              row.setProjectionPosition(message.identifier().hashCode());
              listIndexRepository.save(row);
            });
  }

  /**
   * Updates {@code projection_position} when a note is created.
   *
   * <p>Note creation does not change any filter or sort field on the index, so only the position
   * bookkeeping column is updated.
   */
  @EventHandler
  public void on(NoteCreatedEvent event, EventMessage message) {
    listIndexRepository
        .findById(event.applicationId())
        .ifPresent(
            row -> {
              row.setModifiedAt(event.occurredAt());
              row.setProjectionPosition(message.identifier().hashCode());
              listIndexRepository.save(row);
            });
  }

  /** Updates application list ordering after an upload without loading filenames. */
  @EventHandler
  public void on(ApplicationDocumentUploadedEvent event, EventMessage message) {
    updateDocumentModifiedAt(event.applicationId(), event.uploadedAt(), message, false);
  }

  /** Updates application list ordering after a document type change. */
  @EventHandler
  public void on(ApplicationDraftDocumentTypeUpdatedEvent event, EventMessage message) {
    updateDocumentModifiedAt(event.applicationId(), event.occurredAt(), message, true);
  }

  private void updateDocumentModifiedAt(
      UUID applicationId, Instant occurredAt, EventMessage message, boolean preserveLatest) {
    listIndexRepository
        .findById(applicationId)
        .ifPresent(
            row -> {
              if (!preserveLatest
                  || row.getModifiedAt() == null
                  || occurredAt.isAfter(row.getModifiedAt())) {
                row.setModifiedAt(occurredAt);
              }
              row.setProjectionPosition(message.identifier().hashCode());
              listIndexRepository.save(row);
            });
  }

  /** Updates application list ordering after removal from draft evidence. */
  @EventHandler
  public void on(ApplicationDraftDocumentDeletedEvent event, EventMessage message) {
    listIndexRepository
        .findById(event.applicationId())
        .ifPresent(
            row -> {
              if (row.getModifiedAt() == null || event.occurredAt().isAfter(row.getModifiedAt())) {
                row.setModifiedAt(event.occurredAt());
              }
              row.setProjectionPosition(message.identifier().hashCode());
              listIndexRepository.save(row);
            });
  }

  private void updateLeadApplicationId(
      UUID applicationId, UUID leadApplicationId, Instant occurredAt, EventMessage message) {
    listIndexRepository
        .findById(applicationId)
        .ifPresent(
            row -> {
              row.setLeadApplicationId(leadApplicationId);
              row.setModifiedAt(occurredAt);
              row.setProjectionPosition(message.identifier().hashCode());
              listIndexRepository.save(row);
            });
  }

  /** Clears the disposable index table before replay. */
  @ResetHandler
  public void reset() {
    listIndexRepository.deleteAllInBatch();
  }

  private static String officeCode(ApplicationDataPayload data) {
    return data == null || data.provider() == null ? null : data.provider().getOfficeCode();
  }
}
