package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import uk.gov.justice.laa.dstew.access.command.application.AutoGrantedState;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadModel;
import uk.gov.justice.laa.dstew.access.query.application.FindAllApplicationsQuery;
import uk.gov.justice.laa.dstew.access.query.application.LinkedApplicationMemberDetails;
import uk.gov.justice.laa.dstew.access.query.readmodel.ApplicationListReadQuery;
import uk.gov.justice.laa.dstew.access.query.utils.security.OfficeCodeReadAccessScope;
import uk.gov.justice.laa.dstew.access.query.utils.security.ReadAccessScope;
import uk.gov.justice.laa.dstew.access.query.utils.security.UnrestrictedReadAccessScope;

/**
 * Runs {@link ApplicationListReadQuery} against rows seeded straight into the {@code
 * data_access_read_model} tables, so each case controls exactly the timestamps, groups and fields
 * it needs.
 */
class ApplicationListReadQueryIntegrationTest extends BaseIntegrationTest {

  private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

  @Autowired private ApplicationListReadQuery listQuery;
  @Autowired private NamedParameterJdbcTemplate jdbc;

  @Test
  void givenSubmittedAndDraftRows_whenSortedBySubmittedDate_thenDraftsAreExcludedAndOrderFollows() {
    String name = uniqueName();
    UUID first = seed(app(name).submittedAt(T0.plus(1, ChronoUnit.DAYS)));
    UUID second = seed(app(name).submittedAt(T0.plus(2, ChronoUnit.DAYS)));
    UUID third = seed(app(name).submittedAt(T0.plus(3, ChronoUnit.DAYS)));
    seed(app(name).stage("DRAFT").submittedAt(null));

    assertThat(ids(listQuery.find(byLastName(name, "SUBMITTED_DATE", "ASC"))))
        .containsExactly(first, second, third);
    assertThat(ids(listQuery.find(byLastName(name, null, "desc"))))
        .containsExactly(third, second, first);
    assertThat(listQuery.find(byLastName(name, null, null)).total()).isEqualTo(3);
  }

  @Test
  void givenGroupChangedAfterApplication_whenSortedByLastUpdated_thenApplicationModifiedAtIsUsed() {
    String name = uniqueName();
    UUID oldest = seed(app(name).modifiedAt(T0.plus(1, ChronoUnit.HOURS)));
    UUID linkedEarlier = seed(app(name).modifiedAt(T0.plus(2, ChronoUnit.HOURS)));
    UUID newest = seed(app(name).modifiedAt(T0.plus(3, ChronoUnit.HOURS)));
    UUID otherMember = seed(app(uniqueName()).modifiedAt(T0));
    seedGroup(
        UUID.randomUUID(), otherMember, T0.plus(4, ChronoUnit.HOURS), otherMember, linkedEarlier);

    var ascending = listQuery.find(byLastName(name, "last_updated_date", "ASC"));
    var descending = listQuery.find(byLastName(name, "LAST_UPDATED_DATE", "DESC"));

    assertThat(ids(ascending)).containsExactly(oldest, linkedEarlier, newest);
    assertThat(ids(descending)).containsExactly(newest, linkedEarlier, oldest);
    assertThat(descending.applications().getFirst().getModifiedAt())
        .isEqualTo(T0.plus(3, ChronoUnit.HOURS));
  }

