package uk.gov.justice.laa.dstew.access.controller.application;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.justice.laa.dstew.access.api.ApplicationQueryApi;
import uk.gov.justice.laa.dstew.access.command.application.AutoGrantedState;
import uk.gov.justice.laa.dstew.access.model.ApplicationDocumentResponse;
import uk.gov.justice.laa.dstew.access.model.ApplicationDraftResponse;
import uk.gov.justice.laa.dstew.access.model.ApplicationHistoryResponse;
import uk.gov.justice.laa.dstew.access.model.ApplicationNotesResponse;
import uk.gov.justice.laa.dstew.access.model.ApplicationOrderBy;
import uk.gov.justice.laa.dstew.access.model.ApplicationResponse;
import uk.gov.justice.laa.dstew.access.model.ApplicationSortBy;
import uk.gov.justice.laa.dstew.access.model.ApplicationStatus;
import uk.gov.justice.laa.dstew.access.model.ApplicationSummaryResponse;
import uk.gov.justice.laa.dstew.access.model.AutoGranted;
import uk.gov.justice.laa.dstew.access.model.DocumentType;
import uk.gov.justice.laa.dstew.access.model.DomainEventType;
import uk.gov.justice.laa.dstew.access.model.GetApplicationById200Response;
import uk.gov.justice.laa.dstew.access.model.ServiceName;
import uk.gov.justice.laa.dstew.access.observability.logging.aspects.LogMethodArguments;
import uk.gov.justice.laa.dstew.access.observability.logging.aspects.LogMethodResponse;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationDetailResult;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadModel;
import uk.gov.justice.laa.dstew.access.query.application.FindAllApplicationsQuery;
import uk.gov.justice.laa.dstew.access.query.application.FindAllApplicationsResult;
import uk.gov.justice.laa.dstew.access.query.application.history.ApplicationHistoryResult;
import uk.gov.justice.laa.dstew.access.usecase.application.ApplicationQueryUseCase;

/** HTTP query adapter for Application reads. */
@RestController
public class ApplicationQueryController implements ApplicationQueryApi {

  private final ApplicationQueryUseCase applicationQueryUseCase;
  private final GetApplicationResponseMapper responseMapper;
  private final GetAllApplicationsResponseMapper getAllResponseMapper;
  private final GetApplicationHistoryResponseMapper historyResponseMapper;
  private final GetAllNotesForApplicationResponseMapper notesResponseMapper;

  /**
   * Constructs the controller with its query gateway and response mappers.
   *
   * @param applicationQueryUseCase secured application read use case
   * @param responseMapper maps a single {@link ApplicationReadModel} to {@link ApplicationResponse}
   * @param getAllResponseMapper maps application summaries to {@link ApplicationSummaryResponse}
   * @param historyResponseMapper maps {@link ApplicationHistoryResult} to {@link
   *     ApplicationHistoryResponse}
   * @param notesResponseMapper maps notes to {@link ApplicationNotesResponse}
   */
  public ApplicationQueryController(
      ApplicationQueryUseCase applicationQueryUseCase,
      GetApplicationResponseMapper responseMapper,
      GetAllApplicationsResponseMapper getAllResponseMapper,
      GetApplicationHistoryResponseMapper historyResponseMapper,
      GetAllNotesForApplicationResponseMapper notesResponseMapper) {
    this.applicationQueryUseCase = applicationQueryUseCase;
    this.responseMapper = responseMapper;
    this.getAllResponseMapper = getAllResponseMapper;
    this.historyResponseMapper = historyResponseMapper;
    this.notesResponseMapper = notesResponseMapper;
  }

