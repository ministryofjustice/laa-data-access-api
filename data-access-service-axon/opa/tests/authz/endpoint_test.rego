package authz

import rego.v1

test_app_may_call_operation_listed_for_its_role if {
	allow with input as {
		"operation_id": "makeDecision",
		"calling_app": "CIVIL_DECIDE",
		"scopes": ["access_as_user"],
		"office_codes": [],
	}
}

test_app_may_not_call_operation_listed_only_for_another_app if {
	not allow with input as {
		"operation_id": "makeDecision",
		"calling_app": "CIVIL_MANAGE",
		"scopes": ["access_as_user"],
		"office_codes": [],
	}
}

test_unlisted_operation_is_denied if {
	not allow with input as {
		"operation_id": "someNewOperation",
		"calling_app": "CIVIL_DECIDE",
		"scopes": ["access_as_user"],
		"office_codes": [],
	}
}

test_unrestricted_operation_is_allowed_for_any_app if {
	allow with input as {
		"operation_id": "getSdsHealth",
		"calling_app": "CIVIL_MANAGE",
		"scopes": ["access_as_user"],
		"office_codes": [],
	}
}

test_unknown_app_is_denied if {
	not allow with input as {
		"operation_id": "makeDecision",
		"calling_app": "SOMEONE_ELSE",
		"scopes": ["access_as_user"],
		"office_codes": [],
	}
}

test_unrecognised_scope_is_denied if {
	not allow with input as {
		"operation_id": "makeDecision",
		"calling_app": "CIVIL_DECIDE",
		"scopes": ["something_else"],
		"office_codes": [],
	}
}

test_provider_scope_with_office_codes_is_allowed if {
	allow with input as {
		"operation_id": "createApplication",
		"calling_app": "CIVIL_APPLY",
		"scopes": ["access_as_provider"],
		"office_codes": ["1A001B"],
	}
}

test_provider_scope_without_office_codes_is_denied if {
	not allow with input as {
		"operation_id": "createApplication",
		"calling_app": "CIVIL_APPLY",
		"scopes": ["access_as_provider"],
		"office_codes": [],
	}
}

test_user_scope_does_not_need_office_codes if {
	allow with input as {
		"operation_id": "createApplication",
		"calling_app": "CIVIL_APPLY",
		"scopes": ["access_as_user"],
		"office_codes": [],
	}
}

test_token_with_both_scopes_is_allowed_by_the_scope_that_permits_it if {
	allow with input as {
		"operation_id": "createApplication",
		"calling_app": "CIVIL_APPLY",
		"scopes": ["access_as_provider", "access_as_user"],
		"office_codes": [],
	}
}
