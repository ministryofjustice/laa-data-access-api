-- Remapped from PriorAuthorityAggregate. Drafts, submitted and decided prior authorities share the table.
CREATE TABLE data_access_read_model.prior_authority (
    prior_authority_id   UUID         NOT NULL PRIMARY KEY,
    application_id       UUID         NOT NULL,
    prior_authority_type VARCHAR(255),
    office_code          VARCHAR(32),
    status               VARCHAR(32)  NOT NULL,
    decision             VARCHAR(255),
    caseworker_id        UUID,
    assignment_version   BIGINT       NOT NULL,
    data_version         BIGINT       NOT NULL,
    schema_version       INT          NOT NULL,
    created_at           TIMESTAMPTZ,
    submitted_at         TIMESTAMPTZ,
    modified_at          TIMESTAMPTZ,
    version              BIGINT       NOT NULL
);

CREATE INDEX idx_rm_prior_authority_application
    ON data_access_read_model.prior_authority (application_id, created_at, prior_authority_id);
