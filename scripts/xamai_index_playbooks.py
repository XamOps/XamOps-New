#!/usr/bin/env python3
"""Index the XamAI playbooks (docs/xamai/playbooks/*.md) into Azure AI Search.

Each playbook is split into its "## " sections; one search document per section, so a citation points to
the section that answers the question. The index is recreated on every run, so it always matches the files.

Auth: Entra ID token from the Azure CLI (az login). The signed-in user needs "Search Service Contributor"
and "Search Index Data Contributor" on the search service. No keys.

Usage:
  AZURE_SEARCH_ENDPOINT=https://xamai-search-2500448.search.windows.net python3 scripts/xamai_index_playbooks.py
  (optional AZURE_SEARCH_INDEX, default xamai-playbooks; --dry-run prints the sections without uploading)

Standard library only.
"""
import glob
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.request

API = "2024-07-01"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PLAYBOOKS = os.path.join(ROOT, "docs", "xamai", "playbooks")

INDEX_FIELDS = [
    {"name": "id", "type": "Edm.String", "key": True, "filterable": True},
    {"name": "title", "type": "Edm.String", "searchable": True, "analyzer": "en.microsoft"},
    {"name": "section", "type": "Edm.String", "searchable": True, "analyzer": "en.microsoft"},
    {"name": "content", "type": "Edm.String", "searchable": True, "analyzer": "en.microsoft"},
    {"name": "tags", "type": "Edm.String", "searchable": True, "analyzer": "en.microsoft"},
    {"name": "source", "type": "Edm.String", "filterable": True, "searchable": False},
]
# Matches in a title or section heading count for more than matches in body text.
SCORING = [{"name": "headings", "text": {"weights": {"title": 3, "section": 2, "tags": 2, "content": 1}}}]


def slug(text):
    return re.sub(r"[^a-z0-9]+", "-", text.lower()).strip("-")[:60]


def parse(path):
    """Yields one document per '## ' section of a playbook."""
    raw = open(path, encoding="utf-8").read()
    meta = {}
    m = re.match(r"^---\n(.*?)\n---\n", raw, re.S)
    if m:
        for line in m.group(1).splitlines():
            if ":" in line:
                k, v = line.split(":", 1)
                meta[k.strip()] = v.strip()
        raw = raw[m.end():]
    name = os.path.splitext(os.path.basename(path))[0]
    title = meta.get("title") or name
    for part in re.split(r"(?m)^## ", raw)[1:]:
        heading, _, body = part.partition("\n")
        body = body.strip()
        if not body:
            continue
        yield {
            "@search.action": "upload",
            "id": f"{name}--{slug(heading)}",
            "title": title,
            "section": heading.strip(),
            "content": body,
            "tags": meta.get("tags", ""),
            "source": f"docs/xamai/playbooks/{name}.md#{slug(heading)}",
        }


def token():
    out = subprocess.run(
        ["az", "account", "get-access-token", "--resource", "https://search.azure.com",
         "--query", "accessToken", "-o", "tsv"], capture_output=True, text=True)
    if out.returncode != 0 or not out.stdout.strip():
        sys.exit("Could not get an Azure token. Run: az login --use-device-code")
    return out.stdout.strip()


def call(method, url, tok, body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method,
                                 headers={"Authorization": "Bearer " + tok, "Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            text = r.read().decode()
            return r.status, (json.loads(text) if text else None)
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode(errors="replace")[:400]


def main():
    docs = [d for p in sorted(glob.glob(os.path.join(PLAYBOOKS, "*.md"))) for d in parse(p)]
    if "--dry-run" in sys.argv:
        for d in docs:
            print(f"{d['id']:70} {len(d['content']):5} chars")
        print(f"{len(docs)} sections")
        return
    endpoint = os.environ.get("AZURE_SEARCH_ENDPOINT", "").rstrip("/")
    index = os.environ.get("AZURE_SEARCH_INDEX", "xamai-playbooks")
    if not endpoint:
        sys.exit("Set AZURE_SEARCH_ENDPOINT, e.g. https://xamai-search-2500448.search.windows.net")
    tok = token()

    s, _ = call("DELETE", f"{endpoint}/indexes/{index}?api-version={API}", tok)
    if s not in (204, 404):
        sys.exit(f"Could not delete old index: HTTP {s}")
    s, r = call("PUT", f"{endpoint}/indexes/{index}?api-version={API}", tok,
                {"name": index, "fields": INDEX_FIELDS, "scoringProfiles": SCORING, "defaultScoringProfile": "headings"})
    if s not in (200, 201):
        sys.exit(f"Could not create index: HTTP {s} {r}")
    s, r = call("POST", f"{endpoint}/indexes/{index}/docs/index?api-version={API}", tok, {"value": docs})
    if s not in (200, 207):
        sys.exit(f"Upload failed: HTTP {s} {r}")
    failed = [x for x in r.get("value", []) if not x.get("status")]
    print(f"Indexed {len(docs) - len(failed)} of {len(docs)} sections into {index}")
    if failed:
        sys.exit(f"Failed: {failed[:3]}")


if __name__ == "__main__":
    main()
