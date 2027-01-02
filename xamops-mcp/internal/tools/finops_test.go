package tools

import "testing"

var finopsCases = []toolCase{
	{"get_cost_summary", map[string]any{"accountId": a12, "days": 30, "startDate": "2025-01-01", "endDate": "2025-01-31"}, "/api/xamops/costs/summary", "accountId=" + a12 + "&days=30&endDate=2025-01-31&startDate=2025-01-01"},
	{"get_cost_breakdown", map[string]any{"accountId": a12, "groupBy": "SERVICE", "startDate": "2025-01-01", "endDate": "2025-01-31", "tag": "team"}, "/api/xamops/costs/breakdown", "accountId=" + a12 + "&endDate=2025-01-31&groupBy=SERVICE&startDate=2025-01-01&tag=team"},
	{"get_cost_trend", map[string]any{"accountId": a12, "serviceName": "Amazon EC2", "regionName": "us-east-1", "days": 60}, "/api/xamops/costs/historical-trend", "accountId=" + a12 + "&days=60&regionName=us-east-1&serviceName=Amazon+EC2"},
	{"get_cost_forecast", map[string]any{"accountId": a12, "periods": 14}, "/api/xamops/forecast/cost", "accountId=" + a12 + "&periods=14"},
	{"get_forecast_accuracy", map[string]any{"accountId": a12, "provider": "AWS", "days": 90}, "/api/xamops/forecast/accuracy", "accountId=" + a12 + "&days=90&provider=AWS"},
	{"list_budgets", map[string]any{"accountId": a12}, "/api/xamops/finops/budgets", "accountId=" + a12},
	{"list_cost_anomalies", map[string]any{"accountId": a12}, "/api/xamops/finops/cost-anomalies", "accountId=" + a12},
	{"list_wasted_resources", map[string]any{"accountId": a12}, "/api/xamops/finops/wasted-resources", "accountId=" + a12},
	{"get_tagging_compliance", map[string]any{"accountId": a12}, "/api/xamops/finops/tagging-compliance", "accountId=" + a12},
	{"get_cost_by_region", map[string]any{"accountId": a12, "startDate": "2025-02-01", "endDate": "2025-02-28"}, "/api/xamops/finops/cost-by-region", "accountId=" + a12 + "&endDate=2025-02-28&startDate=2025-02-01"},
	{"get_rightsizing_recommendations", map[string]any{"accountId": a12}, "/api/xamops/optimization/rightsizing/live", "accountId=" + a12},
	{"get_reservation_recommendations", map[string]any{"accountId": a12, "term": "ONE_YEAR", "paymentOption": "NO_UPFRONT", "lookback": "THIRTY_DAYS", "offeringClass": "STANDARD"}, "/api/xamops/reservations/recommendations", "accountId=" + a12 + "&lookback=THIRTY_DAYS&offeringClass=STANDARD&paymentOption=NO_UPFRONT&term=ONE_YEAR"},
	{"get_savings_plan_recommendations", map[string]any{"accountId": a12, "spType": "COMPUTE_SP", "term": "THREE_YEARS", "paymentOption": "ALL_UPFRONT", "lookback": "SIXTY_DAYS"}, "/api/xamops/reservations/sp-recommendations", "accountId=" + a12 + "&lookback=SIXTY_DAYS&paymentOption=ALL_UPFRONT&spType=COMPUTE_SP&term=THREE_YEARS"},
}

func TestFinopsTools(t *testing.T) { runCases(t, "finops", finopsCases) }

func TestFinopsValidationNeverReachesGateway(t *testing.T) {
	e := newEnv(t, []string{"finops"}, nil, 200, `{}`)
	ok := map[string]any{"accountId": a12, "groupBy": "SERVICE", "startDate": "2025-01-01", "endDate": "2025-01-31"}
	with := func(k string, v any) map[string]any {
		m := map[string]any{}
		for kk, vv := range ok {
			m[kk] = vv
		}
		m[k] = v
		return m
	}
	bad := []map[string]any{
		with("startDate", "2025-1-1"),
		with("startDate", "2025-13-01"),
		with("endDate", "2025-02-30"),
		with("endDate", "31/01/2025"),
		with("accountId", "abc"),
		with("groupBy", "SERVICE;DROP"),
		with("forceRefresh", true),
		{"accountId": a12, "groupBy": "SERVICE"}, // dates are required
	}
	for _, b := range bad {
		if res := e.call("get_cost_breakdown", b); !res.IsError {
			t.Errorf("%v: expected IsError", b)
		}
	}
	if res := e.call("get_forecast_accuracy", map[string]any{"accountId": a12, "provider": "GCP"}); !res.IsError {
		t.Error("provider enum not enforced")
	}
	if n := len(e.requests()); n != 0 {
		t.Errorf("gateway was called %d times", n)
	}
}
