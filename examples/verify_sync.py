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
    proc = subprocess.Popen(["java", "-jar", str(JAR), f"--server.port={PORT}"], cwd=workdir)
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
        for kind in SAMPLES.keys() - {"EXPENSE"}:
            assert api("/sync/events", sample(kind, kind))["syncStatus"] == "AWAITING_MODULE"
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
        assert api("/sync/" + expense["instanceId"])["documentNo"] == number
        assert api("/approvals/" + expense["instanceId"])["status"] == "CANCELED"
        confirmed = api("/sync/events?simulateLostResponse=true", timeout)
        assert confirmed["syncStatus"] == "SAVED" and confirmed["documentNo"]
        assert api("/documents/" + confirmed["documentNo"])["source"]["instanceId"] == timeout["instanceId"]
    finally:
        stop(proc)
print("PASS: six routes, concurrent replay, refusal, cancellation, restart and lost response")
