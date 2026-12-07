package uk.gov.justice.laa.dstew.access.query.application;

/** Summary fields used to describe another member of a linked application group. */
public record LinkedApplicationMemberDetails(
    String laaReference, String status, String clientFirstName, String clientLastName) {}
