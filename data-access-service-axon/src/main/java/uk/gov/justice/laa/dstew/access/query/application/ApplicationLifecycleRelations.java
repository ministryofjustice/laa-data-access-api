package uk.gov.justice.laa.dstew.access.query.application;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.jspecify.annotations.Nullable;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupDissolvedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.MemberAddedToGroupEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.MemberRemovedFromGroupEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDraftStartedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthoritySubmittedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.decision.PriorAuthorityDecisionMadeEvent;
import uk.gov.justice.laa.dstew.access.content.priorauthority.PriorAuthorityStatus;
import uk.gov.justice.laa.dstew.access.query.application.priorauthority.PriorAuthorityReadModel;

/**
 * An Application's relations that other aggregates record: its prior authorities and the linked
 * group it belongs to. Folded from kept fields of the Application's lifecycle stream, which records
 * these events in the committing transaction, so they are current as soon as the command commits.
 */
public record ApplicationLifecycleRelations(
    List<PriorAuthorityReadModel> priorAuthorities, @Nullable UUID linkedGroupId) {

  /** Folds the relations of {@code applicationId} from its lifecycle stream, in order. */
  public static ApplicationLifecycleRelations fold(UUID applicationId, List<EventMessage> stream) {
    Map<UUID, PriorAuthorityReadModel> priorAuthorities = new LinkedHashMap<>();
    UUID linkedGroupId = null;
    for (EventMessage message : stream) {
      linkedGroupId = linkedGroupAfter(applicationId, linkedGroupId, message.payload());
      switch (message.payload()) {
        case PriorAuthorityDraftStartedEvent event
            when applicationId.equals(event.applicationId()) ->
            priorAuthorities.put(
                event.priorAuthorityId(),
                PriorAuthorityReadModel.builder()
                    .priorAuthorityId(event.priorAuthorityId())
                    .priorAuthorityType(event.priorAuthorityType())
                    .applicationId(applicationId)
                    .officeCode(event.officeCode())
                    .status(PriorAuthorityStatus.DRAFT.name())
                    .createdAt(event.occurredAt())
                    .modifiedAt(event.occurredAt())
                    .build());
        case PriorAuthoritySubmittedEvent event -> {
          PriorAuthorityReadModel current = priorAuthorities.get(event.priorAuthorityId());
          if (current != null) {
            current.setPriorAuthorityType(event.priorAuthorityType());
            current.setDataVersion(event.dataVersion());
            current.setStatus(PriorAuthorityStatus.SUBMITTED.name());
            current.setModifiedAt(event.occurredAt());
          }
        }
        case PriorAuthorityDecisionMadeEvent event -> {
          PriorAuthorityReadModel current = priorAuthorities.get(event.priorAuthorityId());
          if (current != null) {
            current.setPriorAuthorityType(event.priorAuthorityType());
            current.setDataVersion(event.dataVersion());
            current.setDecision(event.overallDecision());
            current.setStatus(PriorAuthorityStatus.DECIDED.name());
            current.setModifiedAt(event.occurredAt());
          }
        }
        default -> {
          // Other lifecycle events do not change prior authorities.
        }
      }
    }
    return new ApplicationLifecycleRelations(List.copyOf(priorAuthorities.values()), linkedGroupId);
  }

  private static @Nullable UUID linkedGroupAfter(
      UUID applicationId, @Nullable UUID current, Object payload) {
    return switch (payload) {
      // The stream only holds events that name this Application, so creation includes it.
      case LinkedApplicationGroupCreatedEvent event -> event.groupId();
      case MemberAddedToGroupEvent event when applicationId.equals(event.memberId()) ->
          event.groupId();
      case MemberRemovedFromGroupEvent event
          when applicationId.equals(event.memberId()) && event.groupId().equals(current) ->
          null;
      case LinkedApplicationGroupDissolvedEvent event when event.groupId().equals(current) -> null;
      default -> current;
    };
  }
}
