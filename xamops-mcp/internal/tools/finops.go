package tools

const patEnumLike = `^[A-Za-z_]{1,40}$`

var finopsSpecs = []Spec{
	{
		Name: "get_cost_summary", Group: "finops", PathTemplate: "/api/xamops/costs/summary",
		Description: "Get the cost summary of one account (month-to-date, last month, daily series) over the last days or a date range. " + acctNote,
		Args:        []Arg{account(true), num("days", 365, "Look-back window in days (server default 30)."), date("startDate", false, "Range start."), date("endDate", false, "Range end.")},
	},
	{
		Name: "get_cost_breakdown", Group: "finops", PathTemplate: "/api/xamops/costs/breakdown",
		Description: "Break cost down by a dimension (for example SERVICE, REGION, LINKED_ACCOUNT) for a date range. Use it to see what drives spend. " + acctNote,
		Args: []Arg{account(true), str("groupBy", patEnumLike, "Dimension to group by, e.g. SERVICE.", true),
			date("startDate", true, "Range start."), date("endDate", true, "Range end."),
			str("tag", patToken, "Optional tag key.", false)},
	},
	{
		Name: "get_cost_trend", Group: "finops", PathTemplate: "/api/xamops/costs/historical-trend",
		Description: "Get the historical daily cost trend of one account, optionally for one service or region. " + acctNote,
		Args: []Arg{account(true), str("serviceName", "", "Service name filter.", false),
			str("regionName", patRegion, "Region filter.", false), num("days", 365, "Look-back window in days (server default 30).")},
	},
	{
		Name: "get_cost_forecast", Group: "finops", PathTemplate: "/api/xamops/forecast/cost",
		Description: "Get the cost forecast of one account for the next periods, optionally for one service or region. " + acctNote,
		Args: []Arg{account(true), str("serviceName", "", "Service name filter.", false),
			str("regionName", patRegion, "Region filter.", false), num("periods", 365, "Number of periods to forecast (server default 30).")},
	},
	{
		Name: "get_forecast_accuracy", Group: "finops", PathTemplate: "/api/xamops/forecast/accuracy",
		Description: "Compare past forecasts with actual cost for one account (forecast accuracy). " + acctNote,
		Args: []Arg{account(true), str("serviceName", "", "Service name filter.", false),
			{Name: "provider", Kind: KindString, In: InQuery, Enum: []string{"AWS"}, Pattern: patEnumLike, Desc: "Cloud provider, only AWS is supported."},
			num("days", 365, "Look-back window in days (server default 90).")},
	},
	{
		Name: "list_budgets", Group: "finops", PathTemplate: "/api/xamops/finops/budgets",
		Description: "List budgets of one account with limit, actualSpend and forecastedSpend. A budget is breached when actual or forecast spend is over the limit. " + acctNote,
		Args:        []Arg{account(true)},
	},
	{
		Name: "list_cost_anomalies", Group: "finops", PathTemplate: "/api/xamops/finops/cost-anomalies",
		Description: "List detected cost anomalies of one account with impact and root-cause hints. " + acctNote,
		Args:        []Arg{account(true)},
	},
	{
		Name: "list_wasted_resources", Group: "finops", PathTemplate: "/api/xamops/finops/wasted-resources",
		Description: "List idle or unused resources of one account (unattached volumes, idle instances and similar) with estimated monthly waste. " + acctNote,
		Args:        []Arg{account(true)},
	},
	{
		Name: "get_tagging_compliance", Group: "finops", PathTemplate: "/api/xamops/finops/tagging-compliance",
		Description: "Get the tagging compliance of one account (share of resources with the required cost-allocation tags). " + acctNote,
		Args:        []Arg{account(true)},
	},
	{
		Name: "get_cost_by_region", Group: "finops", PathTemplate: "/api/xamops/finops/cost-by-region",
		Description: "Get cost per region for one account, optionally for a date range. " + acctNote,
		Args:        []Arg{account(true), date("startDate", false, "Range start."), date("endDate", false, "Range end.")},
	},
	{
		Name: "get_rightsizing_recommendations", Group: "finops", PathTemplate: "/api/xamops/optimization/rightsizing/live",
		Description: "Get live EC2 rightsizing recommendations for one account with estimated savings. " + acctNote,
		Args:        []Arg{account(true)},
	},
	{
		Name: "get_reservation_recommendations", Group: "finops", PathTemplate: "/api/xamops/reservations/recommendations",
		Description: "Get Reserved Instance purchase recommendations for one account. term, paymentOption, lookback and offeringClass use AWS values " +
			"(for example ONE_YEAR, NO_UPFRONT, THIRTY_DAYS, STANDARD); omitted values use the server defaults. " + acctNote,
		Args: []Arg{account(true), str("term", patEnumLike, "ONE_YEAR or THREE_YEARS.", false),
			str("paymentOption", patEnumLike, "NO_UPFRONT, PARTIAL_UPFRONT or ALL_UPFRONT.", false),
			str("lookback", patEnumLike, "SEVEN_DAYS, THIRTY_DAYS or SIXTY_DAYS.", false),
			str("offeringClass", patEnumLike, "STANDARD or CONVERTIBLE.", false)},
	},
	{
		Name: "get_savings_plan_recommendations", Group: "finops", PathTemplate: "/api/xamops/reservations/sp-recommendations",
		Description: "Get Savings Plan purchase recommendations for one account. spType, term, paymentOption and lookback use AWS values " +
			"(for example COMPUTE_SP, ONE_YEAR, NO_UPFRONT, THIRTY_DAYS); omitted values use the server defaults. " + acctNote,
		Args: []Arg{account(true), str("spType", patEnumLike, "Savings Plan type, e.g. COMPUTE_SP.", false),
			str("term", patEnumLike, "ONE_YEAR or THREE_YEARS.", false),
			str("paymentOption", patEnumLike, "NO_UPFRONT, PARTIAL_UPFRONT or ALL_UPFRONT.", false),
			str("lookback", patEnumLike, "SEVEN_DAYS, THIRTY_DAYS or SIXTY_DAYS.", false)},
	},
}
