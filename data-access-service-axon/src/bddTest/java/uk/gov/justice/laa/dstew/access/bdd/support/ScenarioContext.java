package uk.gov.justice.laa.dstew.access.bdd.support;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class ScenarioContext {
  private final Map<String, UUID> relatedApplicationIds = new HashMap<>();
  private UUID applicationId;
  private UUID proceedingId;
  private UUID priorAuthorityId;
  private UUID documentId;
  private UUID workItemId;
  private String workItemType;
  private long applicationVersion;
  private long draftVersion;
  private long priorAuthorityVersion;
  private long assignmentVersion;
  private String officeCode;
  private ApiResponse lastResponse;

  public UUID applicationId() {
    return required(applicationId, "application ID");
  }

  public void applicationId(UUID value) {
    applicationId = value;
  }

  public UUID proceedingId() {
    return required(proceedingId, "proceeding ID");
  }

  public void proceedingId(UUID value) {
    proceedingId = value;
  }

  public UUID priorAuthorityId() {
    return required(priorAuthorityId, "prior authority ID");
  }

  public void priorAuthorityId(UUID value) {
    priorAuthorityId = value;
  }

  public UUID documentId() {
    return required(documentId, "document ID");
  }

  public void documentId(UUID value) {
    documentId = value;
  }

  public UUID relatedApplicationId(String role) {
    return required(relatedApplicationIds.get(role), role + " application ID");
  }

  public void relatedApplicationId(String role, UUID value) {
    relatedApplicationIds.put(role, value);
  }

  public UUID workItemId() {
    return required(workItemId, "work-list item ID");
  }

  public void workItemId(UUID value) {
    workItemId = value;
  }

  public String workItemType() {
    if (workItemType == null || workItemType.isBlank())
      throw new IllegalStateException("No work-list item type is available in this scenario");
    return workItemType;
  }

  public void workItemType(String value) {
    workItemType = value;
  }

  public long applicationVersion() {
    return applicationVersion;
  }

  public void applicationVersion(long value) {
    applicationVersion = value;
  }

  /** Returns the current version of the open draft. */
  public long draftVersion() {
    return draftVersion;
  }

  /** Sets the current version of the open draft. */
  public void draftVersion(long value) {
    draftVersion = value;
  }

  public long priorAuthorityVersion() {
    return priorAuthorityVersion;
  }

  public void priorAuthorityVersion(long value) {
    priorAuthorityVersion = value;
  }

  public long assignmentVersion() {
    return assignmentVersion;
  }

  public void assignmentVersion(long value) {
    assignmentVersion = value;
  }

  public String officeCode() {
    if (officeCode == null || officeCode.isBlank())
      throw new IllegalStateException("The current token has no provider office code");
    return officeCode;
  }

  public void officeCode(String value) {
    officeCode = value;
  }

  public ApiResponse lastResponse() {
    return lastResponse;
  }

  public void lastResponse(ApiResponse value) {
    lastResponse = value;
  }

  private static UUID required(UUID value, String name) {
    if (value == null)
      throw new IllegalStateException("No " + name + " is available in this scenario");
    return value;
  }
}
