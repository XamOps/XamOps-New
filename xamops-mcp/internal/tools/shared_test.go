package tools

import (
	"strings"
	"testing"
)

var sharedCases = []toolCase{
	{"list_cloud_accounts", nil, "/api/xamops/account-manager/accounts", ""},
	{"get_account_permission_status", map[string]any{"accountIds": "123456789012,111", "feature": "cost"}, "/api/xamops/account-health/permissions", "accountIds=123456789012%2C111&feature=cost"},
	{"list_resources", map[string]any{"accountId": "123456789012", "page": 1, "size": 100}, "/api/xamops/cloudlist/all", "accountId=123456789012&page=1&size=100"},
	{"get_resource", map[string]any{"accountId": "123456789012", "service": "EC2 Instance", "resourceId": "i-0abc"}, "/api/xamops/cloudlist/resource/EC2%20Instance/i-0abc", "accountId=123456789012"},
	{"list_registered_services", nil, "/eureka/apps", ""},
}

func TestSharedTools(t *testing.T) { runCases(t, "shared", sharedCases) }

func TestGetResourceEscapesPathParams(t *testing.T) {
	e := newEnv(t, []string{"shared"}, nil, 200, `{}`)
	res := e.call("get_resource", map[string]any{"accountId": "1", "service": "S3 Bucket", "resourceId": "bucket/key?x=1#f"})
	if res.IsError {
		t.Fatalf("error: %s", text(res))
	}
	got := e.requests()[0]
	if got.Path != "/api/xamops/cloudlist/resource/S3%20Bucket/bucket%2Fkey%3Fx=1%23f" || got.RawQuery != "accountId=1" {
		t.Errorf("path=%q query=%q", got.Path, got.RawQuery)
	}
}

func TestRegisteredServicesAcceptHeader(t *testing.T) {
	e := newEnv(t, []string{"shared"}, nil, 200, `{"applications":{}}`)
	e.call("list_registered_services", nil)
	if a := e.requests()[0].Accept; a != "application/json" {
		t.Errorf("accept = %q", a)
	}
}

func TestListCloudAccountsDropsExternalID(t *testing.T) {
	body := `[{"accountId":"123456789012","name":"prod","externalId":"EXT-SECRET-1","roleArn":"arn:aws:iam::1:role/x"}]`
	e := newEnv(t, []string{"shared"}, nil, 200, body)
	res := e.call("list_cloud_accounts", nil)
	out := text(res)
	if strings.Contains(out, "EXT-SECRET-1") || strings.Contains(out, "externalId") {
		t.Errorf("externalId leaked: %s", out)
	}
	if !strings.Contains(out, "prod") {
		t.Errorf("account data missing: %s", out)
	}
}

func TestSharedValidationNeverReachesGateway(t *testing.T) {
	e := newEnv(t, []string{"shared"}, nil, 200, `{}`)
	bad := []struct {
		tool string
		args map[string]any
	}{
		{"list_resources", nil},                                                                 // required accountId missing
		{"list_resources", map[string]any{"accountId": "12ab"}},                                 // pattern
		{"list_resources", map[string]any{"accountId": "1234567890123"}},                        // 13 digits
		{"list_resources", map[string]any{"accountId": "1", "size": 101}},                       // size cap
		{"list_resources", map[string]any{"accountId": "1", "page": "x"}},                       // type
		{"list_resources", map[string]any{"accountId": "1", "forceRefresh": true}},              // unknown arg
		{"get_resource", map[string]any{"accountId": "1", "service": "EC2"}},                    // missing resourceId
		{"get_resource", map[string]any{"accountId": "1", "service": "..", "resourceId": "x"}},  // traversal
		{"get_resource", map[string]any{"accountId": "1", "service": "AMI", "resourceId": "x"}}, // unsupported service (gateway 500)
		{"get_account_permission_status", map[string]any{"accountIds": "1,abc"}},                // csv element
	}
	for _, b := range bad {
		res := e.call(b.tool, b.args)
		if !res.IsError {
			t.Errorf("%s %v: expected IsError", b.tool, b.args)
		}
	}
	if n := len(e.requests()); n != 0 {
		t.Errorf("gateway was called %d times", n)
	}
}
