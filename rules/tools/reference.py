"""Turn zdump output into a compact fixture, after checking it against a second source:
Python's zoneinfo reading the separately built PyPI tzdata wheels.

Line format: zone TAB release,release TAB initialOffset TAB epoch:offset epoch:offset ...
"""
import calendar, gzip, io, json, pathlib, random, re, subprocess, sys, time, urllib.request, zipfile
from bisect import bisect_right
from datetime import datetime, timezone
from zoneinfo import ZoneInfo

zdump, root, out = sys.argv[1], pathlib.Path(sys.argv[2]), sys.argv[3]
LINE = re.compile(r"^(\S+) +\w+ (\w+ +\d+ [\d:]+ \d+) UT = .* gmtoff=(-?\d+)$")


def reference(release):
    base = root / release
    files = {str(p.relative_to(base)): p for p in base.rglob("*") if p.is_file()}
    text = subprocess.run([zdump, "-V", "-c", "1800,2101", *map(str, files.values())],
                          check=True, capture_output=True, text=True).stdout
    seen = {name: [] for name in files}
    for line in text.splitlines():
        match = LINE.match(line)
        if not match:
            raise ValueError(f"unexpected zdump line: {line!r}")
        path, when, offset = match.groups()
        epoch = calendar.timegm(time.strptime(when, "%b %d %H:%M:%S %Y"))
        seen[str(pathlib.Path(path).relative_to(base))].append((epoch, int(offset)))
    result = {}
    for name, points in seen.items():
        with open(files[name], "rb") as f:
            zone = ZoneInfo.from_file(f)
        initial = int(datetime(1800, 1, 1, tzinfo=timezone.utc).astimezone(zone).utcoffset().total_seconds())
        assert not points or points[0][1] == initial, name
        changes, current = [], initial
        for epoch, offset in points:
            if offset != current:
                changes.append((epoch, offset))
                current = offset
        result[name] = (initial, tuple(changes))
    return result


def pypi_check(release, zones):
    version = f"{release[:4]}.{ord(release[4]) - 96}"
    meta = json.load(urllib.request.urlopen(f"https://pypi.org/pypi/tzdata/{version}/json"))
    url = next(u["url"] for u in meta["urls"] if u["packagetype"] == "bdist_wheel")
    wheel = zipfile.ZipFile(io.BytesIO(urllib.request.urlopen(url).read()))
    rnd, checked = random.Random(release), 0
    for name, (initial, changes) in zones.items():
        zone = ZoneInfo.from_file(io.BytesIO(wheel.read(f"tzdata/zoneinfo/{name}")))
        starts = [c[0] for c in changes]
        for _ in range(200):
            t = rnd.randrange(-3_000_000_000, 4_100_000_000)
            i = bisect_right(starts, t)
            want = changes[i - 1][1] if i else initial
            got = int(datetime.fromtimestamp(t, zone).utcoffset().total_seconds())
            assert got == want, (release, name, t, got, want)
            checked += 1
    print(f"{release}: {len(zones)} zones, {checked} instants match PyPI tzdata {version}")


merged = {}
for release in sorted(p.name for p in root.iterdir()):
    zones = reference(release)
    pypi_check(release, zones)
    for name, data in zones.items():
        merged.setdefault((name, data), []).append(release)
with open(out, "wb") as raw, gzip.GzipFile(fileobj=raw, mode="wb", mtime=0, filename="") as gz:
    for (name, (initial, changes)), releases in sorted(merged.items(), key=lambda e: (e[0][0], e[1])):
        row = [name, ",".join(releases), str(initial), " ".join(f"{t}:{o}" for t, o in changes)]
        gz.write(("\t".join(row) + "\n").encode())
