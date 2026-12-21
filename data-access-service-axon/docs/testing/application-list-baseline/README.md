# JDBC application-list baseline

The JDBC implementation is the production baseline at
`70bfb1ec5126217321ef4d2d7b8f458fcf5f336e`. The reusable test-support
revision is `a1b1df1cf2b03481ffa417e8b4f0bf8b8ab7bf90`. It changes no
production query, schema, index or dependency.

[`jdbc-capture.txt`](jdbc-capture.txt) contains the captured SQL, bound values
and setter methods, ordered rows, totals, group members and PostgreSQL JSON
plans. All data is synthetic. The recorded measurements are diagnostic, not a
performance benchmark.

## Repeat the comparison

Use the same test-support revision for JDBC and Criteria. The normal
`ApplicationListBaselineIntegrationTest` invokes the public
`ApplicationListReadQuery.find` boundary and uses the fixed requests and
assertions in `ApplicationListBaseline`. The diagnostic task uses those same
requests and adds the larger plan fixture. Keep behavioural expectations
separate from plan observations.

Prerequisites are Java 25, Docker and a locally available `postgres:17-alpine`
image. Both tasks use a fresh Testcontainers database, not the Compose database.
The capture task overwrites
`data-access-service-axon/build/reports/application-list-baseline/capture.txt`.

```shell
./gradlew :data-access-service-axon:integrationTest \
  --tests '*ApplicationListBaselineIntegrationTest'
./gradlew :data-access-service-axon:captureApplicationListBaseline
```

The capture wraps the Hikari datasource at JDBC level and records calls made on
the test thread only during `find`. Startup, seeding, `ANALYZE` and `EXPLAIN`
are outside the count. It replays each observed statement as a prepared
`EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)`, using the captured JDBC setter
methods and arguments. These additional queries and the proxy add overhead.
The test verifies that a Hibernate native query also passes through the
recorder; Criteria-generated SQL has not yet been tested. A future datasource
configuration that does not use Hikari requires adapting the test wrapper.

## Fixture and results

The functional fixture contains four submitted rows and a matching draft.
Office B has the newest submitted row, so it would occupy the first page if
office A were filtered after paging. IDs, names, times and group membership are
fixed in `ApplicationListBaseline`. The cases cover unrestricted, one-office,
two-office and empty-office scopes; mixed-case name prefixes and SQL `%`
wildcards; submitted and modified sorting; tied timestamps; and page boundaries.
The existing `ApplicationListReadQueryIntegrationTest` covers each filter,
group selection, member order and incomplete member summaries.

The visible office-A lead is linked to an office-B member. The member's summary
is present in the office-A response despite that member's office. This is an
observed mixed-office visibility discrepancy, not an acceptance decision. The
newer of two overlapping groups wins in the fixture. Equal group modification
times have no specified tie-break.

| Request | Total | Ordered IDs, using the final digit | JDBC statements |
| --- | ---: | --- | ---: |
| Unrestricted | 4 | 1, 2, 3, 4 | 4 |
| Office A, first page | 2 | 2 | 4 |
| Office A, standalone page | 2 | 3 | 2 |
| Empty scope | 0 | none | 0 |
| Prefix `aL` | 3 | 1, 2, 3 | 4 |
| Beyond final page | 4 | none | 2 |

Four statements mean count, page, group membership and member summaries.
Ungrouped or empty pages skip enrichment. Empty office scope skips every query.
The full manifest and rows are in the capture.

The separate plan fixture adds 50,000 rows: 45,000 submitted and 5,000
drafts. Office A has 20,000 submitted rows and B has 25,000. Five hundred
submitted rows have the `Rare` first-name prefix. Rows have deterministic IDs
and timestamps. The database is analysed before measuring this fixture.

In the recorded run, unrestricted and office-A counts used sequential scans
(estimated/actual rows 44,957/45,000 and 22,502/20,000). Their pages used
`idx_rm_application_modified` with an incremental sort. The rare-prefix count
used `idx_rm_application_client_first_name` (bitmap index estimate/actual
478/500); its page used the modified index with an incremental sort. These
plans reflect this fixture and planner statistics. Descending timestamps with
ascending ID tie-breaks can require sorting even when a timestamp index is
available. See the JSON plans for buffers and times.

## Environment and verification

Recorded on 2026-12-21 with Corretto 25.0.1, Gradle 9.9.3, Hibernate
7.4.15.Final and PostgreSQL JDBC 42.7.14. Docker reported 14 CPUs and
8,318,910,464 bytes of memory. The cached image was
`postgres:17-alpine`, image ID
`sha256:d3244e8ce3f165ee3c93d9c4a4b1d0fe48b3a89e2287b717fdcbbde92d405065`,
PostgreSQL 17.12. Database time zone was Europe/London, collation `en_US.utf8`,
`work_mem` 4 MB and `random_page_cost` 4.

- `./gradlew :data-access-service-axon:integrationTest --tests '*ApplicationListReadQueryIntegrationTest' --offline`:
  seven tests passed after Docker Desktop was started. The initial attempt
  failed because the daemon was not running.
- `./gradlew :data-access-service-axon:spotlessApply :data-access-service-axon:integrationTest --tests '*ApplicationListBaselineIntegrationTest' --tests '*ApplicationListReadQueryIntegrationTest' --tests '*ApplicationReadTablesIntegrationTest' :data-access-service-axon:captureApplicationListBaseline --offline`:
  12 integration tests and the capture test passed.
- `./gradlew :data-access-service-axon:captureApplicationListBaseline --offline --quiet`:
  passed again on a fresh container. Ordered rows, groups, totals and
  statement counts matched the committed capture. Timings and planner estimates
  may differ.
- `./gradlew :data-access-service-axon:spotlessApply :data-access-service-axon:spotlessCheck :data-access-service-axon:test --tests '*ReadModelArchitectureTest' :data-access-service-axon:integrationTest --tests '*ApplicationListBaselineIntegrationTest' --offline --quiet`:
  passed.
- `./gradlew :data-access-service-axon:checkstyleIntegrationTest --offline --quiet`:
  failed on 67 warnings in 17 existing integration-test files. The checkstyle
  report contains no warnings in the four new test-support files.

The fixed manifest does not independently cover every nullable field or SQL
`_` and backslash pattern. The larger fixture verifies totals but does not
assert its exact page IDs. Candidate comparison and a production-scale
performance conclusion remain outstanding.
