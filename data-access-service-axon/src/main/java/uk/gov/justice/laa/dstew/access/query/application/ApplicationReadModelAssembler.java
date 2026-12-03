package uk.gov.justice.laa.dstew.access.query.application;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationState;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataId;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataPayload;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataStore;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupState;
import uk.gov.justice.laa.dstew.access.query.application.linkedgroup.LinkedApplicationGroupReadModel;
import uk.gov.justice.laa.dstew.access.query.application.linkedgroup.LinkedApplicationGroupReadRepository;
import uk.gov.justice.laa.dstew.access.query.application.listindex.ApplicationListIndexReadModel;
import uk.gov.justice.laa.dstew.access.query.application.listindex.ApplicationListIndexReadRepository;
import uk.gov.justice.laa.dstew.access.query.application.priorauthority.PriorAuthorityReadModel;
import uk.gov.justice.laa.dstew.access.query.application.priorauthority.PriorAuthorityReadRepository;
import uk.gov.justice.laa.dstew.access.query.utils.security.ReadAccessScope;

/**
 * Hydrates current-state rows with their referenced {@code application_data} version and
 * batch-loads the related read models needed to build Application query results.
 */
@Component
@RequiredArgsConstructor
public class ApplicationReadModelAssembler {

  private final ApplicationDataStore applicationDataStore;
  private final ApplicationReadRepository applicationReadRepository;
  private final LinkedApplicationGroupReadRepository groupReadRepository;
  private final ApplicationListIndexReadRepository listIndexRepository;
  private final PriorAuthorityReadRepository priorAuthorityReadRepository;

  /**
   * Builds a detached read model from a submitted Application's aggregate. Returns empty when the
   * aggregate is absent, still a draft, outside the caller's access, or its content is erased.
   *
   * <p>Group events are not sourced by the Application aggregate, so the group link, and the latest
   * change made only by group events, come from the current-state projection and can lag.
   */
  public Optional<ApplicationReadModel> fromAggregate(
      @Nullable ApplicationAggregate aggregate, ReadAccessScope accessScope) {
    return visibleState(aggregate, accessScope)
        .filter(ApplicationState::isSubmissionRecorded)
        .flatMap(state -> state.content().map(data -> fromState(state, data)));
  }

  /**
   * Returns the aggregate's state when the Application exists, as a draft or submitted, and its
   * office is within the caller's access.
   */
  public Optional<ApplicationState> visibleState(
      @Nullable ApplicationAggregate aggregate, ReadAccessScope accessScope) {
    return Optional.ofNullable(aggregate)
        .map(ApplicationAggregate::getState)
        .filter(state -> state.getApplicationId() != null)
        .filter(state -> accessScope.permitsOfficeCode(stateOfficeCode(state)));
  }

  private ApplicationReadModel fromState(ApplicationState state, ApplicationDataPayload data) {
    ApplicationReadModel projected =
        applicationReadRepository.findById(state.getApplicationId()).orElse(null);
    ApplicationReadModel application =
        ApplicationReadModel.builder()
            .applicationId(state.getApplicationId())
            .status(state.getStatus())
            .applicationDataVersion(state.getApplicationDataVersion())
            .applicationVersion(state.getApplicationVersion())
            .schemaVersion(state.getSchemaVersion())
            .caseworkerId(state.getCaseworkerId())
            .assignmentVersion(state.getAssignmentVersion())
            .createdAt(state.getCreatedAt())
            .submittedAt(state.getSubmittedAt())
            .modifiedAt(
                latest(state.getModifiedAt(), projected == null ? null : projected.getModifiedAt()))
            .linkedGroupId(projected == null ? null : projected.getLinkedGroupId())
            .leadApplicationId(projected == null ? null : projected.getLeadApplicationId())
            .uploadedDocuments(List.copyOf(state.getUploadedDocuments()))
            .potentialDuplicates(state.potentialDuplicates().orElse(null))
            .build();
    hydrate(application, data);
    application.setOfficeCode(stateOfficeCode(state));
    return application;
  }

  private static String stateOfficeCode(ApplicationState state) {
    String contentOfficeCode =
        state.content().map(ApplicationReadModelAssembler::officeCode).orElse(null);
    return contentOfficeCode != null ? contentOfficeCode : state.getOfficeCode();
  }

  private static @Nullable Instant latest(@Nullable Instant first, @Nullable Instant second) {
    if (first == null) {
      return second;
    }
    return second == null || first.isAfter(second) ? first : second;
  }

  /**
   * Hydrates rows with a single batch load, preserving input order and dropping rows whose
   * referenced data version is missing.
   */
  public List<ApplicationReadModel> hydrate(List<ApplicationReadModel> applications) {
    List<ApplicationDataId> ids = applications.stream().map(this::dataId).toList();
    Map<ApplicationDataId, ApplicationDataPayload> dataById = applicationDataStore.getAll(ids);
    return applications.stream()
        .map(
            application -> {
              ApplicationDataPayload data = dataById.get(dataId(application));
              return data == null ? null : hydrate(application, data);
            })
        .filter(Objects::nonNull)
        .toList();
  }

