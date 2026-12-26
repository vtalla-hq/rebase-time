"""Fail unless every dashboard query names metrics that exist and is accepted by Prometheus.

With the overlay running and a few payments run:  python3 infra/observability/check_dashboards.py
"""

import json
import pathlib
import re
import sys
import urllib.error
import urllib.parse
import urllib.request

PROMETHEUS = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:9090"


def api(path, **params):
    url = f"{PROMETHEUS}/api/v1/{path}?{urllib.parse.urlencode(params)}"
    try:
        with urllib.request.urlopen(url, timeout=10) as response:
            return json.load(response)["data"]
    except urllib.error.HTTPError as error:  # 400 carries the reason a query is wrong
        raise SystemExit(f"{params}: {json.load(error).get('error')}")


names = set(api("label/__name__/values"))
labels = set(api("labels"))
failed = checked = 0
for file in sorted(pathlib.Path(__file__).parent.glob("dashboards/*.json")):
    for panel in json.loads(file.read_text(encoding="utf-8"))["panels"]:
        for target in panel["targets"]:
            checked += 1
            query = re.sub(r"\$__(rate_interval|range)", "5m", target["expr"])
            series = len(api("query", query=query)["result"])
            # Every metric we chart has an underscore, except up. Strings and labels do too, so drop them.
            words = set(re.findall(r"\b[a-z]+(?:_[a-z]+)+\b|\bup\b", re.sub(r'"[^"]*"', "", query)))
            missing = words - names - labels - {"histogram_quantile"}
            ok = not missing and series > 0
            failed += not ok
            print("ok  " if ok else "FAIL", f"{series} series", panel["title"], "|", query, *missing)
print(f"{checked} queries, {failed} failed")
sys.exit(failed > 0 or checked == 0)
