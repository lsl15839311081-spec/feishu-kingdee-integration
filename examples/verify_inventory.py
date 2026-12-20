"""Mock HTTP acceptance: persistence, all-or-nothing movements, replay and retry.

Uses the same MySQL environment variables as verify_sync.py when supplied.
All organization, warehouse, material and approval identifiers are fictional.
"""
import concurrent.futures
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen
from uuid import uuid4

PORT = int(os.getenv("VERIFY_PORT", "18767"))
BASE = f"http://127.0.0.1:{PORT}/mock"
JAR = Path("target/integration-0.1.0.jar").resolve()
JAVA_TMP = Path("target/java-tmp").resolve()
JAVA_TMP.mkdir(parents=True, exist_ok=True)
RUN = uuid4().hex

def api(path, data=None):
    body = None if data is None else json.dumps(data).encode()
    with urlopen(Request(BASE + path, data=body, headers={"Content-Type": "application/json"}), timeout=20) as response:
        return json.load(response)

def stock(code="MAT001"):
    value = api("/inventory?organizationCode=TEST_ORG&warehouseCode=MAIN&materialCode=" + code)
    assert value["mock"] and value["inventoryBasis"] == "AVAILABLE_QUANTITY"
    return value["availableQuantity"]

def movement(suffix, direction, items):
    return {"instanceId": RUN + suffix, "businessType": "INVENTORY", "status": "APPROVED", "applicantId": "TEST_USER",
            "fields": {"organizationCode": "TEST_ORG", "warehouseCode": "MAIN", "direction": direction, "items": items}}

def item(code, quantity):
    return {"materialCode": code, "quantity": quantity}

def start(directory):
    proc = subprocess.Popen(["java", "-Djdk.net.unixdomain.tmpdir=" + str(JAVA_TMP), "-jar", str(JAR),
                             f"--server.port={PORT}"], cwd=directory)
    try:
        for _ in range(150):
            if proc.poll() is not None:
                raise RuntimeError("Server exited")
            try:
                stock()
                return proc
            except URLError:
                time.sleep(0.2)
        raise TimeoutError("Server startup")
    except BaseException:
        stop(proc)
        raise

def stop(proc):
    proc.terminate()
    proc.wait(timeout=25)

with tempfile.TemporaryDirectory() as directory:
    proc = start(directory)
    try:
        baseline = stock()
        assert baseline >= 6
        price = api("/materials/MAT001/price")
        assert price["mock"] and price["unitPrice"] == 100
        outbound = movement("-out", "OUT", [item("MAT001", 1), item("MAT001", 5)])
        assert api("/sync/events?simulateLostResponse=true", outbound)["syncStatus"] == "UNKNOWN"
        assert stock() == baseline - 6
        with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
            results = list(pool.map(lambda _: api("/sync/events", outbound), range(12)))
        number = results[0]["documentNo"]
        assert all(value["syncStatus"] == "SAVED" and value["documentNo"] == number for value in results)
        assert stock() == baseline - 6
        history = api("/inventory/movements/" + outbound["instanceId"])
        assert history["items"][0]["before"] == baseline and history["items"][0]["after"] == baseline - 6
        assert history["items"][0]["delta"] == -6
        assert api("/sync/events", dict(outbound, status="CANCELED"))["syncStatus"] == "REVIEW_REQUIRED"
        skipped = movement("-rejected", "OUT", [item("MAT001", 1)])
        assert api("/sync/events", dict(skipped, status="REJECTED"))["syncStatus"] == "SKIPPED"
        assert stock() == baseline - 6
        other = stock("MAT002")
        failed = movement("-failed", "OUT", [item("MAT001", 1), item("MAT002", other + 1)])
        try:
            api("/sync/events", failed)
            raise AssertionError("Shortage was accepted")
        except HTTPError as error:
            assert error.code == 409 and json.load(error)["code"] == "INSUFFICIENT_STOCK"
        assert stock() == baseline - 6 and stock("MAT002") == other
        try:
            api("/inventory/movements/" + failed["instanceId"])
            raise AssertionError("Failed movement was committed")
        except HTTPError as error:
            assert error.code == 404
        receipt = movement("-receipt", "IN", [item("MAT002", 2)])
        assert api("/sync/events", receipt)["syncStatus"] == "SAVED"
        assert api("/sync/events", failed)["syncStatus"] == "SAVED"
        assert stock() == baseline - 7 and stock("MAT002") == 1
    finally:
        stop(proc)
    proc = start(directory)
    try:
        assert stock() == baseline - 7
        assert api("/sync/events", outbound)["documentNo"] == number
        assert stock() == baseline - 7
        assert api("/inventory/movements/" + outbound["instanceId"])["documentNo"] == number
        restore = movement("-restore", "IN", [item("MAT001", 7), item("MAT002", other - 1)])
        # Keep repeated MySQL acceptance runs independent of previous runs.
        if other == 1:
            restore["fields"]["items"] = [item("MAT001", 7)]
        assert api("/sync/events", restore)["syncStatus"] == "SAVED"
        assert stock() == baseline and stock("MAT002") == other
    finally:
        stop(proc)
print("PASS: outbound/inbound, available balance, price query, atomic shortage rollback, retry, concurrent replay, cancellation and restart persistence")
