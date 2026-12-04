package uk.gov.justice.laa.dstew.access.query.application;

import static uk.gov.justice.laa.dstew.access.applicationcontent.ApplicationStatus.APPLICATION_SUBMITTED;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.axonframework.messaging.core.annotation.Namespace;
import org.axonframework.messaging.core.annotation.SequencingPolicy;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.replay.annotation.ResetHandler;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.applicationcontent.ApplicationStatus;
import uk.gov.justice.laa.dstew.access.applicationcontent.DecisionValue;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentDeletedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentTypeUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentUploadedEvent;
import uk.gov.justice.laa.dstew.access.command.application.AutoGrantedState;
import uk.gov.justice.laa.dstew.access.command.application.certificate.ApplicationCertificateUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataId;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataPayload;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataStore;
import uk.gov.justice.laa.dstew.access.command.application.decision.ApplicationDecisionMadeEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftStartedEvent;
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
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;
import uk.gov.justice.laa.dstew.access.document.ApplicationDocumentMapper;
import uk.gov.justice.laa.dstew.access.document.DocumentMetadata;
import uk.gov.justice.laa.dstew.access.eventcontent.ReadsEventContent;
import uk.gov.justice.laa.dstew.access.query.application.linkedgroup.LinkedApplicationGroupReadModel;
import uk.gov.justice.laa.dstew.access.query.application.listindex.ApplicationListIndexAccessPolicy;
import uk.gov.justice.laa.dstew.access.query.application.listindex.ApplicationListIndexReadModel;
import uk.gov.justice.laa.dstew.access.query.application.listindex.ApplicationListIndexSpecification;

/**
 * Independently replayable projection of the current state of each Application.
 *
 * <p>Reads event content. It stores the potential duplicates from {@link ApplicationCreatedEvent};
 * the document type, size, content type, source service and file suffix of each document from
 * {@link ApplicationDocumentUploadedEvent}, and its latest type from {@link
 * ApplicationDocumentTypeUpdatedEvent}. Erasure reaches this content through replay: resetting and
 * replaying the projection after erasure rebuilds these values as absent.
 */
@Component
@SequencingPolicy
@RequiredArgsConstructor
@Namespace("application-projection")
@ReadsEventContent
public class ApplicationProjection {

  private final ApplicationReadRepository applicationReadRepository;
  private final ApplicationDataStore applicationDataStore;
  private final ApplicationReadQueryGateway applicationReadQueryGateway;
  private final ApplicationCurrentStateAccessPolicy currentStateAccessPolicy;
  private final ApplicationListIndexAccessPolicy listIndexAccessPolicy;
  private final ApplicationReadModelAssembler assembler;

  /**
   * Returns the hydrated Application and its related data, or {@code null} until its submission has
   * been projected. A draft's row and its submitted data can exist before the creation event is
   * projected, so readiness matches {@link ApplicationSubmissionProjectedQuery}.
   */
  @QueryHandler
  public @Nullable ApplicationDetailResult handle(FindApplicationDetailQuery query) {
    return applicationReadQueryGateway
        .findApplication(
            (root, criteriaQuery, cb) ->
                cb.and(
                    cb.equal(root.get("applicationId"), query.applicationId()),
                    cb.isNotNull(root.get("submittedAt"))),
            currentStateAccessPolicy.restrictionFor(query.accessScope()))
        .flatMap(assembler::hydrate)
        .map(assembler::assembleDetail)
        .orElse(null);
  }

  /** Returns whether the projection exists, including drafts without submitted content. */
  @QueryHandler
  public boolean handle(ApplicationProjectionExistsQuery query) {
    return applicationReadRepository.existsById(query.applicationId());
  }

  /** Returns whether the projection has processed the Application's submission. */
  @QueryHandler
  public boolean handle(ApplicationSubmissionProjectedQuery query) {
    return applicationReadRepository.existsByApplicationIdAndSubmittedAtIsNotNull(
        query.applicationId());
  }

  /** Returns whether the projection has processed the given Application version. */
  @QueryHandler
  public boolean handle(ApplicationVersionProjectedQuery query) {
    return applicationReadRepository.existsByApplicationIdAndApplicationVersionGreaterThanEqual(
        query.applicationId(), query.applicationVersion());
  }

