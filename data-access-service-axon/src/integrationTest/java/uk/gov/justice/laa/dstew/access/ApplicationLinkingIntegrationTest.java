package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreateRequestFixture.defaultClientFirstName;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreateRequestFixture.validCreateApplicationRequest;

import jakarta.annotation.PostConstruct;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.EstablishLinkedApplicationGroupCommand;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.MemberAddedToGroupEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.route.ApplicationGroupRoute;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.route.ApplicationGroupRouteKind;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.route.ApplicationGroupRouteRepository;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.model.ApplicationCreateRequest;
import uk.gov.justice.laa.dstew.access.model.ApplicationLinkRequest;
import uk.gov.justice.laa.dstew.access.model.ApplicationLinkType;
import uk.gov.justice.laa.dstew.access.model.ApplicationResponse;
import uk.gov.justice.laa.dstew.access.model.ApplicationStatus;
import uk.gov.justice.laa.dstew.access.model.ApplicationSummary;
import uk.gov.justice.laa.dstew.access.model.ApplicationSummaryResponse;
import uk.gov.justice.laa.dstew.access.model.DomainEventType;
import uk.gov.justice.laa.dstew.access.model.EventHistoryRequest;
import uk.gov.justice.laa.dstew.access.model.LinkedApplicationSummaryResponse;
import uk.gov.justice.laa.dstew.access.model.LinkedGroupChangeRequest;
import uk.gov.justice.laa.dstew.access.query.application.history.ApplicationHistoryEventResult;
import uk.gov.justice.laa.dstew.access.query.application.history.ApplicationHistoryResult;
import uk.gov.justice.laa.dstew.access.query.application.history.FindApplicationHistoryQuery;
import uk.gov.justice.laa.dstew.access.query.application.linkedgroup.LinkedApplicationGroupReadModel;
import uk.gov.justice.laa.dstew.access.query.application.linkedgroup.LinkedApplicationGroupReadRepository;
import uk.gov.justice.laa.dstew.access.testsupport.TestJwtDecoderConfig;
import uk.gov.justice.laa.dstew.access.testutils.EventTypeNames;
import uk.gov.justice.laa.dstew.access.version.VersionToken;
import util.ProjectionAwaiter;

