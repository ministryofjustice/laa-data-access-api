# JDBC application-list baseline

The production JDBC baseline is `70bfb1ec5126217321ef4d2d7b8f458fcf5f336e`.
The shared tests and diagnostic harness are on the ticket branch; use its
recorded final test-support revision for both JDBC and the Criteria candidate.
No production query, schema, index or dependency changed.

The local ticket records the current test-support revision and locations of
the final captures. The tracked [`jdbc-capture.txt`](jdbc-capture.txt) is an
earlier capture with a smaller fixture; it is retained as historical evidence,
not the comparison baseline. All fixture data is synthetic.

## Reproduce the baseline

Use Java 25, Docker and `postgres:17-alpine`. Run from the repository root.
Both tasks use fresh disposable PostgreSQL Testcontainers, not the local
Compose database.

```shell
./gradlew :data-access-service-axon:integrationTest \
  --tests '*ApplicationListBaselineIntegrationTest' \
  --tests '*PgWireObservationTest'
./gradlew :data-access-service-axon:captureApplicationListBaseline
```

The second task writes
`data-access-service-axon/build/reports/application-list-baseline/capture-review.txt`.
Copy the report before another run overwrites it. `ApplicationListBaseline`
contains the fixed rows, request cases and expected complete thin read models.
The same functional cases and assertions must run unchanged before and after
the Criteria switch. The larger fixture checks totals and captures page rows
for comparison, but does not independently assert its page IDs.

The capture invokes the actual `ApplicationListReadQuery.find` boundary. It
records SQL and JDBC parameter setter arguments, then replays each statement
with its captured bindings as `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)`. It
also executes a real Hibernate Criteria query with UUID, string and date
bindings and checks the captured EXPLAIN result. This demonstrates that the
instrumentation can observe and replay that Criteria query; it does not yet
prove that every candidate query shape can be replayed.

The capture wraps the Hikari datasource on the test thread. Startup, seeding,
`ANALYZE` and EXPLAIN replay are outside the measured query interval. A
test-only socket factory observes PostgreSQL protocol messages on the
disposable connection, with SSL and GSS encryption disabled for that
connection only. It reports serial request/response exchanges only when the
observed messages permit that inference. These are protocol exchanges, not
TCP packet counts or production latency measurements. JDBC statement counts
and exchanges are reported separately; connection activity can add an
exchange outside an observed statement. The proxy and EXPLAIN add overhead.

## Fixture and observations

The main `Baseline` name fixture contains four submitted applications and a
matching draft. Office B has the newest submitted row, so it would occupy the
first page if the office A restriction were applied after paging. Additional
fixed rows cover nullable fields and LIKE patterns; separate groups exercise
missing member details. The manifest covers every filter, AND combinations,
scope variants, both sort fields and directions, tied and null timestamps,
page boundaries, and `%`, `_` and backslash patterns.

An office-A lead is linked to an office-B member. The member's summary
appears in the office-A result. This is a recorded visibility discrepancy,
not an acceptance decision. The newer of two overlapping groups wins; equal
group modification times have no specified tie-break.

| Request | Total | Ordered IDs, using the final digits | JDBC statements | Serialized exchanges in run 2 |
| --- | ---: | --- | ---: | ---: |
| Unrestricted | 4 | 1, 2, 3, 4 | 4 | 4 |
| Office A, first page | 2 | 2 | 4 | 4 |
| Office A, standalone page | 2 | 3 | 2 | 2 |
| Empty scope | 0 | none | 0 | 0 |
| Prefix `aL` | 3 | 1, 2, 3 | 4 | 4 |
| Beyond final page | 4 | none | 2 | 2 |

Two final-fixture runs had identical functional observations and JDBC
statement counts. The missing-last-name failure case had five protocol
exchanges in run 1 and four in run 2, although both recorded four JDBC
statement executions. The cause was not established; preserve both raw
captures and do not describe the counts as invariant.

The plan fixture adds 50,000 rows: 45,000 submitted and 5,000 drafts.
Office A has 20,000 submitted rows and B has 25,000. Five hundred submitted
rows have the `Rare` first-name prefix. Rows and timestamps are deterministic;
the application table is analysed before plan capture.

In the second final-fixture run, unrestricted and office-A counts used
sequential scans; their pages used `idx_rm_application_modified` with an
incremental sort. The rare-prefix count used the
`idx_rm_application_client_first_name` bitmap index; its page used the
modified index with an incremental sort. These observations apply to this
fixture and planner statistics, not to production performance. Descending
timestamps with an ascending ID tie-break can require sorting.

## Environment and checks

The captures used Corretto 25.0.1, Gradle 9.9.3, Hibernate 7.4.15.Final,
PostgreSQL JDBC 42.7.14 and `postgres:17-alpine` (PostgreSQL 17.12).
The image ID was
`sha256:d3244e8ce3f165ee3c93d9c4a4b1d0fe48b3a89e2287b717fdcbbde92d405065`.
Docker reported 14 CPUs and 8,318,910,464 bytes of memory. The database time
zone was Europe/London, collation `en_US.utf8`, `work_mem` 4 MB and
`random_page_cost` 4.

The ticket records exact commands and their outcomes. A module Checkstyle run
also reports pre-existing integration-test warnings; do not lower or exclude
the quality gate to make it pass. No Criteria candidate or production-scale
benchmark is included in this baseline.
