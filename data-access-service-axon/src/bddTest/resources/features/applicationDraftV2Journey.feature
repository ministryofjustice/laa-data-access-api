@applicationDraftV2 @smokeTest
Feature: Versioned Application draft
  As a consumer
  I want to create, update, and submit an incomplete Application draft
  So that I can save progress without overwriting a newer version

  Scenario: Create an incomplete draft, update it, and submit it
    Given I am logged in as "smoke-test"
    When I create an incomplete V2 application draft
    Then the open draft is readable at version 0
    When I save complete content to the draft
    Then the open draft is readable at version 1
    When I submit the draft at its current version
    Then the application is eventually submitted
    And draft metadata is absent from the submitted application
