package uk.gov.justice.laa.dstew.access;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import uk.gov.justice.laa.dstew.access.testsupport.TestJwtDecoderConfig;

/**
 * Boots the full service on a random port against its own database cloned from a migrated template
 * (see {@link TemplatePostgres}).
 */
@SpringBootTest(
    classes = DataAccessServiceAxonApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"feature.enable-dev-token=true"})
@AutoConfigureMockMvc
@AutoConfigureTestRestTemplate
@Import(TestJwtDecoderConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public abstract class BaseIntegrationTest {

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    TemplatePostgres.registerNewDatabase(registry);
  }

  @LocalServerPort protected int port;

  @Autowired protected TestRestTemplate restTemplate;

  @Autowired protected MockMvc mockMvc;

  @Autowired protected JdbcTemplate jdbcTemplate;

  /** Creates an absolute URL for an endpoint path. */
  protected String url(String path) {
    return "http://localhost:" + port + path;
  }

  /** Creates headers authenticated as the default test caseworker. */
  protected HttpHeaders headers() {
    return headersFor(TestJwtDecoderConfig.CASEWORKER_ID);
  }

  /** Creates headers authenticated as the supplied test caseworker. */
  protected HttpHeaders headersFor(UUID caseworkerId) {
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Service-Name", "CIVIL_APPLY");
    headers.set("X-Schema-Version", "1");
    headers.setContentType(MediaType.APPLICATION_JSON);
    headers.setBearerAuth(
        caseworkerId.equals(TestJwtDecoderConfig.OTHER_CASEWORKER_ID)
            ? TestJwtDecoderConfig.OTHER_BEARER_TOKEN
            : TestJwtDecoderConfig.BEARER_TOKEN);
    return headers;
  }
}
