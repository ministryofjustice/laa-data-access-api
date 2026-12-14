# data-access-tools

`data-access-tools` creates realistic Data Access API test data through the public command API.

## Build

```zsh
./gradlew :data-access-tools:test :data-access-tools:installDist
```

The build requires JDK 25.

The executable is written to:

```text
data-access-tools/build/install/data-access-tools/bin/data-access-tools
```

## Commands

All requests send the development token `Bearer swagger-caseworker-token` and the required `X-Service-Name: CIVIL_APPLY` header. The API uses this token's assigned Entra OID as the authenticated user for work-list assignments and decisions; do not supply a caseworker ID.

Applications are created sequentially through the draft API, not the deprecated direct application POST. Each application uses randomly generated applicant, address, provider, and proceeding data (via [datafaker](https://www.datafaker.net/)); pass the root `--seed <long>` option to make the generated random fields reproducible, otherwise a random seed is used each run. IDs and timestamps are generated independently. API-backed commands require the root `--api-url` option.

`applications create-draft --count N --office-code 1A234B[,2B345C...] [--opponent-count N] [--opponent-type INDIVIDUAL|ORGANISATION]` creates complete, validated drafts without submitting them. Each result prints the `applicationId`, LAA reference, and `APPLICATION_DRAFT` lifecycle state. No additional application content is required before submission. The payload retains the intended final business status `APPLICATION_SUBMITTED`; draft lifecycle is separate from that status, and the API preserves it when submitting.

`applications submit-draft --application-id UUID` submits an existing draft without replacing its content. Upload evidence through `POST /api/v0/applications/{id}/documents` before submitting, using multipart `file` and `documentType` fields. Submission seals the content and preserves uploaded evidence metadata. Uploads after submission are rejected. These tools do not provide an evidence-upload command.

`applications create --count N --office-code 1A234B[,2B345C...] [--opponent-count N] [--opponent-type INDIVIDUAL|ORGANISATION] [--outcome submitted|manual|autogranted|granted|refused]` creates and submits complete drafts, then applies the selected outcome. The default `submitted` stops after submission. `manual` records a `MANUAL` auto-grant outcome without assignment or decision; `autogranted` records an `AUTOGRANTED` outcome with a certificate. `granted` and `refused` record `MANUAL`, assign the application, and make the corresponding decision. Outcome values are case-insensitive. Both commands create one opponent per application by default; `--opponent-count` sets how many are generated (0 produces an empty `opponents` array). Each opponent's type is random (individuals get `firstName`/`lastName`, organisations get `organisationName`) unless `--opponent-type` forces every opponent to one type. `--office-code` is required. Pass one or more provider office codes, comma-separated or by repeating the option; applications in the batch use them in rotation. If the option is omitted, the `LAA_OFFICE_CODE` environment variable (same comma-separated format) is used instead; an explicit `--office-code` always takes precedence. Set it per environment in your local shell, for example `export LAA_OFFICE_CODE=1A234B,2B345C`; it is not a secret and is not deployed. Consumer services look providers up in Provider Details API (PDA) by office code, so in UAT and Staging use office codes that exist in that environment's PDA. The tool only checks the format (`[0-9][A-Z][0-9]{3}[A-Z]`), not whether PDA knows the code.

Granted and autogranted applications include Decide-compatible `CertificateV1` JSON, not a PDF or a placeholder certificate number. This also applies to `applications make-decision --application-id UUID --decision GRANTED` and granted parents created by `prior-authorities create-submitted`. Certificates copy the application's client (including home/correspondence addresses), opponents, proceedings and scope limitations, mark proceedings granted, sum substantive cost limits, and use today's issue/effective dates with a six-month end date, matching Decide's current generator. Each certificate has a new UUID and schema version 1.0. Unlike Decide, these tools do not call the provider directory: the certificate uses `Test provider <officeCode>` and the synthetic office address `1 Test Street, London, SW1A 1AA`. Refused decisions do not include a certificate.

Draft creation accepts HTTP `201` or `202`; submission accepts `200` or `202`. A successful submission can precede read-model availability, so `GET /api/v0/applications/{id}` may briefly return `404`. Outcome workflows wait up to 30 seconds for that read model, retrying only `404` responses before continuing. A batch continues after a failed application and exits non-zero if any item failed. Failures include the application ID, failed stage, and last confirmed lifecycle state. A confirmed draft whose submission fails can be submitted later with `submit-draft`; do not recreate it. If a write times out, verify its result before retrying.
Draft creation accepts HTTP `201` or `202`; submission accepts `200` or `202`. `GET /api/v0/applications/{id}` reads the sourced aggregate, so it is current once submission returns; outcome workflows still retry `404` responses for up to 30 seconds before continuing. A batch continues after a failed application and exits non-zero if any item failed. Failures include the application ID, failed stage, and last confirmed lifecycle state. A confirmed draft whose submission fails can be submitted later with `submit-draft`; do not recreate it. If a write times out, verify its result before retrying.

The previous creation commands have been removed, without compatibility aliases:

| Previous command | Replacement |
| --- | --- |
| `applications create-manual --count N` | `applications create --count N --office-code 1A234B --outcome manual` |
| `applications create-autogranted --count N` | `applications create --count N --office-code 1A234B --outcome autogranted` |
| `applications create-granted --count N` | `applications create --count N --office-code 1A234B --outcome granted` |
| `applications create-refused --count N` | `applications create --count N --office-code 1A234B --outcome refused` |

Prior-authority commands require `--type` with `EXPERT`, `DISBURSEMENT`, `COUNSEL`, or `ALL`; `--count` is the number created for each selected type. `create-drafts` requires an existing granted application and leaves the generated prior authorities as drafts. `create-submitted` creates and submits a parent application through the draft API, waits for its read model, assigns it to the Swagger token's authenticated user, records a granted decision, creates a prior-authority draft, saves valid type-specific content, and submits it. Its required `--office-code` is applied to the parent applications it creates, using the same rotation rules. Each result line labels its `applicationId`, `priorAuthorityId`, and state.

Assignment uses the public work-list API and therefore requires the current `assignmentVersion`; it returns a conflict if the item changes before the write. The `local` commands read the JDBC-backed Axon `domain_event_entry` table directly. They default to the `axon` schema and `postgres` credentials, accept `--axon-schema`, `--db-username`, and `--db-password` overrides, and may display sensitive event payloads.

```zsh
# Create complete drafts, leaving them available for evidence uploads
data-access-tools/build/install/data-access-tools/bin/data-access-tools \
  --api-url http://localhost:8082 \
  applications create-draft --count 1 --office-code 1A234B

# Upload evidence to the printed draft ID through the API before submission
curl --fail-with-body \
  -H 'Authorization: Bearer swagger-caseworker-token' \
  -H 'X-Service-Name: CIVIL_APPLY' \
  -F 'file=@/path/to/evidence.pdf;type=application/pdf' \
  -F 'documentType=GATEWAY_EVIDENCE' \
  http://localhost:8082/api/v0/applications/123e4567-e89b-12d3-a456-426614174000/documents

# Submit that draft without replacing its evidence or application content
data-access-tools/build/install/data-access-tools/bin/data-access-tools \
  --api-url http://localhost:8082 \
  applications submit-draft --application-id 123e4567-e89b-12d3-a456-426614174000

# Create and submit applications without applying an outcome
data-access-tools/build/install/data-access-tools/bin/data-access-tools \
  --api-url http://localhost:8082 \
  applications create --count 10 --office-code 1A234B

# Use office codes from the environment instead of passing --office-code
export LAA_OFFICE_CODE=1A234B,2B345C
data-access-tools/build/install/data-access-tools/bin/data-access-tools \
  --api-url http://localhost:8082 \
  applications create --count 10

# Create drafts spread across several provider offices
data-access-tools/build/install/data-access-tools/bin/data-access-tools \
  --api-url http://localhost:8082 \
  applications create-draft --count 10 --office-code 1A234B,2B345C

# Create granted applications (submitted, assigned, decided GRANTED)
data-access-tools/build/install/data-access-tools/bin/data-access-tools \
  --api-url http://localhost:8082 \
  applications create --count 10 --office-code 1A234B --outcome granted

# Create autogranted applications (no caseworker decision, granted with a certificate)
data-access-tools/build/install/data-access-tools/bin/data-access-tools \
  --api-url http://localhost:8082 \
  applications create --count 10 --office-code 1A234B --outcome autogranted

# Create refused applications (submitted, assigned, decided REFUSED)
data-access-tools/build/install/data-access-tools/bin/data-access-tools \
  --api-url http://localhost:8082 \
  applications create --count 10 --office-code 1A234B --outcome refused

# Create applications left awaiting a manual decision
data-access-tools/build/install/data-access-tools/bin/data-access-tools \
  --api-url http://localhost:8082 \
  applications create --count 10 --office-code 1A234B --outcome manual

# Reproducible batch: same --seed produces the same random applicant/proceeding data
data-access-tools/build/install/data-access-tools/bin/data-access-tools \
  --api-url http://localhost:8082 --seed 42 \
  applications create --count 10 --office-code 1A234B --outcome granted

# Create draft prior authorities of all types against an existing granted application
data-access-tools/build/install/data-access-tools/bin/data-access-tools \
  --api-url http://localhost:8082 \
  prior-authorities create-drafts --application-id 44ade549-09c8-432e-90ff-1fe18f39624a \
  --type ALL --count 2

# Create submitted EXPERT prior authorities end-to-end with parent applications in one provider office
data-access-tools/build/install/data-access-tools/bin/data-access-tools \
  --api-url http://localhost:8082 \
  prior-authorities create-submitted --type EXPERT --count 10 --office-code 1A234B

# Assign an application work-list item to the Swagger token's authenticated user
data-access-tools/build/install/data-access-tools/bin/data-access-tools \
  --api-url http://localhost:8082 \
  applications assign --application-id 123e4567-e89b-12d3-a456-426614174000 \
  --expected-assignment-version 0

# Assign a prior-authority work-list item to the Swagger token's authenticated user
data-access-tools/build/install/data-access-tools/bin/data-access-tools \
  --api-url http://localhost:8082 \
  prior-authorities assign --prior-authority-id 123e4567-e89b-12d3-a456-426614174002 \
  --expected-assignment-version 0

# Read an application's raw Axon domain events from the event store
data-access-tools/build/install/data-access-tools/bin/data-access-tools \
  local application-events --jdbc-url jdbc:postgresql://localhost:5432/data_access_api \
  --application-id 123e4567-e89b-12d3-a456-426614174000

# Read a prior authority's raw Axon domain events from the event store
data-access-tools/build/install/data-access-tools/bin/data-access-tools \
  local prior-authority-events --jdbc-url jdbc:postgresql://localhost:5432/data_access_api \
  --prior-authority-id 123e4567-e89b-12d3-a456-426614174002
```

