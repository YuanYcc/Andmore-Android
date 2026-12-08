"""Report OSV advisory IDs for a resolved Maven inventory, without sending any app data."""
import json
import re
import sys
import urllib.request
from pathlib import Path

ENDPOINT = "https://api.osv.dev/v1/querybatch"
COORDINATE = re.compile(r"([A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+):([A-Za-z0-9_.+~-]+)")


def main(path):
    packages = sorted({value.strip() for value in Path(path).read_text().splitlines() if value.strip()})
    if not packages:
        raise ValueError("Gradle returned no runtime dependencies")
    entries = []
    for item in packages:
        match = COORDINATE.fullmatch(item)
        if not match:
            raise ValueError("Unexpected line in the Gradle Maven inventory")
        name, version = match.groups()
        entries.append({"package": {"ecosystem": "Maven", "name": name}, "version": version})
    count = 0
    for start in range(0, len(entries), 50):
        batch = entries[start:start + 50]
        while batch:
            req = urllib.request.Request(
                ENDPOINT, data=json.dumps({"queries": batch}).encode(),
                headers={"Content-Type": "application/json"}, method="POST"
            )
            with urllib.request.urlopen(req, timeout=30) as response:
                results = json.load(response)["results"]
            if len(results) != len(batch):
                raise ValueError("OSV responses did not match requested packages")
            continuation = []
            for query, result in zip(batch, results):
                for finding in result.get("vulns", []):
                    print(f'{query["package"]["name"]}:{query["version"]} {finding["id"]}')
                    count += 1
                if result.get("next_page_token"):
                    if query.get("page_token") == result["next_page_token"]:
                        raise ValueError("OSV repeated an advisory result page")
                    continuation.append(dict(query, page_token=result["next_page_token"]))
            batch = continuation
    print(f"OSV checked {len(entries)} Maven coordinates; advisory matches: {count}")
    return int(count > 0)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