  private ApplicationReadModel hydrate(
      ApplicationReadModel application, ApplicationDataPayload data) {
    application.setLaaReference(data.laaReference());
    application.setClient(data.client());
    application.setProvider(data.provider());
    application.setOfficeCode(officeCode(data));
    application.setOpponents(data.opponents());
    application.setUsedDelegatedFunctions(data.usedDelegatedFunctions());
    application.setCategoryOfLaw(data.categoryOfLaw());
    application.setMatterType(data.matterType());
    application.setCategoryOfLawCode(data.categoryOfLawCode());
    application.setMatterTypeCode(data.matterTypeCode());
    application.setProceedings(data.proceedings());
    application.setDecisionStatus(data.overallDecision());
    application.setAutoGranted(data.autoGranted());
    application.setMeritsDecisions(data.meritsDecisions());
    application.setCertificate(data.certificate());
    application.setDocumentFilenames(data.documentFilenames());
    return application;
  }

  /**
   * Builds the detail result for an already hydrated Application from relations recorded by other
   * aggregates: prior authorities and group membership from its lifecycle stream, and the group's
   * current state from the group aggregate. Linked members' summary details stay on the list index.
   */
  public ApplicationDetailResult assembleDetail(
      ApplicationReadModel application,
      ApplicationLifecycleRelations relations,
      @Nullable LinkedApplicationGroupState group) {
    LinkedApplicationGroupReadModel linkedGroup =
        group == null || group.isDissolved() || group.getGroupId() == null
            ? null
            : LinkedApplicationGroupReadModel.builder()
                .groupId(group.getGroupId())
                .leadApplicationId(group.getLeadApplicationId())
                .memberIds(List.copyOf(group.memberIdsOrEmpty()))
                .version(group.getGroupVersion())
                .build();
    application.setLinkedGroupId(linkedGroup == null ? null : linkedGroup.getGroupId());
    application.setLeadApplicationId(
        linkedGroup == null
                || application.getApplicationId().equals(linkedGroup.getLeadApplicationId())
            ? null
            : linkedGroup.getLeadApplicationId());
    return new ApplicationDetailResult(
        application,
        linkedGroup,
        relations.priorAuthorities(),
        linkedGroup == null ? Map.of() : fetchLinkedMemberDetails(List.of(linkedGroup)));
  }

  /** Batch-fetches linked group read models for the given Applications, keyed by group ID. */
  public Map<UUID, LinkedApplicationGroupReadModel> fetchGroups(
      List<ApplicationReadModel> applications) {
    List<UUID> groupIds =
        applications.stream()
            .map(ApplicationReadModel::getLinkedGroupId)
            .filter(Objects::nonNull)
            .distinct()
            .toList();
    return groupReadRepository.findAllById(groupIds).stream()
        .collect(
            Collectors.toMap(LinkedApplicationGroupReadModel::getGroupId, Function.identity()));
  }

  /** Batch-fetches prior authorities for the given Applications, keyed by Application ID. */
  public Map<UUID, List<PriorAuthorityReadModel>> fetchPriorAuthorities(
      List<ApplicationReadModel> applications) {
    List<UUID> applicationIds =
        applications.stream().map(ApplicationReadModel::getApplicationId).toList();
    return priorAuthorityReadRepository.findAllByApplicationIdIn(applicationIds).stream()
        .collect(Collectors.groupingBy(PriorAuthorityReadModel::getApplicationId));
  }

  /** Batch-fetches required summary details for every linked group member, keyed by ID. */
  public Map<UUID, LinkedApplicationMemberDetails> fetchLinkedMemberDetails(
      Collection<LinkedApplicationGroupReadModel> groups) {
    List<UUID> memberIds =
        groups.stream().flatMap(group -> group.getMemberIds().stream()).distinct().toList();
    if (memberIds.isEmpty()) {
      return Map.of();
    }
    Map<UUID, ApplicationListIndexReadModel> membersById =
        listIndexRepository.findAllById(memberIds).stream()
            .collect(
                Collectors.toMap(
                    ApplicationListIndexReadModel::getApplicationId, Function.identity()));
    return memberIds.stream()
        .map(memberId -> toMemberDetailsEntry(memberId, membersById))
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  private Map.Entry<UUID, LinkedApplicationMemberDetails> toMemberDetailsEntry(
      UUID memberId, Map<UUID, ApplicationListIndexReadModel> membersById) {
    ApplicationListIndexReadModel member = membersById.get(memberId);
    if (member == null
        || member.getLaaReference() == null
        || member.getClientFirstName() == null
        || member.getClientLastName() == null) {
      throw new IllegalStateException(
          "Linked application list-index details are incomplete for " + memberId);
    }
    return Map.entry(
        memberId,
        new LinkedApplicationMemberDetails(
            member.getLaaReference(),
            member.getStatus(),
            member.getClientFirstName(),
            member.getClientLastName()));
  }

  static String officeCode(ApplicationDataPayload data) {
    return data == null || data.provider() == null ? null : data.provider().getOfficeCode();
  }

  private ApplicationDataId dataId(ApplicationReadModel application) {
    return new ApplicationDataId(
        application.getApplicationId(), application.getApplicationDataVersion());
  }
}
