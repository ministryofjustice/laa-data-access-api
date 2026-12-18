package uk.gov.justice.laa.dstew.access.query.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreatedEventFixture.applicationCreatedEvent;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreatedEventFixture.applicationCreationDetails;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.modelling.StateManager;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.applicationcontent.ApplicationClient;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreationDetails;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationEvolve;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationState;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupAggregate;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupState;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.route.ApplicationGroupMembershipLookup;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.route.ApplicationGroupRouteKind;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.route.ApplicationGroupRouteMembership;
import uk.gov.justice.laa.dstew.access.query.utils.security.OfficeCodeReadAccessScope;
import uk.gov.justice.laa.dstew.access.query.utils.security.ReadAccessScope;
import uk.gov.justice.laa.dstew.access.query.utils.security.UnrestrictedReadAccessScope;

class RoutedGroupDetailTest {

  private static final UUID APPLICATION_ID = UUID.randomUUID();
  private static final UUID OTHER_ID = UUID.randomUUID();
  private static final UUID GROUP_ID = UUID.randomUUID();
  private static final ReadAccessScope ALL = new UnrestrictedReadAccessScope();

  private final ApplicationGroupMembershipLookup routes =
      mock(ApplicationGroupMembershipLookup.class);
  private final StateManager states = mock(StateManager.class);
  private final ProcessingContext context = mock(ProcessingContext.class);

  @Test
  void givenLinkedApplication_whenRead_thenReturnsGroupAndOtherMemberSummaries() {
    routeToGroup();
    groupLoads(group(false, List.of(APPLICATION_ID, OTHER_ID)));
    var other = submitted(OTHER_ID);
    memberLoads(OTHER_ID, other);

    var detail = RoutedGroupDetail.read(APPLICATION_ID, ALL, routes, states, context);

    assertThat(detail.group()).isNotNull();
    assertThat(detail.group().getGroupId()).isEqualTo(GROUP_ID);
    assertThat(detail.group().getLeadApplicationId()).isEqualTo(OTHER_ID);
    assertThat(detail.group().getMemberIds()).containsExactly(APPLICATION_ID, OTHER_ID);
    assertThat(detail.group().getVersion()).isEqualTo(3L);
    var data = other.content().orElseThrow();
    assertThat(detail.members())
        .containsOnlyKeys(OTHER_ID)
        .extractingByKey(OTHER_ID)
        .satisfies(
            member -> {
              assertThat(member.laaReference()).isEqualTo(data.laaReference());
              assertThat(member.status()).isEqualTo(other.getStatus());
              assertThat(member.clientFirstName()).isEqualTo(data.client().getFirstName());
              assertThat(member.clientLastName()).isEqualTo(data.client().getLastName());
            });
  }

  @Test
  void givenNoRoute_whenRead_thenFails() {
    when(routes.findMembershipByApplicationId(APPLICATION_ID)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> RoutedGroupDetail.read(APPLICATION_ID, ALL, routes, states, context))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Missing route");
  }

  @Test
  void givenGroupMissingThenDissolved_whenRead_thenFailsAfterOneRetry() {
    routeToGroup();
    when(states.loadEntity(LinkedApplicationGroupAggregate.class, GROUP_ID, context))
        .thenReturn(CompletableFuture.completedFuture(null))
        .thenReturn(CompletableFuture.completedFuture(group(true, List.of(APPLICATION_ID))));

    assertThatThrownBy(() -> RoutedGroupDetail.read(APPLICATION_ID, ALL, routes, states, context))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Cannot resolve current group membership");
  }

