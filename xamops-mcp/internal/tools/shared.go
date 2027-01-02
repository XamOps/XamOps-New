package tools

const (
	patAccount = `^\d{1,12}$`
	patCluster = `^[A-Za-z0-9][A-Za-z0-9_-]{0,99}$`
	patRegion  = `^[a-z]{2}(-[a-z]+)+-\d{1,2}$`
	patName    = `^[A-Za-z0-9][A-Za-z0-9._:/-]{0,199}$`
	patToken   = `^[A-Za-z0-9_.-]{1,64}$`
	patID      = `^[A-Za-z0-9_][A-Za-z0-9._-]{0,99}$`
	patResID   = `^[A-Za-z0-9][^\x00-\x1f\x7f]{0,299}$`
)

const acctNote = "accountId is the AWS account number (1-12 digits) as shown by list_cloud_accounts."
const pulseNote = "accountId here is the numeric XamPulse account id from list_xampulse_accounts, not the AWS account number."

func account(required bool) Arg {
	return Arg{Name: "accountId", Kind: KindString, In: InQuery, Required: required, Pattern: patAccount,
		Desc: "AWS account number (1-12 digits)."}
}

func accountIDs(desc string) Arg {
	return Arg{Name: "accountIds", Kind: KindCSV, In: InQuery, Required: true, Pattern: patAccount, Desc: desc}
}

func cluster() Arg {
	return Arg{Name: "cluster", Kind: KindString, In: InPath, Required: true, Pattern: patCluster,
		Desc: "EKS cluster name."}
}

func region(required bool) Arg {
	return Arg{Name: "region", Kind: KindString, In: InQuery, Required: required, Pattern: patRegion,
		Desc: "AWS region, e.g. us-east-1."}
}

func page() Arg {
	return Arg{Name: "page", Kind: KindInt, In: InQuery, Desc: "Zero-based page number (server default 0)."}
}

func size() Arg {
	return Arg{Name: "size", Kind: KindInt, In: InQuery, Max: 100, Desc: "Page size, at most 100 (server default 50)."}
}

func str(name, pattern, desc string, required bool) Arg {
	return Arg{Name: name, Kind: KindString, In: InQuery, Required: required, Pattern: pattern, Desc: desc}
}

func num(name string, max int, desc string) Arg {
	return Arg{Name: name, Kind: KindInt, In: InQuery, Max: max, Desc: desc}
}

func date(name string, required bool, desc string) Arg {
	return Arg{Name: name, Kind: KindDate, In: InQuery, Required: required, Desc: desc}
}

var sharedSpecs = []Spec{
	{
		Name: "list_cloud_accounts", Group: "shared", PathTemplate: "/api/xamops/account-manager/accounts",
		Description: "List the cloud accounts the signed-in user can see (name, AWS account number, provider, region, status). " +
			"Use it first to find the accountId that most other tools need. " + acctNote + " Secrets such as externalId are removed.",
	},
	{
		Name: "get_account_permission_status", Group: "shared", PathTemplate: "/api/xamops/account-health/permissions",
		Description: "Report which XamOps features have IAM permission gaps per connected account. Use it when a tool returns " +
			"empty or denied data and you suspect the connected role lacks permissions. Optionally filter by accounts and feature.",
		Args: []Arg{
			{Name: "accountIds", Kind: KindCSV, In: InQuery, Pattern: patAccount, Desc: "Filter by AWS account numbers."},
			str("feature", patToken, "Filter by feature key.", false),
		},
	},
	{
		Name: "list_resources", Group: "shared", PathTemplate: "/api/xamops/cloudlist/all",
		Description: "List cloud resources (inventory) of one account, paged. Returns resource id, service, type, region and tags. " +
			"Use it to discover resource ids before get_resource. " + acctNote,
		Args: []Arg{account(true), page(), size()},
	},
	{
		Name: "get_resource", Group: "shared", PathTemplate: "/api/xamops/cloudlist/resource/{service}/{resourceId}",
		Description: "Get the live detail of one AWS resource. Only EC2 Instance, RDS Instance, S3 Bucket and EBS Volume are supported; other types return a server error. Take the resource id from list_resources. " +
			"Known limit: resource ids containing a slash are percent-encoded and may be rejected by the gateway. " + acctNote,
		Args: []Arg{
			account(true),
			{Name: "service", Kind: KindString, In: InPath, Required: true, Pattern: `^[A-Za-z][A-Za-z0-9 ]{0,30}$`, Enum: []string{"EC2 Instance", "RDS Instance", "S3 Bucket", "EBS Volume"}, Desc: "Resource type; the gateway supports only these four."},
			{Name: "resourceId", Kind: KindString, In: InPath, Required: true, Pattern: patResID, Desc: "Resource id from list_resources."},
		},
	},
	{
		Name: "list_registered_services", Group: "shared", PathTemplate: "/eureka/apps", Accept: "application/json",
		Description: "List the XamOps backend services registered in the Eureka service registry with their instance status. " +
			"Use it to check which platform services are up. Best effort: a deployment may block /eureka/.",
	},
}
