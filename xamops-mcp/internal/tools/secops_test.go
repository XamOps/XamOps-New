package tools

import "testing"

var secopsCases = []toolCase{
	{"get_security_summary", nil, "/api/xamsecure/summary", ""},
	{"list_security_issues", map[string]any{"accountId": a12, "severity": "HIGH"}, "/api/xamsecure/issues", "accountId=" + a12 + "&severity=HIGH"},
	{"get_security_issue_detail", map[string]any{"check": "s3-public-bucket"}, "/api/xamsecure/issues/detail", "check=s3-public-bucket"},
	{"list_posture_findings", map[string]any{"accountId": a12, "severity": "CRITICAL", "page": 2, "size": 100}, "/api/xamsecure/posture", "accountId=" + a12 + "&page=2&severity=CRITICAL&size=100"},
	{"list_vulnerabilities", map[string]any{"size": 10}, "/api/xamsecure/vulnerabilities", "size=10"},
	{"get_vulnerability_dashboard", map[string]any{"accountId": a12}, "/api/xamsecure/vulnerabilities/dashboard", "accountId=" + a12},
	{"list_threats", map[string]any{"severity": "LOW", "page": 0}, "/api/xamsecure/threats", "page=0&severity=LOW"},
	{"get_threat_overview", map[string]any{"days": 14}, "/api/xamsecure/threats/overview", "days=14"},
	{"get_compliance_overview", nil, "/api/xamsecure/compliance", ""},
	{"get_attack_surface", map[string]any{"accountId": a12}, "/api/xamsecure/attack-surface", "accountId=" + a12},
	{"list_identity_risks", nil, "/api/xamsecure/identities", ""},
	{"get_security_sync_status", nil, "/api/xamsecure/sync-status", ""},
	{"list_aws_security_findings", map[string]any{"accountId": a12}, "/api/xamops/security/findings", "accountId=" + a12},
	{"get_compliance_report", map[string]any{"accountId": a12, "trendDays": 30}, "/api/xamops/compliance/report", "accountId=" + a12 + "&trendDays=30"},
	{"get_kubescape_findings", map[string]any{"accountId": "42", "clusterName": clu}, "/api/xamops/k8s/security/kubescape", "accountId=42&clusterName=prod-eks"},
}

func TestSecopsTools(t *testing.T) { runCases(t, "secops", secopsCases) }

func TestSecopsValidationNeverReachesGateway(t *testing.T) {
	e := newEnv(t, []string{"secops"}, nil, 200, `{}`)
	bad := []struct {
		tool string
		args map[string]any
	}{
		{"get_security_issue_detail", nil},                            // check missing
		{"list_posture_findings", map[string]any{"size": 101}},        // size cap
		{"list_vulnerabilities", map[string]any{"accountId": "x"}},    // pattern
		{"list_threats", map[string]any{"severity": "HIGH; DROP"}},    // severity pattern
		{"get_kubescape_findings", map[string]any{"accountId": "42"}}, // clusterName missing
		{"get_kubescape_findings", map[string]any{"accountId": "42", "clusterName": "a b"}},
		{"get_compliance_report", map[string]any{}},          // accountId required
		{"get_threat_overview", map[string]any{"days": "7"}}, // type
	}
	for _, b := range bad {
		if res := e.call(b.tool, b.args); !res.IsError {
			t.Errorf("%s %v: expected IsError", b.tool, b.args)
		}
	}
	if n := len(e.requests()); n != 0 {
		t.Errorf("gateway was called %d times", n)
	}
}