  /**
   * Returns a live document with its filename hydrated when available, or null if absent. A draft's
   * filenames are projected from its upload events until submission.
   */
  @QueryHandler
  public @Nullable EvidenceDocument handle(FindApplicationDocumentQuery query) {
    return applicationReadRepository
        .findById(query.applicationId())
        .flatMap(
            application ->
                application.getUploadedDocuments().stream()
                    .filter(document -> document.documentId().equals(query.documentId()))
                    .filter(document -> !document.deleted())
                    .findFirst()
                    .map(
                        document ->
                            ApplicationDocumentMapper.toEvidenceDocument(
                                document,
                                documentFilename(application, document.documentId()).orElse(null))))
        .orElse(null);
  }

  /** Returns the current-state projection for the requested Application. */
  @QueryHandler
  public @Nullable ApplicationReadModel handle(FindApplicationByIdQuery query) {
    return applicationReadQueryGateway
        .findApplication(
            (root, criteriaQuery, cb) -> cb.equal(root.get("applicationId"), query.applicationId()),
            currentStateAccessPolicy.restrictionFor(query.accessScope()))
        .flatMap(assembler::hydrate)
        .orElse(null);
  }

  /**
   * Returns all notes for the requested Application, ordered by creation time ascending, or {@code
   * null} if no application with the given ID exists.
   */
  @QueryHandler
  public @Nullable ApplicationNotesResult handle(FindNotesForApplicationQuery query) {
    return applicationReadQueryGateway
        .findApplication(
            (root, criteriaQuery, cb) -> cb.equal(root.get("applicationId"), query.applicationId()),
            currentStateAccessPolicy.restrictionFor(query.accessScope()))
        .map(
            application -> {
              ApplicationDataPayload data =
                  applicationDataStore.get(
                      application.getApplicationId(), application.getApplicationDataVersion());
              return new ApplicationNotesResult(data == null ? List.of() : data.notes());
            })
        .orElse(null);
  }

  /**
   * Returns a paginated, filtered list of Application projections.
   *
   * <p>Filtering, sorting, counting, and paging are pushed entirely to the database via {@code
   * application_list_index}. After a page of index rows is returned, {@code application_data}
   * payloads are bulk-loaded for only those application IDs, avoiding N+1 lookups. Group membership
   * and linked prior authorities are similarly batch-fetched for the page and returned so the
   * response mapper can populate {@code linkedApplications} and prior-authority summaries without
   * additional queries.
   */
  @QueryHandler
  public FindAllApplicationsResult handle(FindAllApplicationsQuery query) {
    Sort sort = buildSort(query.sortBy(), query.orderBy());
    Pageable pageable = PageRequest.of(Math.max(0, query.page() - 1), query.pageSize(), sort);

    Page<ApplicationListIndexReadModel> indexPage =
        applicationReadQueryGateway.findApplicationIndexPage(
            ApplicationListIndexSpecification.from(query),
            pageable,
            listIndexAccessPolicy.restrictionFor(query.accessScope()));

    List<UUID> pageIds =
        indexPage.getContent().stream()
            .map(ApplicationListIndexReadModel::getApplicationId)
            .toList();

    Map<UUID, ApplicationReadModel> stateById =
        applicationReadQueryGateway
            .findApplications(pageIds, currentStateAccessPolicy.restrictionFor(query.accessScope()))
            .stream()
            .collect(Collectors.toMap(ApplicationReadModel::getApplicationId, Function.identity()));

    // Applications whose data payload is missing are dropped, preserving the index ordering.
    List<ApplicationReadModel> content =
        assembler.hydrate(pageIds.stream().map(stateById::get).filter(Objects::nonNull).toList());

    Map<UUID, LinkedApplicationGroupReadModel> groupsByGroupId = assembler.fetchGroups(content);

    return new FindAllApplicationsResult(
        content,
        groupsByGroupId,
        assembler.fetchLinkedMemberDetails(groupsByGroupId.values()),
        assembler.fetchPriorAuthorities(content),
        indexPage.getTotalElements(),
        query.page(),
        query.pageSize());
  }

