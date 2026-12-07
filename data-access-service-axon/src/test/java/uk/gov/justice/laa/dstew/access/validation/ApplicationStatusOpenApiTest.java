package uk.gov.justice.laa.dstew.access.validation;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.OpenApi30;
import com.networknt.schema.resource.SchemaLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

class ApplicationStatusOpenApiTest {

  @TestFactory
  Stream<DynamicTest> requestSchemasAcceptOmittedAndValidStatusesButRejectInvalidValues() {
    var registry =
        SchemaRegistry.withDefaultDialect(
            OpenApi30.getInstance(),
            builder -> builder.schemaLoader(SchemaLoader.getRemoteFetcher()));
    var source =
        Path.of("../data-access-api/open-api-applications/components.yml")
            .toAbsolutePath()
            .normalize()
            .toUri();
    var bundle = getClass().getResource("/openapi/openapi.yaml");
    assertThat(bundle).isNotNull();

    return Stream.of(source.toString(), bundle.toString())
        .flatMap(
            document ->
                Stream.of(
                        "ApplicationCreateRequest",
                        "ApplicationUpdateRequest",
                        "CreateApplicationDraftRequest")
                    .map(
                        name ->
                            DynamicTest.dynamicTest(
                                document + " " + name,
                                () -> validateRequest(registry, document, name))));
  }

  private void validateRequest(SchemaRegistry registry, String document, String name) {
    Schema schema =
        registry.getSchema(SchemaLocation.of(document + "#/components/schemas/" + name));
    String propertiesSchema =
        name.equals("CreateApplicationDraftRequest") ? "SaveApplicationDraftRequest" : name;
    var properties =
        registry
            .getSchema(SchemaLocation.of(document + "#/components/schemas/" + propertiesSchema))
            .getSchemaNode();
    var statusSchema = properties.path("properties").path("status");
    assertThat(statusSchema.path("deprecated").asBoolean()).isTrue();
    String base =
        "\"id\":\"edc11fae-35a1-4ae3-959e-39bdc2f78ec0\","
            + "\"laaReference\":\"LAA123\",\"applicationContent\":{\"name\":\"test\"}";
    for (String status :
        List.of(
            "",
            ",\"status\":\"APPLICATION_IN_PROGRESS\"",
            ",\"status\":\"APPLICATION_SUBMITTED\"",
            ",\"status\":\"APPLICATION_GRANTED\"",
            ",\"status\":\"APPLICATION_REFUSED\"")) {
      assertThat(schema.validate("{" + base + status + "}", InputFormat.JSON))
          .as("%s %s %s", document, name, status)
          .isEmpty();
    }
    assertThat(schema.validate("{" + base + ",\"status\":\"INVALID\"}", InputFormat.JSON))
        .as("%s %s invalid status", document, name)
        .isNotEmpty();
    assertThat(schema.validate("{" + base + ",\"status\":42}", InputFormat.JSON))
        .as("%s %s non-string status", document, name)
        .isNotEmpty();
    assertThat(schema.validate("{}", InputFormat.JSON))
        .as("%s %s missing required content", document, name)
        .isNotEmpty();
  }
}