  @Test
  void givenLinkedApplications_whenListed_thenPageCarriesGroupMembersAndLead() {
    String name = uniqueName();
    UUID lead = seed(app(name).laaReference("LEAD-" + name).firstName("Lena"));
    UUID member = seed(app(name).laaReference("MEMBER-" + name).firstName("Mo"));
    UUID oldGroup = UUID.randomUUID();
    UUID group = UUID.randomUUID();
    seedGroup(oldGroup, member, T0, member);
    seedGroup(group, lead, T0.plus(1, ChronoUnit.DAYS), lead, member);

    UUID standalone = seed(app(name));

    var page = listQuery.find(byLastName(name, null, "ASC"));

    assertThat(ids(page)).containsExactlyInAnyOrder(lead, member, standalone);

    Map<UUID, ApplicationReadModel> byId = new HashMap<>();
    page.applications()
        .forEach(application -> byId.put(application.getApplicationId(), application));
    assertThat(byId.get(lead).getLinkedGroupId()).isEqualTo(group);
    assertThat(byId.get(lead).getLeadApplicationId()).isNull();
    assertThat(byId.get(member).getLinkedGroupId()).isEqualTo(group);
    assertThat(byId.get(member).getLeadApplicationId()).isEqualTo(lead);
    assertThat(byId.get(standalone).getLinkedGroupId()).isNull();
    assertThat(byId.get(standalone).getLeadApplicationId()).isNull();

    assertThat(page.groupsById()).containsOnlyKeys(group);
    var groupRow = page.groupsById().get(group);
    assertThat(groupRow.getLeadApplicationId()).isEqualTo(lead);
    assertThat(groupRow.getMemberIds()).containsExactly(lead, member);
    assertThat(groupRow.getModifiedAt()).isEqualTo(T0.plus(1, ChronoUnit.DAYS));
    assertThat(page.memberDetails())
        .containsEntry(
            lead, new LinkedApplicationMemberDetails("LEAD-" + name, "SUBMITTED", "Lena", name))
        .containsEntry(
            member, new LinkedApplicationMemberDetails("MEMBER-" + name, "SUBMITTED", "Mo", name));
  }

  @Test
  void givenOfficeScope_whenListed_thenOnlyPermittedOfficesAreReturned() {
    String name = uniqueName();
    UUID permitted = seed(app(name).officeCode("1A001A"));
    UUID other = seed(app(name).officeCode("2B002B"));

    assertThat(ids(listQuery.find(scoped(name, new OfficeCodeReadAccessScope(Set.of("1A001A"))))))
        .containsExactly(permitted);
    assertThat(
            ids(
                listQuery.find(
                    scoped(name, new OfficeCodeReadAccessScope(Set.of("1A001A", "2B002B"))))))
        .containsExactlyInAnyOrder(permitted, other);
    assertThat(ids(listQuery.find(scoped(name, new UnrestrictedReadAccessScope()))))
        .containsExactlyInAnyOrder(permitted, other);

    var none = listQuery.find(scoped(name, new OfficeCodeReadAccessScope(Set.of())));
    assertThat(none.applications()).isEmpty();
    assertThat(none.groupsById()).isEmpty();
    assertThat(none.memberDetails()).isEmpty();
    assertThat(none.total()).isZero();
  }

  @Test
  void givenProjectionRowChangesBetweenReads_whenListed_thenTheNextReadSeesTheNewValue() {
    String name = uniqueName();
    UUID applicationId = seed(app(name));

    assertThat(listQuery.find(byLastName(name, null, null)).applications().getFirst().getStatus())
        .isEqualTo("SUBMITTED");

    jdbc.update(
        "UPDATE data_access_read_model.application SET status = :status WHERE application_id = :id",
        Map.of("status", "APPLICATION_GRANTED", "id", applicationId));

    assertThat(listQuery.find(byLastName(name, null, null)).applications().getFirst().getStatus())
        .isEqualTo("APPLICATION_GRANTED");
  }

