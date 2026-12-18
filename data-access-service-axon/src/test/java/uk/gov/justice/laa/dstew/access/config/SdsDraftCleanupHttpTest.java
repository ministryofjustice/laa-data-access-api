package uk.gov.justice.laa.dstew.access.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.mock;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.http.client.autoconfigure.HttpClientAutoConfiguration;
import org.springframework.boot.http.client.autoconfigure.imperative.ImperativeHttpClientAutoConfiguration;
import org.springframework.boot.restclient.autoconfigure.RestClientAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;
import uk.gov.justice.laa.dstew.access.service.sds.SdsDeleteResult;
import uk.gov.justice.laa.dstew.access.service.sds.SdsService;
import uk.gov.justice.laa.dstew.access.service.sds.SdsUploadResponseHandler;

class SdsDraftCleanupHttpTest {

  @Test
  void draftCleanupTimesOutWhenResponseStallsWithoutRetrying() throws Exception {
    UUID applicationId = UUID.randomUUID();
    String fileId = UUID.randomUUID() + ".PdF";
    var requests = new CopyOnWriteArrayList<String>();
    var releaseResponse = new CountDownLatch(1);
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/delete_files",
        exchange -> {
          try (exchange) {
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
            releaseResponse.await();
          } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
          }
        });
    server.start();
    try {
      sdsContext(server)
          .withPropertyValues("app.sds-api.draft-cleanup-timeout=200ms")
          .run(
              context -> {
                var sds = context.getBean(SdsService.class);
                assertTimeoutPreemptively(
                    Duration.ofMillis(1500),
                    () ->
                        assertThatThrownBy(() -> sds.deleteDraftEvidenceFile(applicationId, fileId))
                            .isInstanceOf(ResourceAccessException.class)
                            .hasRootCauseInstanceOf(SocketTimeoutException.class));
                assertThat(requests)
                    .containsExactly(
                        "DELETE /delete_files?file_keys=" + applicationId + "/" + fileId);
              });
    } finally {
      releaseResponse.countDown();
      server.stop(0);
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {429, 503})
  void draftCleanupDoesNotRetryTransientResponsesButLegacyDeletionStillDoes(int status)
      throws Exception {
    UUID applicationId = UUID.randomUUID();
    String fileId = UUID.randomUUID() + ".PdF";
    String key = applicationId + "/" + fileId;
    var requests = new CopyOnWriteArrayList<String>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/delete_files",
        exchange -> {
          try (exchange) {
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
            if (requests.size() == 1) {
              exchange.getResponseHeaders().set("Retry-After", "0");
              exchange.sendResponseHeaders(status, -1);
            } else {
              byte[] body = ("{\"" + key + "\":204}").getBytes(StandardCharsets.UTF_8);
              exchange.getResponseHeaders().set("Content-Type", "application/json");
              exchange.sendResponseHeaders(200, body.length);
              exchange.getResponseBody().write(body);
            }
          }
        });
    server.start();
    try {
      sdsContext(server)
          .run(
              context -> {
                var sds = context.getBean(SdsService.class);
                assertThatThrownBy(() -> sds.deleteDraftEvidenceFile(applicationId, fileId))
                    .isInstanceOfSatisfying(
                        RestClientResponseException.class,
                        exception ->
                            assertThat(exception.getStatusCode().value()).isEqualTo(status));
                String request = "DELETE /delete_files?file_keys=" + key;
                assertThat(List.copyOf(requests)).containsExactly(request);

                requests.clear();
                assertThat(sds.deleteFiles(applicationId, List.of(fileId)).results())
                    .containsExactly(new SdsDeleteResult.DocumentDeletion(fileId, 204));
                assertThat(List.copyOf(requests)).containsExactly(request, request);
              });
    } finally {
      server.stop(0);
    }
  }

  private ApplicationContextRunner sdsContext(HttpServer server) {
    return new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                HttpClientAutoConfiguration.class,
                ImperativeHttpClientAutoConfiguration.class,
                RestClientAutoConfiguration.class))
        .withUserConfiguration(SdsRestClientConfig.class, SdsService.class)
        .withBean(
            "sdsOauth2AuthorizedClientManager",
            OAuth2AuthorizedClientManager.class,
            () -> mock(OAuth2AuthorizedClientManager.class))
        .withBean(SdsUploadResponseHandler.class, () -> mock(SdsUploadResponseHandler.class))
        .withBean(ObjectMapper.class, ObjectMapper::new)
        .withPropertyValues(
            "app.sds-api.url=http://127.0.0.1:" + server.getAddress().getPort(),
            "app.sds-api.client-registration-id=sds",
            "app.sds-api.bucket-name=test");
  }
}
