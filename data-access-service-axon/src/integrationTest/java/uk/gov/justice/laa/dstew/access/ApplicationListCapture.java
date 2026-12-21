package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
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
import uk.gov.justice.laa.dstew.access.query.readmodel.ApplicationListReadQuery;

/** Opt-in JDBC-level observation, independent of the list query's persistence implementation. */
final class ApplicationListCapture implements QueryExecutionListener {
  private static final ApplicationListCapture INSTANCE = new ApplicationListCapture();
  private final ThreadLocal<List<QueryInfo>> recording = new ThreadLocal<>();
  private DataSource dataSource;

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
            INSTANCE.dataSource = source;
            return ProxyDataSourceBuilder.create(source).listener(INSTANCE).build();
          }
          return bean;
        }
      };
    }
  }

  @Override
  public void beforeQuery(ExecutionInfo info, List<QueryInfo> queries) {}

  @Override
  public void afterQuery(ExecutionInfo info, List<QueryInfo> queries) {
    if (recording.get() != null) {
      recording.get().addAll(queries);
    }
  }

  void writeBaseline(ApplicationListReadQuery listQuery, EntityManager entityManager)
      throws Exception {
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
          var statements = new ArrayList<QueryInfo>();
          recording.set(statements);
          ApplicationListReadQuery.Page page;
          try {
            page = listQuery.find(testCase.query());
          } finally {
            recording.remove();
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
          }
          page.groupsById()
              .forEach(
                  (id, group) ->
                      output
                          .append("group ")
                          .append(id)
                          .append(" members=")
                          .append(group.getMemberIds())
                          .append('\n'));
          page.memberDetails()
              .forEach(
                  (id, details) ->
                      output.append("member ").append(id).append(' ').append(details).append('\n'));
          output.append("round trips=").append(statements.size()).append('\n');
          for (var query : statements) {
            output.append("\nSQL: ").append(query.getQuery()).append('\n');
            try (PreparedStatement explain =
                connection.prepareStatement(
                    "EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) " + query.getQuery())) {
              if (!query.getParametersList().isEmpty()) {
                for (ParameterSetOperation parameter : query.getParametersList().getFirst()) {
                  output
                      .append("bind: ")
                      .append(parameter.getMethod().getName())
                      .append(' ')
                      .append(java.util.Arrays.toString(parameter.getArgs()))
                      .append('\n');
                  parameter.getMethod().invoke(explain, parameter.getArgs());
                }
              }
              try (var result = explain.executeQuery()) {
                result.next();
                output.append("plan: ").append(result.getString(1)).append('\n');
              }
            }
          }
        }
      }

      var hibernate = new ArrayList<QueryInfo>();
      recording.set(hibernate);
      try {
        entityManager
            .createNativeQuery(
                "SELECT application_id FROM data_access_read_model.application WHERE application_id = :id")
            .setParameter("id", ApplicationListBaseline.LEAD)
            .getResultList();
      } finally {
        recording.remove();
      }
      assertThat(hibernate.stream().map(QueryInfo::getQuery).toList())
          .as("Hibernate uses the observed datasource")
          .anyMatch(sql -> sql.contains("SELECT application_id"));
      output
          .append("\nHibernate capture demonstrated: ")
          .append(hibernate.stream().map(QueryInfo::getQuery).toList())
          .append('\n');
    }
    Path destination = Path.of("build", "reports", "application-list-baseline", "capture.txt");
    Files.createDirectories(destination.getParent());
    Files.writeString(destination, output.toString());
  }
}
