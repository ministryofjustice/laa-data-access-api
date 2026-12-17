package uk.gov.justice.laa.dstew.access.command.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.UUID;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.command.application.decision.MakeApplicationDecisionUseCase;
import uk.gov.justice.laa.dstew.access.command.application.document.UploadDocumentUseCase;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftExistsQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftUploadAccess;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftUploadAccessQuery;
import uk.gov.justice.laa.dstew.access.command.application.note.CreateNoteUseCase;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.decision.MakePriorAuthorityDecisionUseCase;
import uk.gov.justice.laa.dstew.access.command.application.update.UpdateApplicationUseCase;
import uk.gov.justice.laa.dstew.access.observability.ErrorReporter;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.security.OfficeCodeWriteAccessPolicy;
import uk.gov.justice.laa.dstew.access.query.ProjectionReadinessGateway;
import uk.gov.justice.laa.dstew.access.service.sds.SdsService;
import uk.gov.justice.laa.dstew.access.service.sds.SdsUploadResult;
import uk.gov.justice.laa.dstew.access.utils.BaseSecuredUseCaseTest;
import uk.gov.justice.laa.dstew.access.utils.TestSecurityConfig;

@SpringBootTest(
    classes = {
      CreateApplicationUseCase.class,
      UpdateApplicationUseCase.class,
      MakeApplicationDecisionUseCase.class,
      CreateNoteUseCase.class,
      MakePriorAuthorityDecisionUseCase.class,
      UploadDocumentUseCase.class,
      TestSecurityConfig.class
    })
@ImportAutoConfiguration(
    exclude = {DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class})
class ApplicationCommandUseCasesSecurityTest extends BaseSecuredUseCaseTest {

  @Autowired private CreateApplicationUseCase createApplicationUseCase;
  @Autowired private UpdateApplicationUseCase updateApplicationUseCase;
  @Autowired private MakeApplicationDecisionUseCase makeApplicationDecisionUseCase;
  @Autowired private CreateNoteUseCase createNoteUseCase;
  @Autowired private MakePriorAuthorityDecisionUseCase makePriorAuthorityDecisionUseCase;
  @Autowired private UploadDocumentUseCase uploadDocumentUseCase;

  @MockitoBean private RetryingCommandDispatcher dispatcher;
  @MockitoBean private ProjectionReadinessGateway projectionGateway;
  @MockitoBean private SdsService sdsService;
  @MockitoBean private QueryGateway queryGateway;
  @MockitoBean private ErrorReporter errorReporter;
  @MockitoBean private OfficeCodeWriteAccessPolicy accessPolicy;

  @Test
  void givenNoRole_whenExecuteSecuredCommandUseCases_thenThrowsAuthorizationDeniedException() {
    setSecurityContext(NO_ROLE);

    assertDenied(() -> createApplicationUseCase.execute(null));
    assertDenied(() -> updateApplicationUseCase.execute(null));
    assertDenied(() -> makeApplicationDecisionUseCase.execute(null));
    assertDenied(() -> createNoteUseCase.execute(null));
    assertDenied(() -> makePriorAuthorityDecisionUseCase.execute(null));
    assertDenied(() -> uploadDocumentUseCase.execute(null, null));
    assertDenied(() -> uploadDocumentUseCase.execute(null, null, null, null, null));

    verifyNoInteractions(dispatcher, projectionGateway, sdsService, queryGateway);
  }

  @Test
  void
      givenBlankAuthenticatedName_whenExecuteSecuredCommandUseCases_thenThrowsAuthorizationDeniedException() {
    setSecurityContextWithName(" ", CASEWORKER_ROLE);

    assertDenied(() -> createApplicationUseCase.execute(null));
    assertDenied(() -> updateApplicationUseCase.execute(null));
    assertDenied(() -> makeApplicationDecisionUseCase.execute(null));
    assertDenied(() -> createNoteUseCase.execute(null));
    assertDenied(() -> makePriorAuthorityDecisionUseCase.execute(null));
    assertDenied(() -> uploadDocumentUseCase.execute(null, null));
    assertDenied(() -> uploadDocumentUseCase.execute(null, null, null, null, null));

    verifyNoInteractions(dispatcher, projectionGateway, sdsService, queryGateway);
  }

  @ParameterizedTest
  @ValueSource(strings = {"access_as_provider", "access_as_user"})
  void givenDelegatedScopeWithoutCaseworkerRole_whenUploadingDraft_thenDenied(String scope) {
    Jwt jwt =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .claim("sub", "user")
            .claim("scp", scope)
            .build();
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));

    assertDenied(() -> uploadDocumentUseCase.execute(null, null));
    assertDenied(() -> uploadDocumentUseCase.execute(null, null, null, null, null));

    verifyNoInteractions(dispatcher, projectionGateway, sdsService, queryGateway);
  }

  @Test
  void givenCaseworkerRole_whenUploadingDraft_thenAllowed() {
    setSecurityContext(CASEWORKER_ROLE);
    UUID id = UUID.randomUUID();
    var file = new MockMultipartFile("file", "evidence.pdf", "application/pdf", new byte[12]);
    var uploadResult = new SdsUploadResult(null, null, "checksum");
    when(queryGateway.query(new ApplicationDraftExistsQuery(id), Boolean.class))
        .thenReturn(CompletableFuture.completedFuture(true));
    when(
            queryGateway.query(
                new ApplicationDraftUploadAccessQuery(id), ApplicationDraftUploadAccess.class))
        .thenReturn(
            CompletableFuture.completedFuture(new ApplicationDraftUploadAccess(true, "1A001B")));
    when(sdsService.saveFile(id, file)).thenReturn(uploadResult);
    when(sdsService.saveEvidenceFile(eq(id), any(), eq(file))).thenReturn(uploadResult);

    assertThat(uploadDocumentUseCase.execute(id, file)).isEqualTo(uploadResult);
    assertThat(
            uploadDocumentUseCase.execute(
                    id,
                    file,
                    "GATEWAY_EVIDENCE",
                    "CIVIL_APPLY",
                    new AuthenticatedCaller(
                        Optional.empty(),
                        Set.of("access_as_provider"),
                        Set.of("1A001B"),
                        Set.of()))
                .documentId())
        .isNotNull();
  }

  private void assertDenied(ThrowingInvocation invocation) {
    assertThatExceptionOfType(AuthorizationDeniedException.class)
        .isThrownBy(invocation::invoke)
        .withMessageContaining("Access Denied");
  }

  @FunctionalInterface
  private interface ThrowingInvocation {
    void invoke();
  }
}