  /**
   * Returns a paginated, filtered list of Application summaries.
   *
   * <p>Filters on {@code status}, {@code laaReference}, {@code matterTypeCode}, and {@code
   * autoGranted} are applied. {@code clientFirstName}, {@code clientLastName}, {@code
   * clientDateOfBirth}, and {@code userId} are accepted for API compatibility but not yet used as
   * filters — a future migration will denormalise client fields from the {@code individuals} JSON
   * column to enable them.
   */
  @Override
  @LogMethodArguments
  @LogMethodResponse
  public ResponseEntity<ApplicationSummaryResponse> getApplications(
      ServiceName serviceName,
      ApplicationStatus status,
      String laaReference,
      String clientFirstName,
      String clientLastName,
      LocalDate clientDateOfBirth,
      UUID userId,
      AutoGranted autoGranted,
      String matterTypeCode,
      ApplicationSortBy sortBy,
      ApplicationOrderBy orderBy,
      Integer page,
      Integer pageSize) {
    FindAllApplicationsResult result =
        applicationQueryUseCase.getApplications(
            new FindAllApplicationsQuery(
                status == null ? null : status.name(),
                laaReference,
                matterTypeCode,
                clientFirstName,
                clientLastName,
                clientDateOfBirth,
                autoGranted == null ? null : AutoGrantedState.valueOf(autoGranted.name()),
                sortBy == null ? null : sortBy.name(),
                orderBy == null ? null : orderBy.name(),
                page,
                pageSize));
    return getAllResponseMapper.toResponse(result);
  }

  /** Returns the current-state projection for the requested Application. */
  @Override
  @LogMethodArguments
  @LogMethodResponse
  public ResponseEntity<GetApplicationById200Response> getApplicationById(
      ServiceName serviceName, UUID id) {
    var draft = applicationQueryUseCase.getDraft(id);
    if (draft.applicationId() != null) {
      var response =
          new ApplicationDraftResponse(
              draft.applicationId(), draft.applicationContent(), draft.draftVersion());
      response.setMetadata(draft.metadata());
      response.setUploadedDocuments(
          draft.uploadedDocuments().stream()
              .map(
                  document ->
                      new ApplicationDocumentResponse()
                          .documentId(document.documentId())
                          .documentType(
                              document.documentType() == null
                                  ? null
                                  : DocumentType.fromValue(document.documentType()))
                          .fileName(document.fileName())
                          .uploadedAt(document.uploadedAt().atOffset(ZoneOffset.UTC))
                          .size(document.size())
                          .contentType(document.mediaType())
                          .checksum(document.checksum())
                          .sourceService(document.sourceService()))
              .toList());
      return ResponseEntity.ok(response);
    }
    ApplicationDetailResult detail = applicationQueryUseCase.getApplicationDetail(id);
    return ResponseEntity.ok(
        responseMapper.toResponse(
            detail.application(),
            detail.linkedGroup(),
            detail.priorAuthorities(),
            detail.linkedMemberDetails()));
  }

  /** Returns the certificate stored in the Application's current immutable data version. */
  @Override
  @LogMethodArguments
  @LogMethodResponse
  public ResponseEntity<Map<String, Object>> getCertificate(ServiceName serviceName, UUID id) {
    return ResponseEntity.ok(applicationQueryUseCase.getCertificate(id));
  }

  /** Returns domain-event history for the requested Application. */
  @Override
  @LogMethodArguments
  @LogMethodResponse
  public ResponseEntity<ApplicationHistoryResponse> getApplicationHistory(
      ServiceName serviceName, UUID id, List<DomainEventType> eventType) {
    List<String> requestedTypes =
        (eventType == null || eventType.isEmpty())
            ? Arrays.stream(DomainEventType.values()).map(DomainEventType::getValue).toList()
            : eventType.stream().map(DomainEventType::getValue).toList();
    ApplicationHistoryResult history =
        applicationQueryUseCase.getApplicationHistory(id, requestedTypes);
    return ResponseEntity.ok(historyResponseMapper.toResponse(history));
  }

  /** Returns all notes for the requested Application, ordered by creation time ascending. */
  @Override
  @LogMethodArguments
  @LogMethodResponse
  public ResponseEntity<ApplicationNotesResponse> getApplicationNotes(
      ServiceName serviceName, UUID id) {
    ApplicationNotesResponse response =
        notesResponseMapper.toResponse(applicationQueryUseCase.getNotesForApplication(id).notes());
    return ResponseEntity.ok(response);
  }
}
