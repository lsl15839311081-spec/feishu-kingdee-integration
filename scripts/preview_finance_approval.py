"""Inspect a test approval or a local sample without printing form field values."""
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


def read_test_approval(instance_id):
    import lark_oapi as lark
    from lark_oapi.api.approval.v4 import GetInstanceRequest

    directory = Path(os.environ["INTEGRATION_REAL_TEST_CREDENTIALS"])
    api = (lark.Client.builder()
           .app_id(os.environ["INTEGRATION_REAL_TEST_FEISHU_APP_ID"])
           .app_secret((directory / "feishu-app-secret").read_text().strip())
           .timeout(15).build().approval.v4)
    response = api.instance.get(GetInstanceRequest.builder().instance_id(instance_id).build())
    if not response.success() or response.data is None:
        print(f"Feishu approval read failed. API code {response.code}", file=sys.stderr)
        return None
    return json.loads(lark.JSON.marshal(response.data))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("instance_id", nargs="?")
    source.add_argument("--approval-json", type=Path, help="Read a local redacted approval JSON file")
    args = parser.parse_args()
    if args.approval_json is not None:
        details = json.loads(args.approval_json.read_text(encoding="utf-8-sig"))
        if isinstance(details, dict) and "data" in details:
            if details.get("code", 0) != 0:
                raise ValueError("The approval sample contains an API error")
            details = details["data"]
    else:
        if not re.fullmatch(r"[A-Za-z0-9_-]{1,128}", args.instance_id):
            parser.error("Invalid approval instance ID")
        details = read_test_approval(args.instance_id)
        if details is None:
            return 1
    if not isinstance(details, dict):
        raise ValueError("Expected an approval detail object")
    form = details.get("form")
    if isinstance(form, str):
        form = json.loads(form)
    if not isinstance(form, list):
        print("Feishu did not return an approval form array.", file=sys.stderr)
        return 1
    print(json.dumps({
        **({"instanceCode": details.get("instance_code")} if args.approval_json is None else {}),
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
