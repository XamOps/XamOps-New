package tools

import "testing"

const (
	a12 = "123456789012"
	clu = "prod-eks"
)

var opsCases = []toolCase{
	{"get_unified_health", nil, "/api/xamops/dashboard/unified/health", ""},
	{"list_cloudguard_alerts", map[string]any{"accountId": a12}, "/api/xamops/cloudguard/alerts", "accountId=" + a12},
	{"list_xampulse_accounts", nil, "/api/xamops/xampulse/accounts", ""},
	{"get_xampulse_health_score", map[string]any{"accountId": "42"}, "/api/xamops/xampulse/health-score", "accountId=42"},
	{"list_incidents", map[string]any{"accountIds": "42,43", "state": "OPEN", "page": 0, "size": 20}, "/api/xamops/xampulse/alerts/incidents", "accountIds=42%2C43&page=0&size=20&state=OPEN"},
	{"get_incident", map[string]any{"id": "inc-9"}, "/api/xamops/xampulse/alerts/incidents/inc-9", ""},
	{"list_alert_rules", map[string]any{"accountIds": []any{"42", "43"}}, "/api/xamops/xampulse/alerts/rules", "accountIds=42%2C43"},
	{"list_k8s_clusters", map[string]any{"accountIds": a12}, "/api/xamops/k8s/clusters", "accountIds=" + a12},
	{"get_k8s_cluster", map[string]any{"cluster": clu, "accountId": a12}, "/api/xamops/k8s/prod-eks/details", "accountId=" + a12},
	{"list_k8s_nodes", map[string]any{"cluster": clu, "accountId": a12}, "/api/xamops/k8s/clusters/prod-eks/nodes", "accountId=" + a12},
	{"get_k8s_nodegroup_scaling", map[string]any{"cluster": clu, "accountId": a12}, "/api/xamops/k8s/clusters/prod-eks/nodegroup-scaling", "accountId=" + a12},
	{"get_eks_dashboard", map[string]any{"cluster": clu, "accountId": a12, "region": "us-east-1"}, "/api/xamops/eks/prod-eks/dashboard", "accountId=" + a12 + "&region=us-east-1"},
	{"get_autoscaler_dashboard", map[string]any{"cluster": clu, "accountId": a12}, "/api/eks/autoscaling/prod-eks", "accountId=" + a12},
	{"get_workload_rightsizing", map[string]any{"cluster": clu, "accountId": a12}, "/api/eks/autoscaling/prod-eks/rightsizing", "accountId=" + a12},
	{"get_consolidation_plan", map[string]any{"cluster": clu, "accountId": a12}, "/api/eks/autoscaling/prod-eks/consolidation-plan", "accountId=" + a12},
	{"get_consolidation_runs", map[string]any{"cluster": clu, "accountId": a12}, "/api/eks/autoscaling/prod-eks/consolidation-runs", "accountId=" + a12},
	{"get_node_fleet", map[string]any{"cluster": clu, "accountId": a12}, "/api/eks/autoscaling/prod-eks/node-fleet", "accountId=" + a12},
	{"get_spot_interruptions", map[string]any{"cluster": clu, "accountId": a12, "days": 7, "limit": 50}, "/api/eks/autoscaling/prod-eks/spot-interruptions", "accountId=" + a12 + "&days=7&limit=50"},
	{"get_scaling_activity", map[string]any{"cluster": clu, "accountId": a12, "region": "us-east-1", "feature": "hpa", "result": "failed", "q": "oom kill", "namespace": "payments", "kind": "Deployment", "name": "api", "from": "2025-01-01T00:00:00Z", "to": "2025-01-02T00:00:00Z", "limit": 25, "cursor": "abc=="},
		"/api/eks/automation/activity/prod-eks", "accountId=" + a12 + "&cursor=abc%3D%3D&feature=hpa&from=2025-01-01T00%3A00%3A00Z&kind=Deployment&limit=25&name=api&namespace=payments&q=oom+kill&region=us-east-1&result=failed&to=2025-01-02T00%3A00%3A00Z"},
	{"get_hpa_history", map[string]any{"cluster": clu, "accountId": a12, "region": "us-east-1", "window": "24h", "hpas": "team-b/web,team-b/api"}, "/api/eks/automation/hpa/prod-eks/history", "accountId=" + a12 + "&hpas=team-b%2Fweb%2Cteam-b%2Fapi&region=us-east-1&window=24h"},
	{"get_vertical_recommendations", map[string]any{"cluster": clu, "accountId": a12, "region": "us-east-1"}, "/api/eks/automation/vertical/prod-eks", "accountId=" + a12 + "&region=us-east-1"},
}

func TestOpsTools(t *testing.T) { runCases(t, "ops", opsCases) }

func TestOpsValidationNeverReachesGateway(t *testing.T) {
	e := newEnv(t, []string{"ops"}, nil, 200, `{}`)
	bad := []struct {
		tool string
		args map[string]any
	}{
		{"get_k8s_cluster", map[string]any{"accountId": a12}},                      // cluster missing
		{"get_k8s_cluster", map[string]any{"cluster": "../etc", "accountId": a12}}, // cluster pattern
		{"get_k8s_cluster", map[string]any{"cluster": "a/b", "accountId": a12}},    // slash
		{"get_k8s_cluster", map[string]any{"cluster": "-lead", "accountId": a12}},  // leading dash
		{"get_autoscaler_dashboard", map[string]any{"cluster": clu, "accountId": "1234567890123"}},
		{"get_eks_dashboard", map[string]any{"cluster": clu, "accountId": a12}},                // region missing
		{"get_eks_dashboard", map[string]any{"cluster": clu, "accountId": a12, "region": "x"}}, // region pattern
		{"list_incidents", map[string]any{"accountIds": "42", "size": 500}},                    // size cap
		{"list_incidents", nil},                      // accountIds missing
		{"get_incident", map[string]any{"id": ".."}}, // dot segment
		{"get_spot_interruptions", map[string]any{"cluster": clu, "accountId": a12, "days": -1}},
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

func TestHpaHistoryRequiresWindowAndHpas(t *testing.T) {
	e := newEnv(t, []string{"ops"}, nil, 200, `{}`)
	base := func() map[string]any {
		return map[string]any{"cluster": clu, "accountId": a12, "region": "us-east-1", "window": "24h", "hpas": "team-b/web"}
	}
	for name, mut := range map[string]func(map[string]any){
		"no window":  func(m map[string]any) { delete(m, "window") },
		"no hpas":    func(m map[string]any) { delete(m, "hpas") },
		"bad window": func(m map[string]any) { m["window"] = "7d" },
	} {
		a := base()
		mut(a)
		if res := e.call("get_hpa_history", a); !res.IsError {
			t.Errorf("%s: expected IsError", name)
		}
	}
	if n := len(e.requests()); n != 0 {
		t.Errorf("validation failures reached the gateway: %d requests", n)
	}
}