@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"feature.enable-dev-token=true"})
@AutoConfigureTestRestTemplate
@Import(TestJwtDecoderConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public class ApplicationLinkingIntegrationTest {

  @Container @ServiceConnection
  static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

  @LocalServerPort private int port;

  @Autowired private TestRestTemplate restTemplate;

  @Autowired private ObjectMapper objectMapper;

  @Autowired private JdbcTemplate jdbcTemplate;

  @Autowired private CommandGateway commandGateway;

  @Autowired private QueryGateway queryGateway;

  @Autowired private ApplicationGroupRouteRepository applicationGroupRouteRepository;

  @Autowired private LinkedApplicationGroupReadRepository groupReadRepository;

  private ProjectionAwaiter projectionAwaiter;

  @PostConstruct
  void initialiseProjectionAwaiter() {
    projectionAwaiter = new ProjectionAwaiter(queryGateway);
  }

  @Test
  void givenTwoStandaloneApplications_whenApplicationsAreLinked_thenLinkIsSuccessful() {
    UUID sourceApplicationId = UUID.randomUUID();
    UUID targetApplicationId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(sourceApplicationId, clientLastName);
    createApplication(targetApplicationId, clientLastName);
    long createdEventCount =
        countDomainEvents(EventTypeNames.of(LinkedApplicationGroupCreatedEvent.class));

    ResponseEntity<Void> response = linkApplication(sourceApplicationId, targetApplicationId);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

    var routesByApplicationId = awaitRoutes(sourceApplicationId, targetApplicationId);
    ApplicationGroupRoute targetRoute = routesByApplicationId.get(targetApplicationId);
    ApplicationGroupRoute sourceRoute = routesByApplicationId.get(sourceApplicationId);
    UUID groupId = targetRoute.getGroupId();
    assertThat(targetRoute.getRouteKind()).isEqualTo(ApplicationGroupRouteKind.LINKED_GROUP);
    assertThat(sourceRoute.getRouteKind()).isEqualTo(ApplicationGroupRouteKind.LINKED_GROUP);
    assertThat(groupId).isNotNull().isNotIn(sourceApplicationId, targetApplicationId);
    assertThat(sourceRoute.getGroupId()).isEqualTo(groupId);
    assertThat(countDomainEvents(EventTypeNames.of(LinkedApplicationGroupCreatedEvent.class)))
        .isEqualTo(createdEventCount + 1);
    assertThat(
            countDomainEvents(groupId, EventTypeNames.of(LinkedApplicationGroupCreatedEvent.class)))
        .isOne();

    LinkedApplicationGroupReadModel group =
        awaitGroupProjection(
            groupId, targetApplicationId, targetApplicationId, sourceApplicationId);
    assertThat(group.getMemberIds())
        .containsExactlyInAnyOrder(targetApplicationId, sourceApplicationId);
    assertThat(group.getLeadApplicationId()).isEqualTo(targetApplicationId);

    var applicationSummaries =
        awaitApplicationSummaryGroup(clientLastName, targetApplicationId, sourceApplicationId);
    assertApplicationSummaryGroup(applicationSummaries, targetApplicationId, sourceApplicationId);

    ResponseEntity<ApplicationResponse> targetResponse =
        getApplicationResponse(targetApplicationId);
    ResponseEntity<ApplicationResponse> sourceResponse =
        getApplicationResponse(sourceApplicationId);
    assertThat(targetResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(targetResponse.getBody().getIsLead()).isTrue();
    assertThat(targetResponse.getBody().getLinkedApplications())
        .singleElement()
        .satisfies(
            linkedApplication -> {
              assertThat(linkedApplication.getApplicationId()).isEqualTo(sourceApplicationId);
              assertThat(linkedApplication.getIsLead()).isFalse();
              assertThat(linkedApplication.getStatus())
                  .isEqualTo(ApplicationStatus.APPLICATION_SUBMITTED);
              assertThat(linkedApplication.getClientFirstName())
                  .isEqualTo(defaultClientFirstName());
              assertThat(linkedApplication.getClientLastName()).isEqualTo(clientLastName);
            });
    assertThat(sourceResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(sourceResponse.getBody().getIsLead()).isFalse();
    assertThat(sourceResponse.getBody().getLinkedApplications())
        .singleElement()
        .satisfies(
            linkedApplication -> {
              assertThat(linkedApplication.getApplicationId()).isEqualTo(targetApplicationId);
              assertThat(linkedApplication.getIsLead()).isTrue();
              assertThat(linkedApplication.getStatus())
                  .isEqualTo(ApplicationStatus.APPLICATION_SUBMITTED);
              assertThat(linkedApplication.getClientFirstName())
                  .isEqualTo(defaultClientFirstName());
              assertThat(linkedApplication.getClientLastName()).isEqualTo(clientLastName);
            });
  }

  @Test
  void
      givenProviderTokenWithOfficeAccess_whenLinkingApplicationsInThatOffice_thenLinkIsSuccessful() {
    UUID sourceApplicationId = UUID.randomUUID();
    UUID targetApplicationId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(sourceApplicationId, clientLastName, "1A001B");
    createApplication(targetApplicationId, clientLastName, "1A001B");

    ResponseEntity<Void> response =
        linkApplication(
            sourceApplicationId,
            targetApplicationId,
            null,
            TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    var routesByApplicationId = awaitRoutes(sourceApplicationId, targetApplicationId);
    assertThat(routesByApplicationId.get(sourceApplicationId).getGroupId())
        .isEqualTo(routesByApplicationId.get(targetApplicationId).getGroupId())
        .isNotNull();
  }

  @Test
  void
      givenProviderTokenWithoutOfficeAccess_whenLinkingApplications_thenRequestIsForbiddenAndDoesNotMutateRoutesOrEvents() {
    UUID sourceApplicationId = UUID.randomUUID();
    UUID targetApplicationId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(sourceApplicationId, clientLastName, "1A001B");
    createApplication(targetApplicationId, clientLastName, "1A001B");
    long groupEventCount = countGroupEvents();

    ResponseEntity<Void> response =
        linkApplication(
            sourceApplicationId,
            targetApplicationId,
            null,
            TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    assertStandaloneRoute(sourceApplicationId);
    assertStandaloneRoute(targetApplicationId);
    assertThat(countGroupEvents()).isEqualTo(groupEventCount);
  }

  @Test
  void
      givenProviderTokenWithoutOfficeAccess_whenChangingLinkedGroup_thenRequestsAreForbiddenAndDoNotMutateTheGroup() {
    UUID sourceApplicationId = UUID.randomUUID();
    UUID targetApplicationId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(sourceApplicationId, clientLastName, "1A001B");
    createApplication(targetApplicationId, clientLastName, "1A001B");
    assertThat(linkApplication(sourceApplicationId, targetApplicationId).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    var routes = awaitRoutes(sourceApplicationId, targetApplicationId);
    UUID groupId = routes.get(targetApplicationId).getGroupId();
    LinkedApplicationGroupReadModel group =
        awaitGroupProjection(
            groupId, targetApplicationId, targetApplicationId, sourceApplicationId);
    long eventCount = countDomainEvents(groupId);
    String versionToken = token(groupId, group.getVersion());

    ResponseEntity<Void> makeLeadResponse =
        makeApplicationLead(
            sourceApplicationId, versionToken, TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN);
    ResponseEntity<Void> unlinkResponse =
        unlinkApplication(
            sourceApplicationId, versionToken, TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN);

    assertThat(makeLeadResponse.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(unlinkResponse.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    assertRoutesInGroup(groupId, sourceApplicationId, targetApplicationId);
    assertThat(
            awaitGroupProjection(
                groupId, targetApplicationId, targetApplicationId, sourceApplicationId))
        .isNotNull();
    assertThat(countDomainEvents(groupId)).isEqualTo(eventCount);
  }

  @ParameterizedTest
  @CsvSource({
    "true, true, true",
    "true, true, false",
    "true, false, true",
    "true, false, false",
    "false, true, true",
    "false, true, false",
    "false, false, true",
    "false, false, false"
  })
  void givenApplicationAlreadyInTargetGroup_whenLinkedAgain_thenNoContentAndNoNewStateOrPayload(
      boolean suppliedHistory, boolean targetLead, boolean storedHistory) {
    UUID leadId = UUID.randomUUID();
    UUID memberId = UUID.randomUUID();
    UUID joiningId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(leadId, clientLastName);
    createApplication(memberId, clientLastName);
    createApplication(joiningId, clientLastName);
    var creation = new ApplicationLinkRequest(leadId, ApplicationLinkType.FAMILY);
    if (storedHistory) {
      creation.setEventHistory(
          new EventHistoryRequest().eventDescription("Original creation description"));
    }
    assertThat(
            restTemplate
                .exchange(
                    "/api/v0/applications/" + memberId + "/link",
                    HttpMethod.POST,
                    new HttpEntity<>(creation, headers()),
                    Void.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    UUID groupId = awaitRoute(leadId, ApplicationGroupRouteKind.LINKED_GROUP).getGroupId();
    assertThat(linkApplication(joiningId, leadId, token(groupId, 0)).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    List<UUID> applications = List.of(leadId, memberId, joiningId);
    await()
        .atMost(15, TimeUnit.SECONDS)
        .pollInterval(100, TimeUnit.MILLISECONDS)
        .until(
            () ->
                Stream.of(leadId, memberId, joiningId)
                        .flatMap(id -> groupHistory(id).stream())
                        .count()
                    == 5);
    assertThat(
            Stream.of(leadId, memberId)
                .flatMap(id -> groupHistory(id).stream())
                .filter(event -> event.eventDescription() != null))
        .hasSize(storedHistory ? 2 : 0);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.linked_group_justification WHERE group_id = ?",
                Long.class,
                groupId))
        .isEqualTo(storedHistory ? 1 : 0);
    var before = LinkedGroupStateSnapshot.capture(jdbcTemplate, groupId, applications);

    var request =
        new ApplicationLinkRequest(targetLead ? leadId : memberId, ApplicationLinkType.FAMILY);
    request.setLinkedGroupVersion(token(groupId, 1));
    if (suppliedHistory) {
      request.setEventHistory(
          new EventHistoryRequest().eventDescription("Discarded no-op description"));
    }
    var response =
        restTemplate.exchange(
            "/api/v0/applications/" + joiningId + "/link",
            HttpMethod.POST,
            new HttpEntity<>(request, headers()),
            Void.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    before.assertUnchangedAfterProjectionsSettle(jdbcTemplate, groupId, applications);
  }

  @Test
  void givenProviderTokenWithOfficeAccess_whenMakingApplicationLead_thenLinkedGroupIsUpdated() {
    UUID sourceApplicationId = UUID.randomUUID();
    UUID targetApplicationId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(sourceApplicationId, clientLastName, "1A001B");
    createApplication(targetApplicationId, clientLastName, "1A001B");
    assertThat(linkApplication(sourceApplicationId, targetApplicationId).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    UUID groupId =
        awaitRoutes(sourceApplicationId, targetApplicationId).get(targetApplicationId).getGroupId();
    LinkedApplicationGroupReadModel group =
        awaitGroupProjection(
            groupId, targetApplicationId, targetApplicationId, sourceApplicationId);

    ResponseEntity<Void> response =
        makeApplicationLead(
            sourceApplicationId,
            token(groupId, group.getVersion()),
            TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(
            awaitGroupProjection(
                groupId, sourceApplicationId, targetApplicationId, sourceApplicationId))
        .isNotNull();
  }

  @Test
  void
      givenProviderTokenWithOfficeAccess_whenUnlinkingApplication_thenApplicationIsRemovedFromTheGroup() {
    UUID sourceApplicationId = UUID.randomUUID();
    UUID targetApplicationId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(sourceApplicationId, clientLastName, "1A001B");
    createApplication(targetApplicationId, clientLastName, "1A001B");
    assertThat(linkApplication(sourceApplicationId, targetApplicationId).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    UUID groupId =
        awaitRoutes(sourceApplicationId, targetApplicationId).get(targetApplicationId).getGroupId();
    LinkedApplicationGroupReadModel group =
        awaitGroupProjection(
            groupId, targetApplicationId, targetApplicationId, sourceApplicationId);

    ResponseEntity<Void> response =
        unlinkApplication(
            sourceApplicationId,
            token(groupId, group.getVersion()),
            TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    assertStandaloneRoute(sourceApplicationId);
  }

  @Test
  void givenProviderToken_whenReferencingMissingRoutes_thenRequestsDoNotMutateAnyLinkedGroup() {
    UUID missingApplicationId = UUID.randomUUID();
    long groupEventCount = countGroupEvents();
    String versionToken = token(UUID.randomUUID(), 0);

    ResponseEntity<Void> linkResponse =
        linkApplication(
            missingApplicationId,
            UUID.randomUUID(),
            null,
            TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    ResponseEntity<Void> makeLeadResponse =
        makeApplicationLead(
            missingApplicationId, versionToken, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    ResponseEntity<Void> unlinkResponse =
        unlinkApplication(
            missingApplicationId, versionToken, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);

    assertThat(linkResponse.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(makeLeadResponse.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(unlinkResponse.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(countGroupEvents()).isEqualTo(groupEventCount);
    assertThat(applicationGroupRouteRepository.findById(missingApplicationId)).isEmpty();
  }

  @Test
  void givenApplicationsFromDifferentOffices_whenApplicationsAreLinked_thenRequestIsRejected() {
    UUID sourceApplicationId = UUID.randomUUID();
    UUID targetApplicationId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(sourceApplicationId, clientLastName, "1A001B");
    createApplication(targetApplicationId, clientLastName, "2B002C");
    long groupEventCount = countGroupEvents();

    ResponseEntity<Void> response = linkApplication(sourceApplicationId, targetApplicationId);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(countGroupEvents()).isEqualTo(groupEventCount);
    assertStandaloneRoute(sourceApplicationId);
    assertStandaloneRoute(targetApplicationId);
  }

  @Test
  void givenApplicationWithoutOfficeCode_whenApplicationIsCreated_thenRequestIsRejected() {
    UUID applicationId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    var request = createApplicationRequest(applicationId, clientLastName);
    var applicationContent = new HashMap<>(request.getApplicationContent());
    var originalProvider = (Map<?, ?>) applicationContent.get("provider");
    var provider = new HashMap<String, Object>();
    originalProvider.forEach((key, value) -> provider.put(key.toString(), value));
    provider.remove("officeCode");
    applicationContent.put("provider", provider);
    request.setApplicationContent(applicationContent);

    var draft =
        uk.gov.justice.laa.dstew.access.model.CreateApplicationDraftRequest.builder()
            .id(request.getId())
            .status(request.getStatus())
            .laaReference(request.getLaaReference())
            .applicationContent(request.getApplicationContent())
            .build();
    var response =
        restTemplate.postForEntity(
            "http://localhost:" + port + "/api/v0/application-drafts",
            new HttpEntity<>(draft, headers()),
            Void.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(countRoutes(applicationId)).isZero();
  }

  @Test
  void
      givenStandaloneSourceAndGroupedTarget_whenApplicationsAreLinked_thenSourceJoinsTargetGroup() {
    UUID sourceApplicationId = UUID.randomUUID();
    UUID targetApplicationId = UUID.randomUUID();
    UUID existingMemberApplicationId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(sourceApplicationId, clientLastName);
    createApplication(targetApplicationId, clientLastName);
    createApplication(existingMemberApplicationId, clientLastName);
    assertThat(linkApplication(existingMemberApplicationId, targetApplicationId).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    UUID groupId =
        awaitRoutes(targetApplicationId, existingMemberApplicationId)
            .get(targetApplicationId)
            .getGroupId();
    awaitGroupProjection(
        groupId, targetApplicationId, targetApplicationId, existingMemberApplicationId);
    long memberAddedEventCount =
        countDomainEvents(groupId, EventTypeNames.of(MemberAddedToGroupEvent.class));

    ResponseEntity<Void> response =
        linkApplication(sourceApplicationId, targetApplicationId, token(groupId, 0));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(countDomainEvents(groupId, EventTypeNames.of(MemberAddedToGroupEvent.class)))
        .isEqualTo(memberAddedEventCount + 1);
    assertRoutesInGroup(
        groupId, targetApplicationId, existingMemberApplicationId, sourceApplicationId);
    LinkedApplicationGroupReadModel group =
        awaitGroupProjection(
            groupId,
            targetApplicationId,
            targetApplicationId,
            existingMemberApplicationId,
            sourceApplicationId);
    assertThat(group.getLeadApplicationId()).isEqualTo(targetApplicationId);
    assertThat(group.getMemberIds())
        .containsExactlyInAnyOrder(
            targetApplicationId, existingMemberApplicationId, sourceApplicationId);
  }

  @Test
  void givenSameSourceAndTarget_whenApplicationsAreLinked_thenRequestIsRejected() {
    UUID applicationId = UUID.randomUUID();
    createApplication(applicationId, uniqueClientLastName());
    long groupEventCount = countGroupEvents();

    ResponseEntity<Void> response = linkApplication(applicationId, applicationId);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(countGroupEvents()).isEqualTo(groupEventCount);
    assertStandaloneRoute(applicationId);
  }

  @Test
  void givenSourceAlreadyBelongsToAnotherGroup_whenApplicationsAreLinked_thenRequestConflicts() {
    UUID sourceApplicationId = UUID.randomUUID();
    UUID originalLeadApplicationId = UUID.randomUUID();
    UUID targetApplicationId = UUID.randomUUID();
    UUID targetLeadApplicationId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(sourceApplicationId, clientLastName);
    createApplication(originalLeadApplicationId, clientLastName);
    createApplication(targetApplicationId, clientLastName);
    createApplication(targetLeadApplicationId, clientLastName);
    assertThat(linkApplication(sourceApplicationId, originalLeadApplicationId).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    UUID originalGroupId =
        awaitRoutes(sourceApplicationId, originalLeadApplicationId)
            .get(sourceApplicationId)
            .getGroupId();
    awaitGroupProjection(
        originalGroupId, originalLeadApplicationId, originalLeadApplicationId, sourceApplicationId);
    assertThat(linkApplication(targetApplicationId, targetLeadApplicationId).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    UUID targetGroupId =
        awaitRoutes(targetApplicationId, targetLeadApplicationId)
            .get(targetApplicationId)
            .getGroupId();
    awaitGroupProjection(
        targetGroupId, targetLeadApplicationId, targetLeadApplicationId, targetApplicationId);
    long groupEventCount = countGroupEvents();

    ResponseEntity<Void> response =
        linkApplication(sourceApplicationId, targetApplicationId, token(targetGroupId, 0));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(countGroupEvents()).isEqualTo(groupEventCount);
    assertRoutesInGroup(originalGroupId, originalLeadApplicationId, sourceApplicationId);
    assertRoutesInGroup(targetGroupId, targetLeadApplicationId, targetApplicationId);
    assertGroupMembers(
        awaitGroupProjection(
            originalGroupId,
            originalLeadApplicationId,
            originalLeadApplicationId,
            sourceApplicationId),
        originalLeadApplicationId,
        originalLeadApplicationId,
        sourceApplicationId);
    assertGroupMembers(
        awaitGroupProjection(
            targetGroupId, targetLeadApplicationId, targetLeadApplicationId, targetApplicationId),
        targetLeadApplicationId,
        targetLeadApplicationId,
        targetApplicationId);
  }

  @Test
  void
      givenRepeatedSourceToTargetLinkRequest_whenApplicationsAreLinked_thenSecondRequestIsIdempotent() {
    UUID sourceApplicationId = UUID.randomUUID();
    UUID targetApplicationId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(sourceApplicationId, clientLastName);
    createApplication(targetApplicationId, clientLastName);

    ResponseEntity<Void> firstResponse = linkApplication(sourceApplicationId, targetApplicationId);

    assertThat(firstResponse.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    UUID groupId =
        awaitRoutes(sourceApplicationId, targetApplicationId).get(targetApplicationId).getGroupId();
    LinkedApplicationGroupReadModel initialGroup =
        awaitGroupProjection(
            groupId, targetApplicationId, targetApplicationId, sourceApplicationId);
    long createdEventCount =
        countDomainEvents(groupId, EventTypeNames.of(LinkedApplicationGroupCreatedEvent.class));
    long memberAddedEventCount =
        countDomainEvents(groupId, EventTypeNames.of(MemberAddedToGroupEvent.class));

    ResponseEntity<Void> secondResponse =
        linkApplication(sourceApplicationId, targetApplicationId, token(groupId, 0));

    assertThat(secondResponse.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(
            countDomainEvents(groupId, EventTypeNames.of(LinkedApplicationGroupCreatedEvent.class)))
        .isEqualTo(createdEventCount);
    assertThat(countDomainEvents(groupId, EventTypeNames.of(MemberAddedToGroupEvent.class)))
        .isEqualTo(memberAddedEventCount);
    LinkedApplicationGroupReadModel finalGroup =
        awaitGroupProjection(
            groupId, targetApplicationId, targetApplicationId, sourceApplicationId);
    assertThat(finalGroup.getMemberIds()).containsExactlyElementsOf(initialGroup.getMemberIds());
    assertThat(new HashSet<>(finalGroup.getMemberIds())).hasSameSizeAs(finalGroup.getMemberIds());
  }

  @Test
  void givenUnsupportedRawJsonLinkType_whenApplicationsAreLinked_thenRequestIsRejected() {
    UUID sourceApplicationId = UUID.randomUUID();
    UUID targetApplicationId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(sourceApplicationId, clientLastName);
    createApplication(targetApplicationId, clientLastName);
    long groupEventCount = countGroupEvents();
    long groupProjectionCount = groupReadRepository.count();
    String requestBody =
        """
                {
                  "applicationId": "%s",
                  "linkType": "OTHER"
                }
                """
            .formatted(targetApplicationId);

    ResponseEntity<String> response = linkApplicationWithRawJson(sourceApplicationId, requestBody);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(countGroupEvents()).isEqualTo(groupEventCount);
    assertThat(groupReadRepository.count()).isEqualTo(groupProjectionCount);
    assertStandaloneRoute(sourceApplicationId);
    assertStandaloneRoute(targetApplicationId);
  }

  @Test
  void givenMissingSourceApplication_whenApplicationsAreLinked_thenRequestReturnsNotFound() {
    UUID missingSourceApplicationId = UUID.randomUUID();
    UUID targetApplicationId = UUID.randomUUID();
    createApplication(targetApplicationId, uniqueClientLastName());
    long groupEventCount = countGroupEvents();

    ResponseEntity<Void> response =
        linkApplication(missingSourceApplicationId, targetApplicationId);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(countGroupEvents()).isEqualTo(groupEventCount);
    assertStandaloneRoute(targetApplicationId);
  }

  @Test
  void givenMissingTargetApplication_whenApplicationsAreLinked_thenRequestReturnsNotFound() {
    UUID sourceApplicationId = UUID.randomUUID();
    UUID missingTargetApplicationId = UUID.randomUUID();
    createApplication(sourceApplicationId, uniqueClientLastName());
    long groupEventCount = countGroupEvents();

    ResponseEntity<Void> response =
        linkApplication(sourceApplicationId, missingTargetApplicationId);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(countGroupEvents()).isEqualTo(groupEventCount);
    assertStandaloneRoute(sourceApplicationId);
  }

  @Test
  void givenStaleVersion_whenJoiningGroup_thenConflict() {
    UUID sourceApplicationId = UUID.randomUUID();
    UUID targetApplicationId = UUID.randomUUID();
    UUID firstAssociateId = UUID.randomUUID();
    UUID secondAssociateId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(sourceApplicationId, clientLastName);
    createApplication(targetApplicationId, clientLastName);
    createApplication(firstAssociateId, clientLastName);
    createApplication(secondAssociateId, clientLastName);
    assertThat(linkApplication(firstAssociateId, targetApplicationId).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    var targetRoute = awaitRoute(targetApplicationId, ApplicationGroupRouteKind.LINKED_GROUP);
    assertThat(
            linkApplication(
                    secondAssociateId, targetApplicationId, token(targetRoute.getGroupId(), 0))
                .getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    var groupId = targetRoute.getGroupId();
    long membersBefore =
        countDomainEvents(groupId, EventTypeNames.of(MemberAddedToGroupEvent.class));

    ResponseEntity<Void> response =
        linkApplication(sourceApplicationId, targetApplicationId, token(groupId, 0));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(countDomainEvents(groupId, EventTypeNames.of(MemberAddedToGroupEvent.class)))
        .isEqualTo(membersBefore);
    assertStandaloneRoute(sourceApplicationId);
  }

  @Test
  void givenMissingVersion_whenJoiningGroup_thenConflict() {
    UUID sourceApplicationId = UUID.randomUUID();
    UUID targetApplicationId = UUID.randomUUID();
    UUID associateId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(sourceApplicationId, clientLastName);
    createApplication(targetApplicationId, clientLastName);
    createApplication(associateId, clientLastName);
    assertThat(linkApplication(associateId, targetApplicationId).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    awaitRoute(targetApplicationId, ApplicationGroupRouteKind.LINKED_GROUP);

    ResponseEntity<Void> response = linkApplication(sourceApplicationId, targetApplicationId);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertStandaloneRoute(sourceApplicationId);
  }

  @Test
  void givenVersionForStandaloneTarget_whenLinked_thenConflict() {
    UUID sourceApplicationId = UUID.randomUUID();
    UUID targetApplicationId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(sourceApplicationId, clientLastName);
    createApplication(targetApplicationId, clientLastName);
    long eventsBefore = countGroupEvents();

    ResponseEntity<Void> response =
        linkApplication(sourceApplicationId, targetApplicationId, token(UUID.randomUUID(), 0));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(countGroupEvents()).isEqualTo(eventsBefore);
    assertStandaloneRoute(sourceApplicationId);
    assertStandaloneRoute(targetApplicationId);
  }

  @Test
  void
      givenConcurrentRequestsLinkingOneSourceToDifferentTargetGroups_whenApplicationsAreLinked_thenOneSucceedsAndOneConflicts()
          throws Exception {
    UUID sourceApplicationId = UUID.randomUUID();
    UUID firstTargetApplicationId = UUID.randomUUID();
    UUID firstExistingMemberApplicationId = UUID.randomUUID();
    UUID secondTargetApplicationId = UUID.randomUUID();
    UUID secondExistingMemberApplicationId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(sourceApplicationId, clientLastName);
    createApplication(firstTargetApplicationId, clientLastName);
    createApplication(firstExistingMemberApplicationId, clientLastName);
    createApplication(secondTargetApplicationId, clientLastName);
    createApplication(secondExistingMemberApplicationId, clientLastName);
    assertThat(
            linkApplication(firstExistingMemberApplicationId, firstTargetApplicationId)
                .getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    UUID firstGroupId =
        awaitRoutes(firstTargetApplicationId, firstExistingMemberApplicationId)
            .get(firstTargetApplicationId)
            .getGroupId();
    awaitGroupProjection(
        firstGroupId,
        firstTargetApplicationId,
        firstTargetApplicationId,
        firstExistingMemberApplicationId);
    assertThat(
            linkApplication(secondExistingMemberApplicationId, secondTargetApplicationId)
                .getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    UUID secondGroupId =
        awaitRoutes(secondTargetApplicationId, secondExistingMemberApplicationId)
            .get(secondTargetApplicationId)
            .getGroupId();
    awaitGroupProjection(
        secondGroupId,
        secondTargetApplicationId,
        secondTargetApplicationId,
        secondExistingMemberApplicationId);
    long memberAddedEventCount =
        countDomainEvents(firstGroupId, EventTypeNames.of(MemberAddedToGroupEvent.class))
            + countDomainEvents(secondGroupId, EventTypeNames.of(MemberAddedToGroupEvent.class));

    CyclicBarrier barrier = new CyclicBarrier(2);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      CompletableFuture<ResponseEntity<Void>> first =
          concurrentLink(
              executor,
              barrier,
              sourceApplicationId,
              firstTargetApplicationId,
              token(firstGroupId, 0));
      CompletableFuture<ResponseEntity<Void>> second =
          concurrentLink(
              executor,
              barrier,
              sourceApplicationId,
              secondTargetApplicationId,
              token(secondGroupId, 0));

      assertThat(List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
          .extracting(ResponseEntity::getStatusCode)
          .containsExactlyInAnyOrder(HttpStatus.NO_CONTENT, HttpStatus.CONFLICT);
    } finally {
      executor.shutdown();
    }

    ApplicationGroupRoute sourceRoute =
        awaitRoute(sourceApplicationId, ApplicationGroupRouteKind.LINKED_GROUP);
    assertThat(sourceRoute.getGroupId()).isIn(firstGroupId, secondGroupId);
    assertThat(countRoutes(sourceApplicationId)).isOne();
    assertThat(
            countDomainEvents(firstGroupId, EventTypeNames.of(MemberAddedToGroupEvent.class))
                + countDomainEvents(
                    secondGroupId, EventTypeNames.of(MemberAddedToGroupEvent.class)))
        .isEqualTo(memberAddedEventCount + 1);
    if (sourceRoute.getGroupId().equals(firstGroupId)) {
      assertGroupMembers(
          awaitGroupProjection(
              firstGroupId,
              firstTargetApplicationId,
              firstTargetApplicationId,
              firstExistingMemberApplicationId,
              sourceApplicationId),
          firstTargetApplicationId,
          firstTargetApplicationId,
          firstExistingMemberApplicationId,
          sourceApplicationId);
      assertGroupMembers(
          awaitGroupProjection(
              secondGroupId,
              secondTargetApplicationId,
              secondTargetApplicationId,
              secondExistingMemberApplicationId),
          secondTargetApplicationId,
          secondTargetApplicationId,
          secondExistingMemberApplicationId);
    } else {
      assertGroupMembers(
          awaitGroupProjection(
              firstGroupId,
              firstTargetApplicationId,
              firstTargetApplicationId,
              firstExistingMemberApplicationId),
          firstTargetApplicationId,
          firstTargetApplicationId,
          firstExistingMemberApplicationId);
      assertGroupMembers(
          awaitGroupProjection(
              secondGroupId,
              secondTargetApplicationId,
              secondTargetApplicationId,
              secondExistingMemberApplicationId,
              sourceApplicationId),
          secondTargetApplicationId,
          secondTargetApplicationId,
          secondExistingMemberApplicationId,
          sourceApplicationId);
    }
  }

  @Test
  void givenRouteUpdateFails_whenLinkedGroupCommandIsDispatched_thenEventAndRoutesRollBack() {
    UUID groupId = UUID.randomUUID();
    UUID leadApplicationId = UUID.randomUUID();
    UUID memberApplicationId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(leadApplicationId, clientLastName);
    createApplication(memberApplicationId, clientLastName);
    var command =
        new EstablishLinkedApplicationGroupCommand(
            groupId, leadApplicationId, memberApplicationId, Instant.now());

    try {
      jdbcTemplate.execute(
          """
                    CREATE OR REPLACE FUNCTION axon.reject_test_group_route_update()
                    RETURNS trigger AS $$
                    BEGIN
                      IF NEW.group_id = '%s' THEN
                        RAISE EXCEPTION 'forced application group route update failure';
                      END IF;
                      RETURN NEW;
                    END;
                    $$ LANGUAGE plpgsql
                    """
              .formatted(groupId));
      jdbcTemplate.execute(
          """
                    CREATE TRIGGER reject_test_group_route_update
                    BEFORE UPDATE ON axon.application_group_route
                    FOR EACH ROW EXECUTE FUNCTION axon.reject_test_group_route_update()
                    """);
      assertThatThrownBy(() -> commandGateway.sendAndWait(command))
          .satisfies(
              failure ->
                  assertThat(rootCause(failure))
                      .hasMessageContaining("forced application group route update failure"));
    } finally {
      jdbcTemplate.execute(
          "DROP TRIGGER IF EXISTS reject_test_group_route_update ON axon.application_group_route");
      jdbcTemplate.execute("DROP FUNCTION IF EXISTS axon.reject_test_group_route_update()");
    }

    assertThat(countDomainEvents(groupId)).isZero();
    assertThat(groupReadRepository.findById(groupId)).isEmpty();
    assertStandaloneRoute(leadApplicationId);
    assertStandaloneRoute(memberApplicationId);
  }

  @Test
  void givenMissingRoutes_whenLinkedGroupCommandIsDispatched_thenEventAppendRollsBack() {
    UUID groupId = UUID.randomUUID();
    UUID leadApplicationId = UUID.randomUUID();
    UUID memberApplicationId = UUID.randomUUID();
    String clientLastName = uniqueClientLastName();
    createApplication(leadApplicationId, clientLastName);
    createApplication(memberApplicationId, clientLastName);
    jdbcTemplate.update(
        "DELETE FROM axon.application_group_route WHERE application_id IN (?, ?)",
        leadApplicationId,
        memberApplicationId);

    var command =
        new EstablishLinkedApplicationGroupCommand(
            groupId, leadApplicationId, memberApplicationId, Instant.now());

    assertThatThrownBy(() -> commandGateway.sendAndWait(command))
        .satisfies(
            failure -> {
              Throwable rootCause = rootCause(failure);
              assertThat(rootCause).isInstanceOf(ResourceNotFoundException.class);
              assertThat(rootCause)
                  .hasMessageContaining("No application group routes found for applications");
            });

    assertThat(countDomainEvents(groupId)).isZero();
    assertThat(groupReadRepository.findById(groupId)).isEmpty();
  }

  private long countDomainEvents(String payloadType) {
    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM axon.domain_event_entry WHERE payload_type = ?",
            Long.class,
            payloadType));
  }

  private long countDomainEvents(UUID aggregateId, String payloadType) {
    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            """
                                SELECT COUNT(*)
                                FROM axon.domain_event_entry
                                WHERE aggregate_identifier = ?
                                  AND payload_type = ?
                                """,
            Long.class,
            aggregateId.toString(),
            payloadType));
  }

  private long countDomainEvents(UUID aggregateId) {
    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?",
            Long.class,
            aggregateId.toString()));
  }

  private long countGroupEvents() {
    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            """
                                SELECT COUNT(*)
                                FROM axon.domain_event_entry
                                WHERE payload_type IN (?, ?)
                                """,
            Long.class,
            EventTypeNames.of(LinkedApplicationGroupCreatedEvent.class),
            EventTypeNames.of(MemberAddedToGroupEvent.class)));
  }

  private long countRoutes(UUID applicationId) {
    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM axon.application_group_route WHERE application_id = ?",
            Long.class,
            applicationId));
  }

  private ResponseEntity<Void> linkApplication(UUID sourceId, UUID targetId) {
    return linkApplication(sourceId, targetId, null);
  }

  private static String token(UUID groupId, long version) {
    return VersionToken.linkedGroup(groupId, version).encode();
  }

  private ResponseEntity<Void> linkApplication(UUID sourceId, UUID targetId, String token) {
    return linkApplication(sourceId, targetId, token, TestJwtDecoderConfig.BEARER_TOKEN);
  }

  private ResponseEntity<Void> linkApplication(
      UUID sourceId, UUID targetId, String token, String bearerToken) {
    ApplicationLinkRequest request =
        new ApplicationLinkRequest(targetId, ApplicationLinkType.FAMILY);
    request.setLinkedGroupVersion(token);
    return restTemplate.exchange(
        "/api/v0/applications/" + sourceId + "/link",
        HttpMethod.POST,
        new HttpEntity<>(request, headers(bearerToken)),
        Void.class);
  }

  private ResponseEntity<Void> makeApplicationLead(
      UUID applicationId, String versionToken, String bearerToken) {
    return linkedGroupMutation(applicationId, "make-lead", versionToken, bearerToken);
  }

  private ResponseEntity<Void> unlinkApplication(
      UUID applicationId, String versionToken, String bearerToken) {
    return linkedGroupMutation(applicationId, "unlink", versionToken, bearerToken);
  }

  private ResponseEntity<Void> linkedGroupMutation(
      UUID applicationId, String action, String versionToken, String bearerToken) {
    return restTemplate.exchange(
        "/api/v0/applications/" + applicationId + "/" + action,
        HttpMethod.POST,
        new HttpEntity<>(
            new LinkedGroupChangeRequest(versionToken)
                .eventHistory(
                    new EventHistoryRequest().eventDescription("Justification for linking")),
            headers(bearerToken)),
        Void.class);
  }

  private ResponseEntity<ApplicationResponse> getApplicationResponse(UUID applicationId) {
    return restTemplate.exchange(
        "/api/v0/applications/" + applicationId,
        HttpMethod.GET,
        new HttpEntity<>(headers()),
        ApplicationResponse.class);
  }

  private ResponseEntity<String> linkApplicationWithRawJson(UUID sourceId, String requestBody) {
    HttpHeaders rawJsonHeaders = headers();
    rawJsonHeaders.setContentType(MediaType.APPLICATION_JSON);
    return restTemplate.exchange(
        "/api/v0/applications/" + sourceId + "/link",
        HttpMethod.POST,
        new HttpEntity<>(requestBody, rawJsonHeaders),
        String.class);
  }

  private CompletableFuture<ResponseEntity<Void>> concurrentLink(
      ExecutorService executor, CyclicBarrier barrier, UUID sourceId, UUID targetId, String token) {
    return CompletableFuture.supplyAsync(
        () -> {
          try {
            barrier.await(10, TimeUnit.SECONDS);
            return linkApplication(sourceId, targetId, token);
          } catch (Exception exception) {
            throw new RuntimeException(exception);
          }
        },
        executor);
  }

  private Throwable rootCause(Throwable throwable) {
    Throwable cause = throwable;
    while (cause.getCause() != null) {
      cause = cause.getCause();
    }
    return cause;
  }

  private String uniqueClientLastName() {
    return "Link" + UUID.randomUUID().toString().replace("-", "");
  }

  private void createApplication(UUID applicationId, String clientLastName) {
    createApplication(applicationId, clientLastName, "1A001B");
  }

  private void createApplication(UUID applicationId, String clientLastName, String officeCode) {
    var request = createApplicationRequest(applicationId, clientLastName);
    var applicationContent = new HashMap<>(request.getApplicationContent());
    var originalProvider = (Map<?, ?>) applicationContent.get("provider");
    var provider = new HashMap<String, Object>();
    originalProvider.forEach((key, value) -> provider.put(key.toString(), value));
    provider.put("officeCode", officeCode);
    applicationContent.put("provider", provider);
    request.setApplicationContent(applicationContent);

    uk.gov.justice.laa.dstew.access.testutils.SubmittedApplicationFixture.create(
        restTemplate, "http://localhost:" + port, headers(), request);

    projectionAwaiter.awaitApplication(applicationId);
    awaitRoute(applicationId, ApplicationGroupRouteKind.STANDALONE);
  }

  private Map<UUID, ApplicationGroupRoute> awaitRoutes(UUID... applicationIds) {
    List<UUID> expectedApplicationIds = List.of(applicationIds);
    return await()
        .alias("application group routes for " + expectedApplicationIds)
        .atMost(15, TimeUnit.SECONDS)
        .pollInterval(100, TimeUnit.MILLISECONDS)
        .until(
            () -> routesByApplicationId(expectedApplicationIds),
            routes -> routes.keySet().containsAll(expectedApplicationIds));
  }

  private Map<UUID, ApplicationGroupRoute> routesByApplicationId(List<UUID> applicationIds) {
    return applicationGroupRouteRepository.findAllById(applicationIds).stream()
        .collect(Collectors.toMap(ApplicationGroupRoute::getApplicationId, Function.identity()));
  }

  private ApplicationGroupRoute awaitRoute(
      UUID applicationId, ApplicationGroupRouteKind routeKind) {
    return await()
        .alias("application group route " + routeKind + " for " + applicationId)
        .atMost(15, TimeUnit.SECONDS)
        .pollInterval(100, TimeUnit.MILLISECONDS)
        .until(
            () -> applicationGroupRouteRepository.findById(applicationId).orElse(null),
            route -> route != null && route.getRouteKind() == routeKind);
  }

  private void assertStandaloneRoute(UUID applicationId) {
    ApplicationGroupRoute route = awaitRoute(applicationId, ApplicationGroupRouteKind.STANDALONE);
    assertThat(route.getGroupId()).isNull();
  }

  private void assertRoutesInGroup(UUID groupId, UUID... applicationIds) {
    Map<UUID, ApplicationGroupRoute> routes = awaitRoutes(applicationIds);
    assertThat(routes.keySet()).containsAll(List.of(applicationIds));
    routes
        .values()
        .forEach(
            route -> {
              assertThat(route.getRouteKind()).isEqualTo(ApplicationGroupRouteKind.LINKED_GROUP);
              assertThat(route.getGroupId()).isEqualTo(groupId);
            });
  }

  private LinkedApplicationGroupReadModel awaitGroupProjection(
      UUID groupId, UUID leadApplicationId, UUID... memberApplicationIds) {
    List<UUID> expectedMemberIds = List.of(memberApplicationIds);
    return await()
        .alias("linked application group projection for " + groupId)
        .atMost(15, TimeUnit.SECONDS)
        .pollInterval(100, TimeUnit.MILLISECONDS)
        .until(
            () -> groupReadRepository.findById(groupId).orElse(null),
            group ->
                group != null
                    && leadApplicationId.equals(group.getLeadApplicationId())
                    && group.getMemberIds().size() == expectedMemberIds.size()
                    && new HashSet<>(group.getMemberIds()).equals(Set.copyOf(expectedMemberIds)));
  }

  private boolean summaryGroupReady(
      Map<UUID, ApplicationSummary> summaries,
      UUID leadApplicationId,
      List<UUID> expectedApplicationIds) {
    if (!summaries.keySet().containsAll(expectedApplicationIds)) {
      return false;
    }
    return expectedApplicationIds.stream()
        .allMatch(
            applicationId -> {
              ApplicationSummary summary = summaries.get(applicationId);
              if (!Objects.equals(summary.getIsLead(), applicationId.equals(leadApplicationId))) {
                return false;
              }
              List<LinkedApplicationSummaryResponse> linkedApplications =
                  summary.getLinkedApplications() == null
                      ? List.of()
                      : summary.getLinkedApplications();
              Set<UUID> expectedLinkedApplicationIds =
                  expectedApplicationIds.stream()
                      .filter(expectedApplicationId -> !expectedApplicationId.equals(applicationId))
                      .collect(Collectors.toSet());
              Set<UUID> actualLinkedApplicationIds =
                  linkedApplications.stream()
                      .map(LinkedApplicationSummaryResponse::getApplicationId)
                      .collect(Collectors.toSet());
              return linkedApplications.size() == expectedLinkedApplicationIds.size()
                  && actualLinkedApplicationIds.equals(expectedLinkedApplicationIds)
                  && linkedApplications.stream()
                      .allMatch(
                          linkedApplication ->
                              Objects.equals(
                                      linkedApplication.getIsLead(),
                                      Objects.equals(
                                          linkedApplication.getApplicationId(), leadApplicationId))
                                  && defaultClientFirstName()
                                      .equals(linkedApplication.getClientFirstName())
                                  && Objects.equals(
                                      linkedApplication.getClientLastName(),
                                      summary.getClientLastName()));
            });
  }

  private void assertApplicationSummaryGroup(
      Map<UUID, ApplicationSummary> summaries,
      UUID leadApplicationId,
      UUID... memberApplicationIds) {
    List<UUID> expectedApplicationIds =
        Stream.concat(Stream.of(leadApplicationId), Stream.of(memberApplicationIds)).toList();
    assertThat(summaries.keySet()).containsAll(expectedApplicationIds);
    expectedApplicationIds.forEach(
        applicationId -> {
          ApplicationSummary summary = summaries.get(applicationId);
          assertThat(summary.getIsLead()).isEqualTo(applicationId.equals(leadApplicationId));
          List<UUID> expectedLinkedApplicationIds =
              expectedApplicationIds.stream()
                  .filter(expectedApplicationId -> !expectedApplicationId.equals(applicationId))
                  .toList();
          assertThat(summary.getLinkedApplications())
              .extracting(LinkedApplicationSummaryResponse::getApplicationId)
              .containsExactlyInAnyOrderElementsOf(expectedLinkedApplicationIds);
          assertThat(summary.getLinkedApplications())
              .allSatisfy(
                  linkedApplication -> {
                    assertThat(linkedApplication.getIsLead())
                        .isEqualTo(
                            Objects.equals(
                                linkedApplication.getApplicationId(), leadApplicationId));
                    assertThat(linkedApplication.getStatus())
                        .isEqualTo(ApplicationStatus.APPLICATION_SUBMITTED);
                    assertThat(linkedApplication.getClientFirstName())
                        .isEqualTo(defaultClientFirstName());
                    assertThat(linkedApplication.getClientLastName())
                        .isEqualTo(summary.getClientLastName());
                  });
        });
  }

  private Map<UUID, ApplicationSummary> applicationSummaries(
      String clientLastName, List<UUID> expectedApplicationIds) {
    ResponseEntity<String> response =
        restTemplate.exchange(
            "http://localhost:"
                + port
                + "/api/v0/applications?clientLastName="
                + clientLastName
                + "&pageSize=100",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            String.class);
    if (response.getStatusCode() != HttpStatus.OK) {
      return Map.of();
    }
    ApplicationSummaryResponse body =
        objectMapper.readValue(response.getBody(), ApplicationSummaryResponse.class);
    if (body.getApplications() == null) {
      return Map.of();
    }
    return body.getApplications().stream()
        .filter(summary -> expectedApplicationIds.contains(summary.getApplicationId()))
        .collect(Collectors.toMap(ApplicationSummary::getApplicationId, Function.identity()));
  }

  private void assertGroupMembers(
      LinkedApplicationGroupReadModel group, UUID leadApplicationId, UUID... memberApplicationIds) {
    assertThat(group.getLeadApplicationId()).isEqualTo(leadApplicationId);
    assertThat(group.getMemberIds()).containsExactlyInAnyOrder(memberApplicationIds);
    assertThat(new HashSet<>(group.getMemberIds())).hasSameSizeAs(group.getMemberIds());
  }

  private Map<UUID, ApplicationSummary> awaitApplicationSummaryGroup(
      String clientLastName, UUID leadApplicationId, UUID... memberApplicationIds) {
    List<UUID> expectedApplicationIds =
        Stream.concat(Stream.of(leadApplicationId), Stream.of(memberApplicationIds)).toList();
    return await()
        .alias("application summaries to show linked group for " + expectedApplicationIds)
        .atMost(15, TimeUnit.SECONDS)
        .pollInterval(100, TimeUnit.MILLISECONDS)
        .until(
            () -> applicationSummaries(clientLastName, expectedApplicationIds),
            summaries -> summaryGroupReady(summaries, leadApplicationId, expectedApplicationIds));
  }

  private ApplicationCreateRequest createApplicationRequest(
      UUID applicationId, String clientLastName) {
    ApplicationCreateRequest request =
        validCreateApplicationRequest(applicationId, UUID.randomUUID());
    Map<String, Object> applicationContent = new HashMap<>(request.getApplicationContent());
    Map<?, ?> originalClient = (Map<?, ?>) applicationContent.get("client");
    Map<String, Object> client = new HashMap<>();
    originalClient.forEach((key, value) -> client.put(key.toString(), value));
    client.put("lastName", clientLastName);
    applicationContent.put("client", client);
    request.setApplicationContent(applicationContent);
    return request;
  }

  private HttpHeaders headers() {
    return headers(TestJwtDecoderConfig.BEARER_TOKEN);
  }

  private HttpHeaders headers(String bearerToken) {
    HttpHeaders headers = headers(1);
    headers.setBearerAuth(bearerToken);
    return headers;
  }

  private HttpHeaders headers(int schemaVersion) {
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Service-Name", "CIVIL_APPLY");
    headers.set("X-Schema-Version", String.valueOf(schemaVersion));
    return headers;
  }

  private List<ApplicationHistoryEventResult> groupHistory(UUID applicationId) {
    return queryGateway
        .query(
            new FindApplicationHistoryQuery(
                applicationId,
                Arrays.stream(DomainEventType.values())
                    .map(DomainEventType::getValue)
                    .filter(type -> type.startsWith("APPLICATION_GROUP_"))
                    .toList()),
            ApplicationHistoryResult.class)
        .join()
        .applicationHistoryEvents();
  }
}