  @Test
  void givenMemberOutsideScopeOrWithoutContent_whenRead_thenFailsRatherThanReturnPartialData() {
    routeToGroup();
    groupLoads(group(false, List.of(APPLICATION_ID, OTHER_ID)));
    memberLoads(OTHER_ID, submitted(OTHER_ID));
    ReadAccessScope otherOffice = new OfficeCodeReadAccessScope(Set.of("9Z999Z"));

    assertThatThrownBy(
            () -> RoutedGroupDetail.read(APPLICATION_ID, otherOffice, routes, states, context))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("summary unavailable");

    memberLoads(OTHER_ID, new ApplicationState());
    assertThatThrownBy(() -> RoutedGroupDetail.read(APPLICATION_ID, ALL, routes, states, context))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Missing linked application content");
  }

  @Test
  void givenMemberMissingRequiredLabel_whenRead_thenFails() {
    routeToGroup();
    groupLoads(group(false, List.of(APPLICATION_ID, OTHER_ID)));
    var named = ApplicationClient.builder().firstName("Ada").lastName("Lovelace").build();

    for (var member :
        List.of(
            submitted(OTHER_ID, "LAA-123", null),
            submitted(
                OTHER_ID, "LAA-123", ApplicationClient.builder().lastName("Lovelace").build()),
            submitted(OTHER_ID, "LAA-123", ApplicationClient.builder().firstName("Ada").build()),
            submitted(OTHER_ID, null, named))) {
      memberLoads(OTHER_ID, member);
      assertThatThrownBy(() -> RoutedGroupDetail.read(APPLICATION_ID, ALL, routes, states, context))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("summary unavailable");
    }
  }

  private void routeToGroup() {
    var route = mock(ApplicationGroupRouteMembership.class);
    when(route.getRouteKind()).thenReturn(ApplicationGroupRouteKind.LINKED_GROUP);
    when(route.getGroupId()).thenReturn(GROUP_ID);
    when(routes.findMembershipByApplicationId(APPLICATION_ID)).thenReturn(Optional.of(route));
  }

  private void groupLoads(LinkedApplicationGroupAggregate group) {
    when(states.loadEntity(LinkedApplicationGroupAggregate.class, GROUP_ID, context))
        .thenReturn(CompletableFuture.completedFuture(group));
  }

  private void memberLoads(UUID id, ApplicationState state) {
    var aggregate = mock(ApplicationAggregate.class);
    when(aggregate.getApplicationId()).thenReturn(id);
    when(aggregate.getState()).thenReturn(state);
    when(states.loadEntity(ApplicationAggregate.class, id, context))
        .thenReturn(CompletableFuture.completedFuture(aggregate));
  }

  private static LinkedApplicationGroupAggregate group(boolean dissolved, List<UUID> members) {
    var state = mock(LinkedApplicationGroupState.class);
    when(state.isDissolved()).thenReturn(dissolved);
    when(state.memberIdsOrEmpty()).thenReturn(members);
    when(state.getGroupId()).thenReturn(GROUP_ID);
    when(state.getLeadApplicationId()).thenReturn(OTHER_ID);
    when(state.getGroupVersion()).thenReturn(3L);
    var aggregate = mock(LinkedApplicationGroupAggregate.class);
    when(aggregate.getState()).thenReturn(state);
    return aggregate;
  }

  private static ApplicationState submitted(UUID id) {
    return submitted(
        id, "LAA-123", ApplicationClient.builder().firstName("Ada").lastName("Lovelace").build());
  }

  private static ApplicationState submitted(
      UUID id, String laaReference, ApplicationClient client) {
    var state = new ApplicationState();
    var details = applicationCreationDetails(id);
    var withClient =
        new ApplicationCreationDetails(
            details.status(),
            laaReference,
            client,
            details.provider(),
            details.opponents(),
            details.schemaVersion(),
            details.submittedAt(),
            details.usedDelegatedFunctions(),
            details.categoryOfLaw(),
            details.matterType(),
            details.categoryOfLawCode(),
            details.matterTypeCode(),
            details.proceedings(),
            details.occurredAt(),
            details.potentialDuplicates());
    ApplicationEvolve.apply(state, applicationCreatedEvent(id, withClient));
    return state;
  }
}