  @Test
  void givenFilters_whenListed_thenEachFilterNarrowsTheResult() {
    String name = uniqueName();
    LocalDate dob = LocalDate.of(1990, 5, 17);
    UUID target =
        seed(
            app(name)
                .status("APPLICATION_SUBMITTED")
                .laaReference("REF-" + name)
                .firstName("Jasmine")
                .dateOfBirth(dob)
                .matterTypeCode("SE003")
                .autoGranted(AutoGrantedState.AUTOGRANTED));
    seed(
        app(name)
            .status("APPLICATION_IN_PROGRESS")
            .laaReference("OTHER-" + name)
            .firstName("Pat")
            .dateOfBirth(dob.plusDays(1))
            .matterTypeCode("SE004")
            .autoGranted(AutoGrantedState.MANUAL));

    assertThat(ids(find("APPLICATION_SUBMITTED", null, null, null, name, null, null)))
        .containsExactly(target);
    assertThat(ids(find(null, "REF-" + name, null, null, null, null, null)))
        .containsExactly(target);
    assertThat(ids(find(null, null, "SE003", null, name, null, null))).containsExactly(target);
    assertThat(ids(find(null, null, null, "jAS", name, null, null))).containsExactly(target);
    assertThat(
            ids(
                find(
                    null,
                    null,
                    null,
                    null,
                    name.substring(0, name.length() - 1).toUpperCase(),
                    dob,
                    null)))
        .containsExactly(target);
    assertThat(ids(find(null, null, null, null, name, null, AutoGrantedState.AUTOGRANTED)))
        .containsExactly(target);
    assertThat(ids(find("APPLICATION_SUBMITTED", null, "SE004", null, name, null, null))).isEmpty();
  }

  @Test
  void givenMoreRowsThanPageSize_whenPaged_thenTotalCountsAllMatches() {
    String name = uniqueName();
    for (int i = 0; i < 5; i++) {
      seed(app(name).submittedAt(T0.plus(i, ChronoUnit.DAYS)));
    }

    var first = listQuery.find(paged(name, 1, 2));
    var last = listQuery.find(paged(name, 3, 2));
    var beyond = listQuery.find(paged(name, 4, 2));

    assertThat(first.applications()).hasSize(2);
    assertThat(last.applications()).hasSize(1);
    assertThat(beyond.applications()).isEmpty();
    assertThat(List.of(first.total(), last.total(), beyond.total())).containsOnly(5L);
    assertThat(ids(first)).doesNotContainAnyElementsOf(ids(last));
  }

  @Test
  void givenGroupMemberWithoutCompleteRow_whenListed_thenQueryFailsLoudly() {
    String name = uniqueName();
    UUID listed = seed(app(name));
    UUID unprojected = UUID.randomUUID();
    seedGroup(UUID.randomUUID(), listed, T0, listed, unprojected);
    assertIncomplete(name, unprojected);

    for (var incomplete :
        List.of(
            app(uniqueName()).laaReference(null),
            app(uniqueName()).firstName(null),
            app(uniqueName()).lastName(null))) {
      String otherName = uniqueName();
      UUID lead = seed(app(otherName));
      UUID member = seed(incomplete.stage("DRAFT"));
      seedGroup(UUID.randomUUID(), lead, T0, lead, member);
      assertIncomplete(otherName, member);
    }
  }

