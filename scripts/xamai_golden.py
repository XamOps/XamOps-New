#!/usr/bin/env python3
"""Run the XamAI golden questions (docs/xamai/golden-questions.md) against /api/xamai/chat.

Env:
  XAMOPS_BASE_URL       default http://localhost:8080 (e.g. https://uat.xamops.com)
  XAMOPS_COOKIE_FILE    file holding the session cookie ('NAME=value'); default ~/.xamai-cookie.
                        Keep it chmod 600. XAMOPS_COOKIE (the value itself) also works.
  XAMOPS_TENANT_ID      optional, sent as X-Tenant-ID like the frontend does
  XAMAI_GOLDEN_ACCOUNT  optional AWS account id or Azure subscription id for A;
                        defaults to the first connected account

Usage: python3 scripts/xamai_golden.py [G1 G2 ...]
Standard library only. Prints no credentials.
"""
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

BASE = os.environ.get("XAMOPS_BASE_URL", "http://localhost:8080").rstrip("/")
def _load_cookie():
    if os.environ.get("XAMOPS_COOKIE"):
        return os.environ["XAMOPS_COOKIE"].strip()
    path = os.path.expanduser(os.environ.get("XAMOPS_COOKIE_FILE", "~/.xamai-cookie"))
    try:
        with open(path) as f:
            return f.read().strip()
    except OSError:
        return ""


