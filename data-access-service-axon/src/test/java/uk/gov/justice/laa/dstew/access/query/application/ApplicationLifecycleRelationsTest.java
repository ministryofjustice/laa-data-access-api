package uk.gov.justice.laa.dstew.access.query.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.GenericEventMessage;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupDissolvedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.MemberAddedToGroupEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.MemberRemovedFromGroupEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDraftStartedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthoritySubmittedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.decision.PriorAuthorityDecisionMadeEvent;
import uk.gov.justice.laa.dstew.access.query.application.priorauthority.PriorAuthorityReadModel;

class ApplicationLifecycleRelationsTest {

  private static final UUID APPLICATION_ID = UUID.randomUUID();
  private static final Instant AT = Instant.parse("2026-12-02T10:00:00Z");

  @Test
  void givenPriorAuthorityEvents_whenFolded_thenSummarisesEachInOrderStarted() {
    UUID decided = UUID.randomUUID();
    UUID draft = UUID.randomUUID();

    var relations =
        fold(
            new PriorAuthorityDraftStartedEvent(decided, APPLICATION_ID, "EXPERT", 1, AT, "1A001B"),
            new PriorAuthorityDraftStartedEvent(
                draft, APPLICATION_ID, "TRAVEL", 1, AT.plusSeconds(1), "1A001B"),
            new PriorAuthoritySubmittedEvent(
                decided, APPLICATION_ID, "EXPERT", 1, 1L, 0L, AT.plusSeconds(2), "LEGAL_AID"),
            new PriorAuthorityDecisionMadeEvent(
                decided,
                APPLICATION_ID,
                "EXPERT",
                2L,
                "GRANTED",
                null,
                null,
                null,
                AT.plusSeconds(3)));

    assertThat(relations.priorAuthorities())
        .extracting(
            PriorAuthorityReadModel::getPriorAuthorityId,
            PriorAuthorityReadModel::getStatus,
            PriorAuthorityReadModel::getDecision,
            PriorAuthorityReadModel::getCreatedAt)
        .containsExactly(
            tuple(decided, "DECIDED", "GRANTED", AT),
            tuple(draft, "DRAFT", null, AT.plusSeconds(1)));
    assertThat(relations.linkedGroupId()).isNull();
  }

  @Test
  void givenGroupMembershipChanges_whenFolded_thenTracksCurrentGroup() {
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    UUID lead = UUID.randomUUID();

    var created =
        new LinkedApplicationGroupCreatedEvent(first, lead, List.of(lead, APPLICATION_ID), AT);
    var removed =
        new MemberRemovedFromGroupEvent(first, lead, APPLICATION_ID, 1L, AT.plusSeconds(1));
    var added = new MemberAddedToGroupEvent(second, lead, APPLICATION_ID, AT.plusSeconds(2));
    var otherMemberAdded =
        new MemberAddedToGroupEvent(second, lead, UUID.randomUUID(), AT.plusSeconds(3));
    var dissolved =
        new LinkedApplicationGroupDissolvedEvent(
            second, lead, lead, List.of(APPLICATION_ID), 3L, AT.plusSeconds(4));

    assertThat(fold(created).linkedGroupId()).isEqualTo(first);
    assertThat(fold(created, removed).linkedGroupId()).isNull();
    assertThat(fold(created, removed, added, otherMemberAdded).linkedGroupId()).isEqualTo(second);
    assertThat(fold(created, removed, added, dissolved).linkedGroupId()).isNull();
  }

  private static ApplicationLifecycleRelations fold(Object... payloads) {
    List<EventMessage> stream =
        Arrays.stream(payloads)
            .<EventMessage>map(
                payload -> new GenericEventMessage(new MessageType(payload.getClass()), payload))
            .toList();
    return ApplicationLifecycleRelations.fold(APPLICATION_ID, stream);
  }
}
