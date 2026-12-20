"""Read one test approval and print mapping metadata without form field values."""
import argparse
import json
import os
import re
import sys
from pathlib import Path


def control_layout(controls):
    result = {}
    for item in controls:
        control_id = item.get("id")
        if not control_id:
            continue
        entry = {"id": control_id, "name": item.get("name"), "type": item.get("type")}
        if item.get("type") == "fieldList" and isinstance(item.get("value"), list):
            rows = [row for row in item["value"] if isinstance(row, list)]
            entry["rowCount"] = len(rows)
            entry["columns"] = control_layout([column for row in rows for column in row])
        result[control_id] = entry
    return list(result.values())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("instance_id")
    args = parser.parse_args()
    if not re.fullmatch(r"[A-Za-z0-9_-]{1,128}", args.instance_id):
        parser.error("Invalid approval instance ID")

    import lark_oapi as lark
    from lark_oapi.api.approval.v4 import GetInstanceRequest

    directory = Path(os.environ["INTEGRATION_REAL_TEST_CREDENTIALS"])
    api = (lark.Client.builder()
           .app_id(os.environ["INTEGRATION_REAL_TEST_FEISHU_APP_ID"])
           .app_secret((directory / "feishu-app-secret").read_text().strip())
           .timeout(15).build().approval.v4)
    response = api.instance.get(GetInstanceRequest.builder().instance_id(args.instance_id).build())
    if not response.success() or response.data is None:
        print(f"Feishu approval read failed. API code {response.code}", file=sys.stderr)
        return 1
    details = json.loads(lark.JSON.marshal(response.data))
    form = details.get("form")
    if isinstance(form, str):
        form = json.loads(form)
    if not isinstance(form, list):
        print("Feishu did not return an approval form array.", file=sys.stderr)
        return 1
    print(json.dumps({
        "instanceCode": details.get("instance_code"),
        "templateCode": details.get("approval_code"),
        "status": details.get("status"),
        "controls": control_layout(form),
    }, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ImportError, OSError, KeyError, ValueError) as error:
        print(f"Unable to read test approval ({type(error).__name__})", file=sys.stderr)
        sys.exit(1)