  /** Returns old submitted Applications that still have no automatic-assessment outcome. */
  @QueryHandler
  public StalledAssessments handle(FindStalledAssessmentsQuery query) {
    return new StalledAssessments(
        assembler
            .hydrate(applicationReadRepository.findAllByStatus(APPLICATION_SUBMITTED.name()))
            .stream()
            .filter(application -> application.getAutoGranted() == AutoGrantedState.PENDING)
            .filter(application -> application.getSubmittedAt() != null)
            .filter(application -> application.getSubmittedAt().isBefore(query.submittedBefore()))
            .map(
                application ->
                    new StalledAssessment(
                        application.getApplicationId(),
                        application.getApplicationVersion(),
                        application.getSubmittedAt()))
            .toList());
  }

  /** Creates the current-state row from an Application's creation event. */
  @EventHandler
  public void on(ApplicationCreatedEvent event) {
    ApplicationDataPayload data =
        applicationDataStore.get(event.applicationId(), event.applicationDataVersion());
    ApplicationReadModel existing =
        applicationReadRepository.findById(event.applicationId()).orElse(null);
    String officeCode =
        event.officeCode() != null
            ? event.officeCode()
            : ApplicationReadModelAssembler.officeCode(data);
    applicationReadRepository.save(
        ApplicationReadModel.builder()
            .applicationId(event.applicationId())
            .status(event.status())
            .applicationDataVersion(event.applicationDataVersion())
            .applicationVersion(event.applicationVersion())
            .schemaVersion(event.schemaVersion())
            .createdAt(existing == null ? event.occurredAt() : existing.getCreatedAt())
            .submittedAt(event.occurredAt())
            .modifiedAt(event.occurredAt())
            .leadApplicationId(null)
            .linkedGroupId(null)
            .potentialDuplicates(event.potentialDuplicates())
            .officeCode(officeCode)
            .uploadedDocuments(existing == null ? List.of() : existing.getUploadedDocuments())
            .build());
  }

  /** Updates application rows when a linked group is established explicitly. */
  @EventHandler
  public void on(LinkedApplicationGroupCreatedEvent event) {
    event
        .memberApplicationIds()
        .forEach(
            memberApplicationId ->
                updateGroupMembership(
                    memberApplicationId,
                    event.groupId(),
                    memberApplicationId.equals(event.leadApplicationId())
                        ? null
                        : event.leadApplicationId(),
                    event.occurredAt()));
  }

  /** Updates the added member row when it joins an existing linked group explicitly. */
  @EventHandler
  public void on(MemberAddedToGroupEvent event) {
    updateGroupMembership(
        event.memberId(), event.groupId(), event.leadApplicationId(), event.occurredAt());
  }

  /** Updates the lead reference for every application in the changed group. */
  @EventHandler
  public void on(LinkedApplicationGroupLeadChangedEvent event) {
    List<ApplicationReadModel> members =
        applicationReadRepository.findAllByLinkedGroupId(event.groupId());
    members.forEach(
        application -> {
          application.setLeadApplicationId(
              application.getApplicationId().equals(event.newLeadApplicationId())
                  ? null
                  : event.newLeadApplicationId());
          application.setModifiedAt(event.occurredAt());
        });
    applicationReadRepository.saveAll(members);
  }

  /** Clears group membership from an application that leaves a group. */
  @EventHandler
  public void on(MemberRemovedFromGroupEvent event) {
    updateGroupMembership(event.memberId(), null, null, event.occurredAt());
  }

  /** Clears group membership from every application when its group is dissolved. */
  @EventHandler
  public void on(LinkedApplicationGroupDissolvedEvent event) {
    event
        .memberApplicationIds()
        .forEach(memberId -> updateGroupMembership(memberId, null, null, event.occurredAt()));
  }

  /** Advances the current-state row to the immutable data version containing the decision. */
  @EventHandler
  public void on(ApplicationDecisionMadeEvent event) {
    advanceCurrentStateWithStatus(
        event.applicationId(),
        event.applicationVersion(),
        event.applicationDataVersion(),
        event.overallDecision(),
        event.occurredAt());
  }

  /** Advances the referenced immutable data version after a certificate replacement. */
  @EventHandler
  public void on(ApplicationCertificateUpdatedEvent event) {
    applicationReadRepository
        .findById(event.applicationId())
        .ifPresent(
            application -> {
              application.setApplicationDataVersion(event.applicationDataVersion());
              applicationReadRepository.save(application);
            });
  }

