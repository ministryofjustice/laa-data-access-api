package uk.gov.justice.laa.dstew.access;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Shares one PostgreSQL container per test JVM and gives each test class its own database.
 *
 * <p>The schema is migrated once into a template database; each registration clones it with {@code
 * CREATE DATABASE ... TEMPLATE}. Classes stay isolated without clearing data between them, which
 * the append-only tables would reject, and without paying for a container start and a full
 * migration per class.
 */
public final class TemplatePostgres {

  private static final String TEMPLATE_DATABASE = "axon_template";

  // Must match ApplicationFlywayConfig defaults so the application's Flyway finds every
  // migration already applied in the cloned database.
  private static final String SCHEMA = "axon";
  private static final String FLYWAY_TABLE = "flyway_schema_history";

  private static final AtomicInteger DATABASE_SEQUENCE = new AtomicInteger();

  private static PostgreSQLContainer container;

  private TemplatePostgres() {}

  /** Creates a database from the migrated template and points the Spring datasource at it. */
  public static void registerNewDatabase(DynamicPropertyRegistry registry) {
    PostgreSQLContainer postgres = startedContainer();
    String database = "it_" + DATABASE_SEQUENCE.incrementAndGet();
    execute(postgres, "CREATE DATABASE " + database + " TEMPLATE " + TEMPLATE_DATABASE);
    String jdbcUrl = jdbcUrl(postgres, database);
    registry.add("spring.datasource.url", () -> jdbcUrl);
    registry.add("spring.datasource.username", postgres::getUsername);
    registry.add("spring.datasource.password", postgres::getPassword);
  }

  private static synchronized PostgreSQLContainer startedContainer() {
    if (container == null) {
      PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");
      postgres.start();
      createTemplate(postgres);
      container = postgres;
    }
    return container;
  }

  private static void createTemplate(PostgreSQLContainer postgres) {
    execute(postgres, "CREATE DATABASE " + TEMPLATE_DATABASE);
    Flyway.configure()
        .dataSource(
            jdbcUrl(postgres, TEMPLATE_DATABASE), postgres.getUsername(), postgres.getPassword())
        .createSchemas(true)
        .defaultSchema(SCHEMA)
        .schemas(SCHEMA)
        .table(FLYWAY_TABLE)
        .locations("classpath:db/migration")
        .load()
        .migrate();
    // Cloning fails while any session is connected to the template, so block new connections
    // and end any that Flyway left open.
    execute(
        postgres,
        "ALTER DATABASE " + TEMPLATE_DATABASE + " WITH IS_TEMPLATE true ALLOW_CONNECTIONS false");
    execute(
        postgres,
        "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '"
            + TEMPLATE_DATABASE
            + "'");
  }

  private static String jdbcUrl(PostgreSQLContainer postgres, String database) {
    return "jdbc:postgresql://"
        + postgres.getHost()
        + ":"
        + postgres.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)
        + "/"
        + database;
  }

  /** Runs a statement against the container's default (maintenance) database. */
  private static void execute(PostgreSQLContainer postgres, String sql) {
    try (Connection connection =
            DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Statement statement = connection.createStatement()) {
      statement.execute(sql);
    } catch (SQLException e) {
      throw new IllegalStateException("Failed to execute test database setup: " + sql, e);
    }
  }
}
