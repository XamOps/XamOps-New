package tools

var opsSpecs = []Spec{
	{
		Name: "get_unified_health", Group: "ops", PathTemplate: "/api/xamops/dashboard/unified/health",
		Description: "Get the cross-cloud unified health summary (status counts per cloud and service). Use it as the first look at overall estate health.",
	},
	{
		Name: "list_cloudguard_alerts", Group: "ops", PathTemplate: "/api/xamops/cloudguard/alerts",
		Description: "List active CloudGuard alerts (guardrail and operational findings) for one account. " + acctNote,
		Args:        []Arg{account(true)},
	},
	{
		Name: "list_xampulse_accounts", Group: "ops", PathTemplate: "/api/xamops/xampulse/accounts",
		Description: "List accounts onboarded to XamPulse monitoring with their numeric ids. The xampulse tools (get_xampulse_health_score, list_incidents, list_alert_rules) take this numeric id, not the AWS account number.",
	},
	{
		Name: "get_xampulse_health_score", Group: "ops", PathTemplate: "/api/xamops/xampulse/health-score",
		Description: "Get the XamPulse health score and its contributing signals for one monitored account. " + pulseNote,
		Args:        []Arg{account(true)},
	},
	{
		Name: "list_incidents", Group: "ops", PathTemplate: "/api/xamops/xampulse/alerts/incidents",
		Description: "List XamPulse alert incidents for one or more monitored accounts, paged, optionally filtered by state. Use it for on-call triage. " +
			"accountIds are numeric XamPulse ids from list_xampulse_accounts.",
		Args: []Arg{accountIDs("Numeric XamPulse account ids."), str("state", `^[A-Za-z_]{1,30}$`, "Incident state filter, e.g. OPEN.", false), page(), size()},
	},
	{
		Name: "get_incident", Group: "ops", PathTemplate: "/api/xamops/xampulse/alerts/incidents/{id}",
		Description: "Get one XamPulse incident with its timeline and affected resources. Take the id from list_incidents.",
		Args:        []Arg{{Name: "id", Kind: KindString, In: InPath, Required: true, Pattern: patID, Desc: "Incident id."}},
	},
	{
		Name: "list_alert_rules", Group: "ops", PathTemplate: "/api/xamops/xampulse/alerts/rules",
		Description: "List the XamPulse alert rules configured for the given monitored accounts. accountIds are numeric XamPulse ids from list_xampulse_accounts.",
		Args:        []Arg{accountIDs("Numeric XamPulse account ids.")},
	},
	{
		Name: "list_k8s_clusters", Group: "ops", PathTemplate: "/api/xamops/k8s/clusters",
		Description: "List Kubernetes (EKS) clusters across the given AWS accounts with version, status and node counts. Use it to find cluster names for the other k8s and EKS tools.",
		Args:        []Arg{accountIDs("AWS account numbers.")},
	},
	{
		Name: "get_k8s_cluster", Group: "ops", PathTemplate: "/api/xamops/k8s/{cluster}/details",
		Description: "Get the detail of one Kubernetes cluster (version, endpoint status, networking, addons). " + acctNote,
		Args:        []Arg{cluster(), account(true)},
	},
	{
		Name: "list_k8s_nodes", Group: "ops", PathTemplate: "/api/xamops/k8s/clusters/{cluster}/nodes",
		Description: "List the nodes of one Kubernetes cluster with capacity, usage and conditions. " + acctNote,
		Args:        []Arg{cluster(), account(true)},
	},
	{
		Name: "get_k8s_nodegroup_scaling", Group: "ops", PathTemplate: "/api/xamops/k8s/clusters/{cluster}/nodegroup-scaling",
		Description: "Get node group min/max/desired sizes and recent scaling for one cluster. " + acctNote,
		Args:        []Arg{cluster(), account(true)},
	},
	{
		Name: "get_eks_dashboard", Group: "ops", PathTemplate: "/api/xamops/eks/{cluster}/dashboard",
		Description: "Get the EKS dashboard for one cluster (workload, node and cost overview). " + acctNote,
		Args:        []Arg{cluster(), account(true), region(true)},
	},
	{
		Name: "get_autoscaler_dashboard", Group: "ops", PathTemplate: "/api/eks/autoscaling/{cluster}",
		Description: "Get the XamOps autoscaler dashboard for one cluster (agent status, savings, scaling summary). " + acctNote,
		Args:        []Arg{cluster(), account(true)},
	},
	{
		Name: "get_workload_rightsizing", Group: "ops", PathTemplate: "/api/eks/autoscaling/{cluster}/rightsizing",
		Description: "Get workload rightsizing recommendations (CPU/memory requests and limits) for one cluster. " + acctNote,
		Args:        []Arg{cluster(), account(true)},
	},
	{
		Name: "get_consolidation_plan", Group: "ops", PathTemplate: "/api/eks/autoscaling/{cluster}/consolidation-plan",
		Description: "Get the current node consolidation plan for one cluster (which nodes could be drained and the expected saving). " + acctNote,
		Args:        []Arg{cluster(), account(true)},
	},
	{
		Name: "get_consolidation_runs", Group: "ops", PathTemplate: "/api/eks/autoscaling/{cluster}/consolidation-runs",
		Description: "Get the history of node consolidation runs for one cluster. " + acctNote,
		Args:        []Arg{cluster(), account(true)},
	},
	{
		Name: "get_node_fleet", Group: "ops", PathTemplate: "/api/eks/autoscaling/{cluster}/node-fleet",
		Description: "Get the node fleet of one cluster by instance type and purchase option (on-demand or spot). " + acctNote,
		Args:        []Arg{cluster(), account(true)},
	},
	{
		Name: "get_spot_interruptions", Group: "ops", PathTemplate: "/api/eks/autoscaling/{cluster}/spot-interruptions",
		Description: "List spot interruption events for one cluster over the last days. Use it to judge spot stability. " + acctNote,
		Args:        []Arg{cluster(), account(true), num("days", 365, "Look-back window in days."), num("limit", 500, "Maximum events.")},
	},
	{
		Name: "get_scaling_activity", Group: "ops", PathTemplate: "/api/eks/automation/activity/{cluster}",
		Description: "List automation and scaling activity for one cluster (what the autoscaler changed and why), cursor-paged and filterable. " +
			"Pass the cursor from a previous result to continue. " + acctNote,
		Args: []Arg{
			cluster(), account(true), region(true),
			str("feature", patToken, "Automation feature filter.", false),
			str("result", patToken, "Result filter, e.g. success or failed.", false),
			str("q", "", "Free-text search.", false),
			str("namespace", patName, "Kubernetes namespace.", false),
			str("kind", patToken, "Workload kind, e.g. Deployment.", false),
			str("name", patName, "Workload name.", false),
			str("from", "", "Start of the time range (as shown in results).", false),
			str("to", "", "End of the time range.", false),
			num("limit", 200, "Maximum entries."),
			str("cursor", "", "Cursor from a previous result.", false),
		},
	},
	{
		Name: "get_hpa_history", Group: "ops", PathTemplate: "/api/eks/automation/hpa/{cluster}/history",
		Description: "Get horizontal pod autoscaler scaling history for one cluster. window and hpas are required by the gateway (1 to 20 HPAs). " + acctNote,
		Args: []Arg{
			cluster(), account(true), region(true),
			{Name: "window", Kind: KindString, In: InQuery, Required: true, Pattern: `^[0-9]{2,3}h$`, Enum: []string{"24h", "72h", "168h"}, Desc: "History window."},
			{Name: "hpas", Kind: KindCSV, In: InQuery, Required: true, Pattern: patName, Desc: "HPAs as namespace/name, 1 to 20."},
		},
	},
	{
		Name: "get_vertical_recommendations", Group: "ops", PathTemplate: "/api/eks/automation/vertical/{cluster}",
		Description: "Get vertical pod autoscaling recommendations for one cluster. " + acctNote,
		Args:        []Arg{cluster(), account(true), region(true)},
	},
}