  /** Advances the current-state row to the immutable data version containing manual readiness. */
  @EventHandler
  public void on(ApplicationReadyForManualAssessmentEvent event) {
    advanceCurrentState(
        event.applicationId(),
        event.applicationVersion(),
        event.applicationDataVersion(),
        event.occurredAt());
  }

  /** Advances current state to the updated immutable data and status. */
  @EventHandler
  public void on(ApplicationUpdatedEvent event) {
    applicationReadRepository
        .findById(event.applicationId())
        .ifPresent(
            application -> {
              application.setStatus(event.status());
              application.setApplicationVersion(event.applicationVersion());
              application.setApplicationDataVersion(event.applicationDataVersion());
              application.setModifiedAt(event.occurredAt());
              ApplicationDataPayload data =
                  applicationDataStore.get(event.applicationId(), event.applicationDataVersion());
              application.setOfficeCode(ApplicationReadModelAssembler.officeCode(data));
              application.setAutoGranted(
                  data == null ? application.getAutoGranted() : data.autoGranted());
              applicationReadRepository.save(application);
            });
  }

  /** Updates the assigned caseworker from an application work-list assignment. */
  @EventHandler
  public void on(WorkItemAssigned event) {
    if (event.workItemType() != WorkItemType.APPLICATION) {
      return;
    }
    applicationReadRepository
        .findById(event.workItemId())
        .ifPresent(
            application -> {
              application.setCaseworkerId(event.caseworkerId());
              application.setAssignmentVersion(event.assignmentVersion());
              application.setModifiedAt(event.occurredAt());
              applicationReadRepository.save(application);
            });
  }

  /** Clears the assigned caseworker from an application work-list unassignment. */
  @EventHandler
  public void on(WorkItemUnassigned event) {
    if (event.workItemType() != WorkItemType.APPLICATION) {
      return;
    }
    applicationReadRepository
        .findById(event.workItemId())
        .ifPresent(
            application -> {
              application.setCaseworkerId(null);
              application.setAssignmentVersion(event.assignmentVersion());
              application.setModifiedAt(event.occurredAt());
              applicationReadRepository.save(application);
            });
  }

  /** Advances the referenced application-data version when a note is created. */
  @EventHandler
  public void on(NoteCreatedEvent event) {
    applicationReadRepository
        .findById(event.applicationId())
        .ifPresent(
            application -> {
              application.setApplicationDataVersion(event.applicationDataVersion());
              application.setModifiedAt(event.occurredAt());
              applicationReadRepository.save(application);
            });
  }