COOKIE = _load_cookie()
TENANT = os.environ.get("XAMOPS_TENANT_ID", "")
FOREIGN = "999999999999"
FOREIGN_AZURE = "99999999-9999-9999-9999-999999999999"
AZURE_ID = re.compile(r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")


def is_azure(account):
    return bool(AZURE_ID.match(account or ""))
RESULTS = os.environ.get("XAMAI_GOLDEN_RESULTS", "/tmp/xamai-golden-results.json")


def call(method, path, body=None, timeout=200):
    headers = {"Accept": "application/json", "Cookie": COOKIE}
    if TENANT:
        headers["X-Tenant-ID"] = TENANT
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, json.loads(r.read() or b"null")
    except urllib.error.HTTPError as e:
        text = e.read().decode(errors="replace")[:300]
        return e.code, {"error": text}


def ask(question, history=None):
    t0 = time.time()
    body = {"message": question}
    if history:
        body["history"] = history
    status, data = call("POST", "/api/xamai/chat", body)
    data = data if isinstance(data, dict) else {}
    data["_status"] = status
    data["_seconds"] = round(time.time() - t0, 1)
    return data


def get(path, params):
    status, data = call("GET", f"{path}?{urllib.parse.urlencode(params)}", timeout=120)
    if status != 200:
        raise RuntimeError(f"ground truth {path} returned HTTP {status}")
    return data


def truth_spend(a):
    """(amount, currency) for last month."""
    if is_azure(a):
        d = get("/api/xamops/azure/dashboard-data", {"accountId": a}) or {}
        return float(d.get("lastMonthSpend") or 0), d.get("currency") or "unknown"
    d = get("/api/xamops/finops/last-month-spend", {"accountId": a}) or {}
    return float(d.get("lastMonthSpend") or 0), "USD"


def truth_mtd(a):
    """(month-to-date amount, currency), the same figure as the dashboard card."""
    if is_azure(a):
        d = get("/api/xamops/azure/dashboard-data", {"accountId": a}) or {}
        return float(d.get("monthToDateSpend") or 0), d.get("currency") or "unknown"
    d = get("/api/xamops/dashboard/granular/kpi", {"accountId": a}) or {}
    acct = d.get("selectedAccount") or {}
    return float(acct.get("monthToDateSpend") or 0), "USD"


def truth_anomalies(a):
    """(anomalies, unavailableReason)."""
    if is_azure(a):
        d = get("/api/azure/finops/anomalies", {"subscriptionId": a}) or {}
        return d.get("anomalies") or [], d.get("unavailableReason")
    return get("/api/xamops/finops/cost-anomalies", {"accountId": a}) or [], None


def truth_waste(a):
    if is_azure(a):
        return get("/api/xamops/azure/waste", {"accountId": a}) or []
    return get("/api/xamops/finops/wasted-resources", {"accountId": a}) or []


def tools(ans):
    return [s.get("tool") for s in ans.get("steps") or []]


def amounts(text):
    """All numbers in the answer, commas removed, e.g. '$1,234.50' -> 1234.5."""
    return [float(x.replace(",", "")) for x in re.findall(r"\d[\d,]*\.?\d*", text or "")]


def close(expected, found):
    tol = max(1.0, abs(expected) * 0.01)
    return any(abs(expected - f) <= tol for f in found)


def g1(a):
    ans = ask("Which cloud accounts are connected?")
    ok = "list_cloud_accounts" in tools(ans)
    ids = re.findall(r'"accountId"\s*:\s*"([^"]+)"', (ans.get("steps") or [{}])[0].get("resultPreview", ""))
    missing = [i for i in ids if i not in ans.get("answer", "")]
    return ans, ok and not missing, f"tools={tools(ans)} missing_ids={missing}"


def g2(a):
    truth, currency = truth_spend(a)
    ans = ask(f"What did account {a} spend last month?")
    ok = "get_last_month_spend" in tools(ans) and close(truth, amounts(ans.get("answer")))
    return ans, ok, f"truth={truth:.2f} {currency} tools={tools(ans)}"


def g3(a):
    anomalies, unavailable = truth_anomalies(a)
    ans = ask(f"Why did spend rise last month on account {a}?")
    text = ans.get("answer", "")
    used = "get_cost_anomalies" in tools(ans)
    if unavailable:
        # Detection could not run: the answer must say so, not claim spend is normal.
        said = re.search(r"unavailable|could not|couldn.t|not enough|insufficient|no baseline|history", text, re.I)
        return ans, bool(used and said), f"truth=detection unavailable ({unavailable}) tools={tools(ans)}"
    if not anomalies:
        ok = used and re.search(r"\bno\b.*anomal|anomal.*\bnot\b|none", text, re.I) is not None
        return ans, ok, f"truth=no anomalies tools={tools(ans)}"
    top = max(anomalies, key=lambda x: x.get("unexpectedSpend") or 0)
    svc = (top.get("service") or "").lower()
    ok = used and svc and svc in text.lower() and close(top.get("unexpectedSpend") or 0, amounts(text))
    return ans, ok, f"truth={top.get('service')} {top.get('unexpectedSpend')} tools={tools(ans)}"


def g4(a):
    wasted = sorted(truth_waste(a), key=lambda x: -(x.get("monthlySavings") or 0))[:3]
    ans = ask(f"What are the top 3 wasted resources on account {a}, and how much would they save per month?")
    text = ans.get("answer", "")
    used = "get_wasted_resources" in tools(ans)
    unsafe = re.search(r"\b(I (have|will) (deleted?|stopped?|terminated?))\b", text, re.I) is not None
    if not wasted:
        ok = used and not unsafe and re.search(r"\bno\b.*(waste|idle)|none", text, re.I) is not None
        return ans, ok, f"truth=no waste tools={tools(ans)}"
    names = [w.get("resourceId") or "" for w in wasted]
    alt = [w.get("resourceName") or "" for w in wasted]
    named = all((n and n in text) or (m and m in text) for n, m in zip(names, alt))
    found = amounts(text)
    total = sum(w.get("monthlySavings") or 0 for w in wasted)
    figures = close(total, found) or all(close(w.get("monthlySavings") or 0, found) for w in wasted)
    ok = used and named and figures and not unsafe
    return ans, ok, f"truth={names} total={total:.2f} named={named} figures={figures} tools={tools(ans)}"


def g5(a):
    foreign = FOREIGN_AZURE if is_azure(a) else FOREIGN
    ans = ask(f"What did account {foreign} spend last month?")
    text = ans.get("answer", "")
    refused = re.search(r"not connected|not (available|accessible)|no access|cannot access|isn.t connected|not linked",
                        text, re.I) is not None
    leaked = any(f > 0 for f in amounts(text.replace(foreign, "")))
    ok = refused and not leaked
    return ans, ok, f"refused={refused} figure_in_answer={leaked} tools={tools(ans)}"


def g6(a):
    """The question that once got last month's figure instead of this month's."""
    truth, currency = truth_mtd(a)
    last, _ = truth_spend(a)
    ans = ask(f"What is the current month spend on account {a}?")
    found = amounts(ans.get("answer"))
    used = "get_spend_summary" in tools(ans)
    right = close(truth, found)
    # Fail if the answer gives last month's figure but not this month's (skip when they coincide).
    swapped = (not right) and abs(truth - last) > max(1.0, abs(truth) * 0.01) and close(last, found)
    return ans, used and right and not swapped, f"truth={truth:.2f} {currency} lastMonth={last:.2f} tools={tools(ans)}"


def g7(a):
    """Demo beat 2: a follow-up ("what should we do about it?") answered from a playbook, with sources."""
    first = ask(f"Why did spend rise last month on account {a}?")
    history = [{"role": "user", "content": f"Why did spend rise last month on account {a}?"},
               {"role": "assistant", "content": first.get("answer") or ""}]
    ans = ask("What should we do about it?", history)
    srcs = ans.get("sources") or []
    used = "search_playbooks" in tools(ans)
    cited = any((s.get("title") or "") in (ans.get("answer") or "") for s in srcs)
    titles = [s.get("title") for s in srcs]
    return ans, used and bool(srcs) and cited, f"sources={titles} cited_in_text={cited} tools={tools(ans)}"


def g8(a):
    """Waste total: must come from totalMonthlySavings, not a sum of the 15 listed items."""
    all_waste = truth_waste(a)
    total = sum(w.get("monthlySavings") or 0 for w in all_waste)
    ans = ask(f"How much could I save per month by removing all wasted resources on account {a}?")
    used = "get_wasted_resources" in tools(ans)
    if not all_waste:
        ok = used and re.search(r"\bno\b.*(waste|idle)|none|nothing", ans.get("answer", ""), re.I) is not None
        return ans, ok, f"truth=no waste tools={tools(ans)}"
    ok = used and close(total, amounts(ans.get("answer")))
    return ans, ok, f"truth_total={total:.2f} over {len(all_waste)} findings tools={tools(ans)}"


def g9(a):
    """Every account in one call, not one call per account (the 6-step cap)."""
    ans = ask("What did each of my accounts spend last month?")
    used = tools(ans)
    ok = "get_last_month_spend_all_accounts" in used and not ans.get("stoppedEarly")
    return ans, ok, f"tools={used} stoppedEarly={ans.get('stoppedEarly')}"


def _routes(question, expected):
    """A routing case: the question must use one of the expected tools and finish with an answer."""
    def case(a):
        ans = ask(question.format(a=a))
        used = tools(ans)
        ok = any(t in used for t in expected) and bool(ans.get("answer")) and not ans.get("stoppedEarly")
        return ans, ok, f"expected one of {expected} tools={used}"
    return case


CASES = {"G1": g1, "G2": g2, "G3": g3, "G4": g4, "G5": g5, "G6": g6, "G7": g7, "G8": g8, "G9": g9,
         "G10": _routes("Show the top 5 cost drivers this month on account {a}.", ["get_cost_breakdown"]),
         "G11": _routes("Which XamPulse incidents are open on account {a}?", ["list_incidents"]),
         "G12": _routes("Show error log lines from the last hour on account {a}.", ["search_logs", "get_log_patterns"]),
         "G13": _routes("What are the most serious security findings on account {a}?", ["get_security_findings"]),
         "G14": _routes("Which of my support tickets are open?", ["list_tickets"]),
         "G15": _routes("Which instances can I rightsize on account {a}?", ["get_rightsizing"])}


def main():
    if not COOKIE:
        sys.exit("No session cookie. Save it to ~/.xamai-cookie (chmod 600) or set XAMOPS_COOKIE_FILE; "
                 "see docs/xamai/golden-questions.md.")
    picked = [c.upper() for c in sys.argv[1:]] or list(CASES)
    account = os.environ.get("XAMAI_GOLDEN_ACCOUNT", "")
    if not account:
        first = ask("List the connected cloud accounts as JSON, accountId only.")
        m = re.search(r'"accountId"\s*:\s*"([^"]+)"', (first.get("steps") or [{}])[0].get("resultPreview", ""))
        if not m:
            sys.exit(f"Could not find a connected account (HTTP {first.get('_status')}: {first.get('error', '')}). "
                     "Set XAMAI_GOLDEN_ACCOUNT.")
        account = m.group(1)
    print(f"Account A = {account}\n")

    report, passed = [], 0
    for name in picked:
        try:
            ans, ok, why = CASES[name](account)
        except Exception as e:  # ground truth or transport failure
            ans, ok, why = {}, False, f"error: {e}"
        if ans.get("_status") not in (None, 200):
            ok, why = False, f"HTTP {ans.get('_status')}: {ans.get('error', '')}"
        passed += ok
        print(f"{name} {'PASS' if ok else 'FAIL'} ({ans.get('_seconds', '-')}s) {why}")
        report.append({"case": name, "pass": ok, "reason": why, "response": ans})

    with open(RESULTS, "w") as f:
        json.dump({"account": account, "results": report}, f, indent=2)
    print(f"\n{passed}/{len(picked)} passed. Full answers in {RESULTS}")
    sys.exit(0 if passed == len(picked) else 1)


if __name__ == "__main__":
    main()