  private void assertIncomplete(String name, UUID memberId) {
    assertThatThrownBy(() -> listQuery.find(byLastName(name, null, null)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(memberId.toString());
  }

  private ApplicationListReadQuery.Page find(
      @Nullable String status,
      @Nullable String laaReference,
      @Nullable String matterTypeCode,
      @Nullable String firstName,
      @Nullable String lastName,
      @Nullable LocalDate dob,
      @Nullable AutoGrantedState autoGranted) {
    return listQuery.find(
        new FindAllApplicationsQuery(
            status,
            laaReference,
            matterTypeCode,
            firstName,
            lastName,
            dob,
            autoGranted,
            null,
            null,
            1,
            100));
  }

  private static FindAllApplicationsQuery byLastName(
      String lastName, @Nullable String sortBy, @Nullable String orderBy) {
    return new FindAllApplicationsQuery(
        null, null, null, null, lastName, null, sortBy, orderBy, 1, 100);
  }

  private static FindAllApplicationsQuery paged(String lastName, int page, int pageSize) {
    return new FindAllApplicationsQuery(
        null, null, null, null, lastName, null, null, "ASC", page, pageSize);
  }

  private static FindAllApplicationsQuery scoped(String lastName, ReadAccessScope scope) {
    return new FindAllApplicationsQuery(
        null, null, null, null, lastName, null, null, null, null, 1, 100, scope);
  }

  private static List<UUID> ids(ApplicationListReadQuery.Page page) {
    return page.applications().stream().map(ApplicationReadModel::getApplicationId).toList();
  }

  private static String uniqueName() {
    return "ListQuery" + UUID.randomUUID().toString().replace("-", "");
  }

  private static Row app(String lastName) {
    return new Row(lastName);
  }

  private UUID seed(Row row) {
    jdbc.update(
        """
        INSERT INTO data_access_read_model.application (
            application_id, stage, status, office_code, laa_reference,
            client_first_name, client_last_name, client_date_of_birth, matter_type_code,
            auto_granted, assignment_version, application_version, application_data_version,
            schema_version, created_at, submitted_at, modified_at, version)
        VALUES (
            :id, :stage, :status, :officeCode, :laaReference,
            :firstName, :lastName, :dob, :matterTypeCode,
            :autoGranted, 0, 1, 1, 1, :createdAt, :submittedAt, :modifiedAt, 1)
        """,
        row.values);
    return (UUID) row.values.get("id");
  }

  private void seedGroup(UUID groupId, UUID lead, Instant modifiedAt, UUID... members) {
    jdbc.update(
        """
        INSERT INTO data_access_read_model.linked_group (
            group_id, lead_application_id, group_version, created_at, modified_at, version)
        VALUES (:groupId, :lead, 0, :createdAt, :modifiedAt, 0)
        """,
        Map.of(
            "groupId",
            groupId,
            "lead",
            lead,
            "createdAt",
            Timestamp.from(T0),
            "modifiedAt",
            Timestamp.from(modifiedAt)));
    for (int position = 0; position < members.length; position++) {
      jdbc.update(
          """
          INSERT INTO data_access_read_model.linked_group_member (group_id, application_id, position)
          VALUES (:groupId, :applicationId, :position)
          """,
          Map.of("groupId", groupId, "applicationId", members[position], "position", position));
    }
  }

  /**
   * A {@code data_access_read_model.application} row with sensible defaults for a submitted
   * application.
   */
  private static final class Row {
    private final Map<String, @Nullable Object> values = new HashMap<>();

    private Row(String lastName) {
      values.put("id", UUID.randomUUID());
      values.put("stage", "SUBMITTED");
      values.put("status", "SUBMITTED");
      values.put("officeCode", "0Z123A");
      values.put("laaReference", "REF-" + UUID.randomUUID());
      values.put("firstName", "Alex");
      values.put("lastName", lastName);
      values.put("dob", null);
      values.put("matterTypeCode", null);
      values.put("autoGranted", null);
      values.put("createdAt", Timestamp.from(T0));
      values.put("submittedAt", Timestamp.from(T0));
      values.put("modifiedAt", Timestamp.from(T0));
    }

    Row stage(String stage) {
      return set("stage", stage);
    }

    Row status(String status) {
      return set("status", status);
    }

    Row officeCode(String officeCode) {
      return set("officeCode", officeCode);
    }

    Row laaReference(@Nullable String laaReference) {
      return set("laaReference", laaReference);
    }

    Row firstName(@Nullable String firstName) {
      return set("firstName", firstName);
    }

    Row lastName(@Nullable String lastName) {
      return set("lastName", lastName);
    }

    Row dateOfBirth(LocalDate dob) {
      return set("dob", dob);
    }

    Row matterTypeCode(String matterTypeCode) {
      return set("matterTypeCode", matterTypeCode);
    }

    Row autoGranted(AutoGrantedState autoGranted) {
      return set("autoGranted", autoGranted.name());
    }

    Row submittedAt(@Nullable Instant submittedAt) {
      return set("submittedAt", submittedAt == null ? null : Timestamp.from(submittedAt));
    }

    Row modifiedAt(Instant modifiedAt) {
      return set("modifiedAt", Timestamp.from(modifiedAt));
    }

    private Row set(String key, @Nullable Object value) {
      values.put(key, value);
      return this;
    }
  }
}
