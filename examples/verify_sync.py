"""Run the executable JAR twice against the same isolated database."""
import concurrent.futures
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
from urllib.error import URLError, HTTPError
from urllib.request import Request, urlopen
from uuid import uuid4

JAVA_TMP = Path("target/java-tmp").resolve()
JAVA_TMP.mkdir(parents=True, exist_ok=True)
JAR = Path("target/integration-0.1.0.jar").resolve()
SAMPLES = json.loads(Path("examples/approvals.json").read_text(encoding="utf-8"))
PORT = int(os.getenv("VERIFY_PORT", "18765"))
BASE = f"http://127.0.0.1:{PORT}/mock"
RUN = uuid4().hex

def api(path, data=None):
    body = None if data is None else json.dumps(data).encode()
    req = Request(BASE + path, data=body, headers={"Content-Type": "application/json"})
    with urlopen(req, timeout=15) as response:
        return json.load(response)

def start(workdir):
    proc = subprocess.Popen(["java", "-Djdk.net.unixdomain.tmpdir=" + str(JAVA_TMP), "-jar", str(JAR), f"--server.port={PORT}"], cwd=workdir)
    try:
        for _ in range(150):
            if proc.poll() is not None:
                raise RuntimeError("Server exited")
            try:
                api("/sync/" + RUN)
                return proc
            except HTTPError as ex:
                if ex.code == 404:
                    return proc
                raise
            except URLError:
                time.sleep(0.2)
        raise TimeoutError("Server startup")
    except BaseException:
        stop(proc)
        raise

def stop(proc):
    proc.terminate()
    proc.wait(timeout=25)

def sample(kind, suffix, status="APPROVED"):
    return dict(SAMPLES[kind], instanceId=f"{RUN}-{suffix}", status=status)

with tempfile.TemporaryDirectory() as directory:
    proc = start(directory)
    try:
        target = {"formId": "TEST_FORM", "billTypeCode": "TEST_TYPE"}
        lines = [{"materialCode": "TEST_MATERIAL", "quantity": 2}]
        manual = api("/documents", {"instanceId": RUN + "-manual", "businessType": "PROCUREMENT",
                                     "fields": {"organizationCode": "TEST_ORG"}, "target": target, "lines": lines})
        loaded = api("/documents/" + manual["documentNo"])["source"]
        assert loaded["target"] == target and loaded["lines"] == lines
        expense = sample("EXPENSE", "expense")
        with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
            results = list(pool.map(lambda _: api("/sync/events", expense), range(12)))
        numbers = {r["documentNo"] for r in results}
        assert len(numbers) == 1 and all(r["syncStatus"] == "SAVED" for r in results)
        number = numbers.pop()
        assert api("/documents/" + number)["source"]["instanceId"] == expense["instanceId"]
        for kind in SAMPLES.keys() - {"EXPENSE", "PROCUREMENT", "INVENTORY"}:
            assert api("/sync/events", sample(kind, kind))["syncStatus"] == "AWAITING_MODULE"
        assert api("/sync/events", sample("INVENTORY", "inventory"))["syncStatus"] == "SAVED"
        procurement = sample("PROCUREMENT", "purchase")
        procurement["fields"] = {"expectedDeliveryDate":"2026-12-20", "items":[
            {"materialCode":"MAT001", "quantity":3},
            {"materialCode":"MAT002", "quantity":2}]}
        with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
            purchases = list(pool.map(lambda _: api("/sync/events", procurement), range(12)))
        purchase_number = purchases[0]["documentNo"]
        assert purchase_number and all(p["syncStatus"] == "SAVED" and p["documentNo"] == purchase_number for p in purchases)
        purchase_fields = api("/documents/" + purchase_number)["source"]["fields"]
        assert purchase_fields["totalAmount"] == 800
        assert [item["calculatedAmount"] for item in purchase_fields["items"]] == [300, 500]
        assert all(item["deliveryDate"] == "2026-12-20" for item in purchase_fields["items"])
        changed = dict(procurement, fields=dict(procurement["fields"], expectedDeliveryDate="2026-12-21"))
        assert api("/sync/events", changed)["syncStatus"] == "REVIEW_REQUIRED"
        assert api("/sync/events", dict(procurement, status="CANCELED"))["syncStatus"] == "REVIEW_REQUIRED"
        assert api("/sync/events", procurement)["documentNo"] == purchase_number
        legacy = sample("PROCUREMENT", "legacy-purchase")
        assert api("/sync/events", legacy)["syncStatus"] == "SAVED"
        lost_purchase = dict(procurement, instanceId=RUN + "-lost-purchase")
        assert api("/sync/events?simulateLostResponse=true", lost_purchase)["syncStatus"] == "UNKNOWN"
        for fields in ({"items":[]}, {"items":[{"materialCode":"MAT001", "quantity":0}], "expectedDeliveryDate":"2026-12-20"},
                       {"materialCode":"UNKNOWN", "quantity":1, "expectedDeliveryDate":"2026-12-20"},
                       {"materialCode":"MAT001", "quantity":1, "expectedDeliveryDate":"2026-02-30"}):
            invalid = dict(procurement, instanceId=RUN + str(uuid4()), fields=fields)
            try:
                api("/sync/events", invalid)
                raise AssertionError("Invalid purchase accepted")
            except HTTPError as error:
                assert error.code == 400
        for status in ("REJECTED", "CANCELED"):
            skipped = dict(procurement, instanceId=RUN + "-purchase-" + status, status=status)
            assert api("/sync/events", skipped)["syncStatus"] == "SKIPPED"
        for status in ("REJECTED", "CANCELED"):
            r = api("/sync/events", sample("EXPENSE", status, status))
            assert r["syncStatus"] == "SKIPPED" and r["documentNo"] is None
        r = api("/sync/events", dict(expense, status="CANCELED"))
        assert r["syncStatus"] == "REVIEW_REQUIRED" and r["documentNo"] == number
        timeout = sample("EXPENSE", "lost")
        assert api("/sync/events?simulateLostResponse=true", timeout)["syncStatus"] == "UNKNOWN"
    finally:
        stop(proc)
    proc = start(directory)
    try:
        assert api("/sync/" + procurement["instanceId"])["documentNo"] == purchase_number
        assert api("/sync/events", procurement)["syncStatus"] == "SAVED"
        assert api("/sync/events", procurement)["documentNo"] == purchase_number
        confirmed_purchase = api("/sync/events", lost_purchase)
        assert confirmed_purchase["syncStatus"] == "SAVED" and confirmed_purchase["documentNo"]
        assert api("/sync/" + expense["instanceId"])["documentNo"] == number
        assert api("/approvals/" + expense["instanceId"])["status"] == "CANCELED"
        confirmed = api("/sync/events?simulateLostResponse=true", timeout)
        assert confirmed["syncStatus"] == "SAVED" and confirmed["documentNo"]
        assert api("/documents/" + confirmed["documentNo"])["source"]["instanceId"] == timeout["instanceId"]
    finally:
        stop(proc)
print("PASS: procurement mapping, amounts, dates, invalid inputs, legacy input, changed fields, six routes, concurrent replay, refusal, cancellation, restart and lost response")
