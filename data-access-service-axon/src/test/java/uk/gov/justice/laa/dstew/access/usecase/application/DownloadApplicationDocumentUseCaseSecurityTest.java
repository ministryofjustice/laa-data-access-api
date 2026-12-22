package uk.gov.justice.laa.dstew.access.usecase.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import uk.gov.justice.laa.dstew.access.command.application.draft.DraftDocumentResult;
import uk.gov.justice.laa.dstew.access.command.application.draft.FindDraftDocumentQuery;
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadAccessPolicyProvider;
import uk.gov.justice.laa.dstew.access.query.application.FindApplicationDocumentQuery;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCallerFactory;
import uk.gov.justice.laa.dstew.access.service.sds.SdsService;
import uk.gov.justice.laa.dstew.access.utils.BaseSecuredUseCaseTest;
import uk.gov.justice.laa.dstew.access.utils.TestSecurityConfig;

@SpringBootTest(
    classes = {
      DownloadApplicationDocumentUseCase.class,
      ApplicationReadAccessPolicyProvider.class,
      AuthenticatedCallerFactory.class,
      TestSecurityConfig.class
    })
@ImportAutoConfiguration(
    exclude = {DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class})
class DownloadApplicationDocumentUseCaseSecurityTest extends BaseSecuredUseCaseTest {

  @Autowired private DownloadApplicationDocumentUseCase useCase;

  @MockitoBean private QueryGateway queryGateway;
  @MockitoBean private SdsService sdsService;

  @Test
  void givenNoRole_whenDownloaded_thenDeniesAccessWithoutReadingDocument() {
    setSecurityContext(NO_ROLE);
    when(queryGateway.query(any(FindDraftDocumentQuery.class), eq(DraftDocumentResult.class)))
        .thenReturn(CompletableFuture.completedFuture(new DraftDocumentResult(false, null)));

    assertThatExceptionOfType(AccessDeniedException.class)
        .isThrownBy(() -> useCase.downloadDocument(UUID.randomUUID(), UUID.randomUUID()))
        .withMessageContaining("Access Denied");

    verifyNoInteractions(sdsService);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" ", " \u001b ", "2B002C"})
  void draftWithoutAnEntitledOfficeCannotBeDownloaded(String officeCode) {
    UUID applicationId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    Jwt jwt =
        Jwt.withTokenValue("delegated")
            .header("alg", "none")
            .subject("delegated-user")
            .claim("scp", "access_as_provider")
            .claim("LAA_ACCOUNTS", List.of("1A001B", " "))
            .build();
    SecurityContextHolder.getContext()
        .setAuthentication(
            new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority(CASEWORKER_ROLE))));
    when(queryGateway.query(
            new FindDraftDocumentQuery(applicationId, documentId), DraftDocumentResult.class))
        .thenReturn(
            CompletableFuture.completedFuture(
                new DraftDocumentResult(true, evidenceDocument(documentId), officeCode)));

    assertThatExceptionOfType(ResourceNotFoundException.class)
        .isThrownBy(() -> useCase.downloadDocument(applicationId, documentId));
    verify(queryGateway, never())
        .query(any(FindApplicationDocumentQuery.class), eq(EvidenceDocument.class));
    verifyNoInteractions(sdsService);
  }

  @ParameterizedTest
  @ValueSource(strings = {"access_as_provider", "access_as_user"})
  void draftScopeDoesNotReplaceSubmittedApplicationAuthorization(String scope) {
    UUID applicationId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    Jwt jwt =
        Jwt.withTokenValue("delegated")
            .header("alg", "none")
            .subject("delegated-user")
            .claim("scp", scope)
            .claim("LAA_ACCOUNTS", List.of("another-office"))
            .build();
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    var document = evidenceDocument(documentId);
    var resource = new ByteArrayResource(new byte[] {1, 2, 3});
    when(queryGateway.query(any(FindDraftDocumentQuery.class), eq(DraftDocumentResult.class)))
        .thenReturn(
            CompletableFuture.completedFuture(
                new DraftDocumentResult(true, document, "another-office")),
            CompletableFuture.completedFuture(new DraftDocumentResult(false, null)));
    if ("access_as_provider".equals(scope)) {
      when(sdsService.getEvidenceFile(applicationId, documentId, documentId + ".PDF"))
          .thenReturn(resource);
      assertThat(useCase.downloadDocument(applicationId, documentId).resource()).isSameAs(resource);
    } else {
      assertThatExceptionOfType(ResourceNotFoundException.class)
          .isThrownBy(() -> useCase.downloadDocument(applicationId, documentId));
      verifyNoInteractions(sdsService);
    }
    assertThatExceptionOfType(AccessDeniedException.class)
        .isThrownBy(() -> useCase.downloadDocument(applicationId, documentId));
  }

  private EvidenceDocument evidenceDocument(UUID documentId) {
    return new EvidenceDocument(
        documentId,
        "GATEWAY_EVIDENCE",
        "evidence.PDF",
        null,
        "application/pdf",
        12L,
        Instant.now(),
        "CIVIL_APPLY",
        "checksum",
        ".PDF");
  }
}