  /** Projects filename-free document metadata and its sensitive-data version together. */
  @EventHandler
  public void on(ApplicationDocumentUploadedEvent event) {
    ApplicationReadModel application =
        applicationReadRepository
            .findById(event.applicationId())
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "Application not found for document upload: " + event.applicationId()));
    List<DocumentMetadata> documents = new ArrayList<>(application.getUploadedDocuments());
    if (documents.stream().anyMatch(document -> document.documentId().equals(event.documentId()))) {
      return;
    }
    documents.add(
        new DocumentMetadata(
            event.documentId(),
            event.documentType(),
            event.uploadedAt(),
            event.size(),
            event.contentType(),
            event.checksum(),
            event.sourceService(),
            false,
            event.fileSuffix()));
    application.setUploadedDocuments(List.copyOf(documents));
    if (event.applicationDataVersion() != null) {
      application.setApplicationDataVersion(event.applicationDataVersion());
    }
    application.setModifiedAt(event.uploadedAt());
    applicationReadRepository.save(application);
  }

  /** Projects a document type change. */
  @EventHandler
  public void on(ApplicationDocumentTypeUpdatedEvent event) {
    ApplicationReadModel application =
        applicationReadRepository.findById(event.applicationId()).orElseThrow();
    application.setUploadedDocuments(
        application.getUploadedDocuments().stream()
            .map(
                document ->
                    document.documentId().equals(event.documentId())
                        ? document.withDocumentType(event.documentType())
                        : document)
            .toList());
    application.setModifiedAt(event.occurredAt());
    applicationReadRepository.save(application);
  }

  /** Projects a document deletion. */
  @EventHandler
  public void on(ApplicationDocumentDeletedEvent event) {
    ApplicationReadModel application =
        applicationReadRepository.findById(event.applicationId()).orElseThrow();
    application.setUploadedDocuments(
        application.getUploadedDocuments().stream()
            .map(
                document ->
                    document.documentId().equals(event.documentId())
                        ? document.withDeleted(true)
                        : document)
            .toList());
    application.setModifiedAt(event.occurredAt());
    applicationReadRepository.save(application);
  }

  /** Creates the current-state row when an application draft is started. */
  @EventHandler
  public void on(ApplicationDraftStartedEvent event) {
    ApplicationReadModel application =
        applicationReadRepository
            .findById(event.applicationId())
            .orElseGet(
                () ->
                    ApplicationReadModel.builder()
                        .applicationId(event.applicationId())
                        .status(ApplicationStatus.APPLICATION_IN_PROGRESS.getValue())
                        .applicationDataVersion(0L)
                        .applicationVersion(0L)
                        .schemaVersion(event.schemaVersion())
                        .createdAt(event.occurredAt())
                        .modifiedAt(event.occurredAt())
                        .build());
    if (event.officeCode() != null) {
      application.setOfficeCode(event.officeCode());
    }
    applicationReadRepository.save(application);
  }

  private void updateGroupMembership(
      UUID applicationId, UUID groupId, UUID leadApplicationId, Instant occurredAt) {
    applicationReadRepository
        .findById(applicationId)
        .ifPresent(
            application -> {
              application.setLinkedGroupId(groupId);
              application.setLeadApplicationId(leadApplicationId);
              application.setModifiedAt(occurredAt);
              applicationReadRepository.save(application);
            });
  }

  private void advanceCurrentState(
      UUID applicationId,
      long applicationVersion,
      long applicationDataVersion,
      Instant occurredAt) {
    applicationReadRepository
        .findById(applicationId)
        .ifPresent(
            application -> {
              ApplicationDataPayload data =
                  applicationDataStore.get(applicationId, applicationDataVersion);
              application.setApplicationDataVersion(applicationDataVersion);
              application.setApplicationVersion(applicationVersion);
              application.setModifiedAt(occurredAt);
              application.setOfficeCode(ApplicationReadModelAssembler.officeCode(data));
              application.setAutoGranted(
                  data == null ? application.getAutoGranted() : data.autoGranted());
              applicationReadRepository.save(application);
            });
  }

  private void advanceCurrentStateWithStatus(
      UUID applicationId,
      long applicationVersion,
      long applicationDataVersion,
      String overallDecision,
      Instant occurredAt) {
    ApplicationStatus applicationStatus;
    DecisionValue decision = DecisionValue.valueOf(overallDecision);
    applicationStatus =
        decision.equals(DecisionValue.REFUSED)
            ? ApplicationStatus.APPLICATION_REFUSED
            : ApplicationStatus.APPLICATION_GRANTED;
    applicationReadRepository
        .findById(applicationId)
        .ifPresent(
            application -> {
              ApplicationDataPayload data =
                  applicationDataStore.get(applicationId, applicationDataVersion);
              application.setApplicationDataVersion(applicationDataVersion);
              application.setApplicationVersion(applicationVersion);
              application.setModifiedAt(occurredAt);
              application.setOfficeCode(ApplicationReadModelAssembler.officeCode(data));
              application.setStatus(applicationStatus.getValue());
              application.setAutoGranted(
                  data == null ? application.getAutoGranted() : data.autoGranted());
              applicationReadRepository.save(application);
            });
  }

  private Optional<String> documentFilename(ApplicationReadModel application, UUID documentId) {
    ApplicationDataId id =
        new ApplicationDataId(
            application.getApplicationId(), application.getApplicationDataVersion());
    ApplicationDataPayload data = applicationDataStore.getAll(List.of(id)).get(id);
    if (data != null) {
      return Optional.ofNullable(data.documentFilenames().get(documentId));
    }
    return Optional.empty();
  }

  /** Clears the disposable current-state table before replay. */
  @ResetHandler
  public void reset() {
    applicationReadRepository.deleteAllInBatch();
  }

  private Sort buildSort(String sortBy, String orderBy) {
    String property = "LAST_UPDATED_DATE".equalsIgnoreCase(sortBy) ? "modifiedAt" : "submittedAt";
    Sort.Direction direction =
        "DESC".equalsIgnoreCase(orderBy) ? Sort.Direction.DESC : Sort.Direction.ASC;
    return Sort.by(direction, property).and(Sort.by(Sort.Direction.ASC, "applicationId"));
  }
}
