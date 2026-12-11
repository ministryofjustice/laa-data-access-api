package authz

import rego.v1

# Decides whether a calling application may call an API operation.
#
# Input (built by the service from the validated token, never from request headers):
#   operation_id  OpenAPI operationId of the endpoint being called
#   calling_app   CIVIL_APPLY | CIVIL_DECIDE | CIVIL_MANAGE, resolved from the token's azp claim
#   scopes        delegated scopes in the token (scp)
#   office_codes  office codes from the LAA_ACCOUNTS claim
#
# Data: data.permissions.roles maps a role (app code + access code, for example CM_AAU) to the
# operation ids it may call. data.permissions.unrestricted lists operations any caller may call.

default allow := false

app_codes := {
	"CIVIL_APPLY": "CA",
	"CIVIL_DECIDE": "CD",
	"CIVIL_MANAGE": "CM",
}

access_codes := {
	"access_as_user": "AAU",
	"access_as_provider": "AAP",
}

allow if input.operation_id in data.permissions.unrestricted

allow if {
	some scope in input.scopes
	role := concat("_", [app_codes[input.calling_app], access_codes[scope]])
	input.operation_id in data.permissions.roles[role]
	office_rule_met(scope)
}

# Illustrative attribute rule: a provider token must carry at least one office code.
office_rule_met(scope) if scope != "access_as_provider"

office_rule_met("access_as_provider") if count(input.office_codes) > 0
