package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.dsproxy.listener.QueryExecutionListener;
import net.ttddyy.dsproxy.proxy.ParameterSetOperation;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import uk.gov.justice.laa.dstew.access.query.application.listindex.ApplicationListIndexReadModel;
import uk.gov.justice.laa.dstew.access.query.readmodel.ApplicationListReadQuery;

/** Opt-in JDBC-level observation, independent of the list query's persistence implementation. */
final class ApplicationListCapture implements QueryExecutionListener {
  private static final ApplicationListCapture INSTANCE = new ApplicationListCapture();

  private record CapturedExecution(
      List<QueryInfo> queries,
      PgWireObservation.Counts before,
      PgWireObservation.Counts after,
      boolean batch) {}

  private final ThreadLocal<List<CapturedExecution>> recording = new ThreadLocal<>();
  private final ThreadLocal<Deque<PgWireObservation.Counts>> starts =
      ThreadLocal.withInitial(ArrayDeque::new);
  private DataSource dataSource;
  private String criteriaEvidence;

  static ApplicationListCapture instance() {
    return INSTANCE;
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Configuration {
    @Bean
    static BeanPostProcessor captureDataSource() {
      return new BeanPostProcessor() {
        @Override
        public Object postProcessAfterInitialization(Object bean, String name)
            throws BeansException {
          if (bean instanceof HikariDataSource source) {
            source.addDataSourceProperty("socketFactory", PgWireObservation.class.getName());
            source.addDataSourceProperty("sslmode", "disable");
            source.addDataSourceProperty("gssEncMode", "disable");
            INSTANCE.dataSource = source;
            return ProxyDataSourceBuilder.create(source).listener(INSTANCE).build();
          }
          return bean;
        }
      };
    }
  }

  @Override
  public void beforeQuery(ExecutionInfo info, List<QueryInfo> queries) {
    if (recording.get() != null) {
      starts.get().push(PgWireObservation.snapshot());
    }
  }

  @Override
  public void afterQuery(ExecutionInfo info, List<QueryInfo> queries) {
    if (recording.get() != null) {
      recording
          .get()
          .add(
              new CapturedExecution(
                  List.copyOf(queries),
                  starts.get().pop(),
                  PgWireObservation.snapshot(),
                  info.isBatch()));
    }
  }

  void verifyCriteriaReplay(NamedParameterJdbcTemplate jdbc, EntityManager entityManager)
      throws Exception {
    UUID id = ApplicationListBaseline.id(301);
    jdbc.update(
        """
        INSERT INTO axon.application_list_index
          (application_id, status, auto_granted, modified_at, office_code, client_date_of_birth)
        VALUES (:id, 'SUBMITTED', 'MANUAL', '2026-01-01Z', 'A', DATE '1990-05-17')
        """,
        Map.of("id", id));
    var cb = entityManager.getCriteriaBuilder();
    var criteria = cb.createQuery(UUID.class);
    var root = criteria.from(ApplicationListIndexReadModel.class);
    criteria
        .select(root.get("applicationId"))
        .where(
            cb.equal(root.get("applicationId"), cb.parameter(UUID.class, "id")),
            cb.equal(root.get("officeCode"), cb.parameter(String.class, "office")),
            cb.equal(root.get("clientDateOfBirth"), cb.parameter(LocalDate.class, "dob")));
    var statements = new ArrayList<CapturedExecution>();
    recording.set(statements);
    PgWireObservation.start();
    try {
      assertThat(
              entityManager
                  .createQuery(criteria)
                  .setParameter("id", id)
                  .setParameter("office", "A")
                  .setParameter("dob", LocalDate.of(1990, 5, 17))
                  .getResultList())
          .containsExactly(id);
    } finally {
      recording.remove();
      starts.remove();
      PgWireObservation.finish();
    }
    assertThat(statements).as("Hibernate Criteria statement count").hasSize(1);
    assertThat(statements.getFirst().queries()).hasSize(1);
    var query = statements.getFirst().queries().getFirst();
    assertThat(query.getParametersList()).hasSize(1);
    var params = query.getParametersList().getFirst();
    assertThat(params).hasSize(3);
    assertThat(params.stream().map(p -> p.getArgs()[1].toString()).toList())
        .containsExactlyInAnyOrder(id.toString(), "A", "1990-05-17");
    assertThat(params.stream().map(p -> p.getMethod().getName()).toList())
        .containsExactly("setObject", "setString", "setDate");
    assertThat(params.stream().map(p -> p.getArgs()[1].getClass().getName()).toList())
        .containsExactly("java.util.UUID", "java.lang.String", "java.sql.Date");
    StringBuilder evidence =
        new StringBuilder("\nHIBERNATE CRITERIA REPLAY\nresult: ").append(id).append('\n');
    try (Connection connection = dataSource.getConnection()) {
      String plan = appendPlan(evidence, connection, query);
      assertThat(plan).containsPattern("\"Actual Rows\"\\s*:\\s*1\\b");
    }
    criteriaEvidence = evidence.toString();
  }

  private static String appendPlan(StringBuilder output, Connection connection, QueryInfo query)
      throws Exception {
    output.append("\nSQL: ").append(query.getQuery()).append('\n');
    try (PreparedStatement explain =
        connection.prepareStatement(
            "EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) " + query.getQuery())) {
      if (!query.getParametersList().isEmpty()) {
        for (ParameterSetOperation parameter : query.getParametersList().getFirst()) {
          output.append("bind: ").append(parameter.getMethod().getName()).append(" args=");
          for (Object arg : parameter.getArgs()) {
            output
                .append(arg)
                .append('[')
                .append(arg == null ? "null" : arg.getClass().getName())
                .append("] ");
          }
          output.append('\n');
          parameter.getMethod().invoke(explain, parameter.getArgs());
        }
      }
      try (var result = explain.executeQuery()) {
        result.next();
        String plan = result.getString(1);
        output.append("plan: ").append(plan).append('\n');
        return plan;
      }
    }
  }

  private static void appendObserved(
      StringBuilder output,
      Connection connection,
      List<CapturedExecution> statements,
      PgWireObservation.Counts wire)
      throws Exception {
    output.append("JDBC statement executions=").append(statements.size()).append('\n');
    output
        .append("PostgreSQL protocol: sent=")
        .append(wire.sent())
        .append(" ready=")
        .append(wire.ready())
        .append(" flush=")
        .append(wire.flushes())
        .append(" max-in-flight=")
        .append(wire.maxInFlight())
        .append('\n');
    if (wire.sent() == wire.ready() && wire.flushes() == 0 && wire.maxInFlight() <= 1) {
      output.append("serialized request/response exchanges=").append(wire.ready()).append('\n');
    } else {
      output.append("serialized request/response exchanges=not inferable\n");
    }
    for (var execution : statements) {
      output
          .append("execution batch=")
          .append(execution.batch())
          .append(" sent=")
          .append(execution.after().sent() - execution.before().sent())
          .append(" ready=")
          .append(execution.after().ready() - execution.before().ready())
          .append(" flush=")
          .append(execution.after().flushes() - execution.before().flushes())
          .append('\n');
      for (var query : execution.queries()) {
        appendPlan(output, connection, query);
      }
    }
  }

  void writeBaseline(ApplicationListReadQuery listQuery) throws Exception {
    StringBuilder output = new StringBuilder();
    try (Connection connection = dataSource.getConnection()) {
      try (var statement = connection.createStatement();
          var settings =
              statement.executeQuery(
                  "SELECT version(), current_setting('TimeZone'), datcollate,"
                      + " current_setting('work_mem'), current_setting('random_page_cost')"
                      + " FROM pg_database WHERE datname = current_database()")) {
        settings.next();
        output.append("PostgreSQL: ").append(settings.getString(1)).append('\n');
        output.append("TimeZone: ").append(settings.getString(2)).append('\n');
        output.append("lc_collate: ").append(settings.getString(3)).append('\n');
        output.append("work_mem: ").append(settings.getString(4)).append('\n');
        output.append("random_page_cost: ").append(settings.getString(5)).append('\n');
      }

      for (int fixture = 0; fixture < 2; fixture++) {
        if (fixture == 1) {
          ApplicationListBaseline.seedPlanRows(
              new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(dataSource));
          try (var analyze = connection.createStatement()) {
            analyze.execute("ANALYZE data_access_read_model.application");
          }
          output
              .append("\nPlan fixture: 50000 rows, 45000 submitted, 5000 drafts; ")
              .append("office A 20000 submitted, B 25000 submitted; 500 rare names.\n");
        }
        var cases =
            fixture == 0 ? ApplicationListBaseline.cases() : ApplicationListBaseline.planCases();
        for (var testCase : cases) {
          var statements = new ArrayList<CapturedExecution>();
          recording.set(statements);
          PgWireObservation.start();
          ApplicationListReadQuery.Page page;
          PgWireObservation.Counts wire;
          try {
            page = listQuery.find(testCase.query());
          } finally {
            recording.remove();
            starts.remove();
            wire = PgWireObservation.finish();
          }
          testCase.assertResult(page);
          output.append("\nCASE ").append(testCase.name()).append('\n');
          output.append("total=").append(page.total()).append(" rows:\n");
          for (var row : page.applications()) {
            output
                .append("  ")
                .append(row.getApplicationId())
                .append(" status=")
                .append(row.getStatus())
                .append(" office=")
                .append(row.getOfficeCode())
                .append(" caseworker=")
                .append(row.getCaseworkerId())
                .append(" versions=")
                .append(row.getAssignmentVersion())
                .append('/')
                .append(row.getApplicationVersion())
                .append('/')
                .append(row.getApplicationDataVersion())
                .append('/')
                .append(row.getSchemaVersion())
                .append(" created=")
                .append(row.getCreatedAt())
                .append(" submitted=")
                .append(row.getSubmittedAt())
                .append(" modified=")
                .append(row.getModifiedAt())
                .append(" group=")
                .append(row.getLinkedGroupId())
                .append(" lead=")
                .append(row.getLeadApplicationId())
                .append('\n');
            output.append("  model=").append(row).append('\n');
          }
          page.groupsById().entrySet().stream()
              .sorted(Map.Entry.comparingByKey())
              .forEach(
                  entry ->
                      output
                          .append("group ")
                          .append(entry.getKey())
                          .append(' ')
                          .append(entry.getValue())
                          .append('\n'));
          page.memberDetails().entrySet().stream()
              .sorted(Map.Entry.comparingByKey())
              .forEach(
                  entry ->
                      output
                          .append("member ")
                          .append(entry.getKey())
                          .append(' ')
                          .append(entry.getValue())
                          .append('\n'));
          appendObserved(output, connection, statements, wire);
        }
        if (fixture == 0) {
          for (var testCase : ApplicationListBaseline.failureCases()) {
            var statements = new ArrayList<CapturedExecution>();
            recording.set(statements);
            PgWireObservation.start();
            Throwable failure;
            PgWireObservation.Counts wire;
            try {
              failure = catchThrowable(() -> listQuery.find(testCase.query()));
            } finally {
              recording.remove();
              starts.remove();
              wire = PgWireObservation.finish();
            }
            testCase.assertResult(failure);
            output
                .append("\nCASE ")
                .append(testCase.name())
                .append('\n')
                .append("failure=")
                .append(failure.getClass().getName())
                .append(": ")
                .append(failure.getMessage())
                .append('\n');
            appendObserved(output, connection, statements, wire);
          }
        }
      }

      output.append(criteriaEvidence);
    }
    Path destination =
        Path.of("build", "reports", "application-list-baseline", "capture-review.txt");
    Files.createDirectories(destination.getParent());
    Files.writeString(destination, output.toString());
  }
}
