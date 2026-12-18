-- One read table per aggregate type, in a dedicated schema.
-- Each table is written only by its own stream's events. `version` is the stream sequence number
-- of the last event applied; writes are guarded by `version < :sequence`.

CREATE SCHEMA IF NOT EXISTS data_access_read_model;

-- Remapped from ApplicationAggregate. Drafts and submitted applications share the table.
CREATE TABLE data_access_read_model.application (
    application_id           UUID         NOT NULL PRIMARY KEY,
    stage                    VARCHAR(16)  NOT NULL,
    status                   VARCHAR(255),
    office_code              VARCHAR(32),
    laa_reference            VARCHAR(255),
    client_first_name        VARCHAR(255),
    client_last_name         VARCHAR(255),
    client_date_of_birth     DATE,
    matter_type_code         VARCHAR(255),
    auto_granted             VARCHAR(32),
    caseworker_id            UUID,
    assignment_version       BIGINT       NOT NULL,
    application_version      BIGINT       NOT NULL,
    application_data_version BIGINT       NOT NULL,
    schema_version           INT          NOT NULL,
    created_at               TIMESTAMPTZ,
    submitted_at             TIMESTAMPTZ,
    modified_at              TIMESTAMPTZ,
    version                  BIGINT       NOT NULL
);

CREATE INDEX idx_rm_application_office_submitted
    ON data_access_read_model.application (office_code, submitted_at, application_id) WHERE stage = 'SUBMITTED';
CREATE INDEX idx_rm_application_submitted
    ON data_access_read_model.application (submitted_at, application_id) WHERE stage = 'SUBMITTED';
CREATE INDEX idx_rm_application_modified
    ON data_access_read_model.application (modified_at, application_id) WHERE stage = 'SUBMITTED';
CREATE INDEX idx_rm_application_status ON data_access_read_model.application (status);
CREATE INDEX idx_rm_application_laa_reference ON data_access_read_model.application (laa_reference);
CREATE INDEX idx_rm_application_client_last_name
    ON data_access_read_model.application (lower(client_last_name) text_pattern_ops);
CREATE INDEX idx_rm_application_client_first_name
    ON data_access_read_model.application (lower(client_first_name) text_pattern_ops);
CREATE INDEX idx_rm_application_client_dob ON data_access_read_model.application (client_date_of_birth);

-- Remapped from LinkedApplicationGroupAggregate. A dissolved group keeps its row with no members.
CREATE TABLE data_access_read_model.linked_group (
    group_id            UUID        NOT NULL PRIMARY KEY,
    lead_application_id UUID,
    group_version       BIGINT      NOT NULL,
    dissolved           BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at          TIMESTAMPTZ NOT NULL,
    modified_at         TIMESTAMPTZ NOT NULL,
    version             BIGINT      NOT NULL
);

-- The group's current members, replaced from the aggregate under the group row's version guard.
-- `position` is the member's place in the aggregate's member list.
CREATE TABLE data_access_read_model.linked_group_member (
    group_id       UUID NOT NULL REFERENCES data_access_read_model.linked_group (group_id),
    application_id UUID NOT NULL,
    position       INT  NOT NULL,
    PRIMARY KEY (group_id, application_id)
);

-- Not unique: two group streams are processed independently, so for a moment an application can
-- appear in its old and new group. The list query takes the most recently modified group.
CREATE INDEX idx_rm_linked_group_member_application
    ON data_access_read_model.linked_group_member (application_id);
