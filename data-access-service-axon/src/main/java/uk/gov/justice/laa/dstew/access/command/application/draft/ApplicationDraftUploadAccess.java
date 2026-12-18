package uk.gov.justice.laa.dstew.access.command.application.draft;

/** Authoritative open-draft facts used to authorize an evidence upload before SDS storage. */
public record ApplicationDraftUploadAccess(boolean openDraft, String officeCode) {}
