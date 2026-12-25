package tools

const secNote = " accountId is the AWS account number; omit it to cover all accounts you can see."

func sev() Arg {
	return str("severity", `^[A-Za-z_]{1,20}$`, "Severity filter, e.g. CRITICAL, HIGH, MEDIUM, LOW.", false)
}

var secopsSpecs = []Spec{
	{
		Name: "get_security_summary", Group: "secops", PathTemplate: "/api/xamsecure/summary",
		Description: "Get the XamSecure security summary (counts of issues, vulnerabilities, threats by severity). Start here for a security overview." + secNote,
		Args:        []Arg{account(false)},
	},
	{
		Name: "list_security_issues", Group: "secops", PathTemplate: "/api/xamsecure/issues",
		Description: "List security issues grouped by check, optionally by severity. Take a check from here for get_security_issue_detail." + secNote,
		Args:        []Arg{account(false), sev()},
	},
	{
		Name: "get_security_issue_detail", Group: "secops", PathTemplate: "/api/xamsecure/issues/detail",
		Description: "Get the affected resources and remediation of one security check returned by list_security_issues." + secNote,
		Args:        []Arg{account(false), str("check", "", "Check identifier from list_security_issues.", true)},
	},
	{
		Name: "list_posture_findings", Group: "secops", PathTemplate: "/api/xamsecure/posture",
		Description: "List cloud posture (misconfiguration) findings, paged, optionally by severity." + secNote,
		Args:        []Arg{account(false), sev(), page(), size()},
	},
	{
		Name: "list_vulnerabilities", Group: "secops", PathTemplate: "/api/xamsecure/vulnerabilities",
		Description: "List vulnerabilities (CVEs on images, hosts and packages), paged, optionally by severity." + secNote,
		Args:        []Arg{account(false), sev(), page(), size()},
	},
	{
		Name: "get_vulnerability_dashboard", Group: "secops", PathTemplate: "/api/xamsecure/vulnerabilities/dashboard",
		Description: "Get the vulnerability dashboard (totals, severity split, top affected assets, fixable share)." + secNote,
		Args:        []Arg{account(false)},
	},
	{
		Name: "list_threats", Group: "secops", PathTemplate: "/api/xamsecure/threats",
		Description: "List detected runtime threats, paged, optionally by severity." + secNote,
		Args:        []Arg{account(false), sev(), page(), size()},
	},
	{
		Name: "get_threat_overview", Group: "secops", PathTemplate: "/api/xamsecure/threats/overview",
		Description: "Get the threat overview (trend, top categories) over the last days." + secNote,
		Args:        []Arg{account(false), num("days", 365, "Look-back window in days (server default 7).")},
	},
	{
		Name: "get_compliance_overview", Group: "secops", PathTemplate: "/api/xamsecure/compliance",
		Description: "Get the compliance overview per framework (pass/fail counts and score)." + secNote,
		Args:        []Arg{account(false)},
	},
	{
		Name: "get_attack_surface", Group: "secops", PathTemplate: "/api/xamsecure/attack-surface",
		Description: "Get the attack surface (internet-exposed assets and exposure paths)." + secNote,
		Args:        []Arg{account(false)},
	},
	{
		Name: "list_identity_risks", Group: "secops", PathTemplate: "/api/xamsecure/identities",
		Description: "List risky identities (over-privileged users and roles, stale keys, missing MFA)." + secNote,
		Args:        []Arg{account(false)},
	},
	{
		Name: "get_security_sync_status", Group: "secops", PathTemplate: "/api/xamsecure/sync-status",
		Description: "Get when security data was last synced from the scanner. Use it to judge how fresh the other secops results are.",
	},
	{
		Name: "list_aws_security_findings", Group: "secops", PathTemplate: "/api/xamops/security/findings",
		Description: "List AWS-native security findings (Security Hub, GuardDuty and similar) of one account. " + acctNote,
		Args:        []Arg{account(true)},
	},
	{
		Name: "get_compliance_report", Group: "secops", PathTemplate: "/api/xamops/compliance/report",
		Description: "Get the compliance report of one account with a score trend over the last trendDays. " + acctNote,
		Args:        []Arg{account(true), num("trendDays", 365, "Days of score trend to include.")},
	},
	{
		Name: "get_kubescape_findings", Group: "secops", PathTemplate: "/api/xamops/k8s/security/kubescape",
		Description: "Get Kubescape security scan findings for one Kubernetes cluster. accountId is the numeric account id from list_xampulse_accounts, not the AWS account number. clusterName comes from list_k8s_clusters.",
		Args:        []Arg{account(true), str("clusterName", patCluster, "EKS cluster name.", true)},
	},
}
