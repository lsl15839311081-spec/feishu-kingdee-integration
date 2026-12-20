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

def expect_error(path, data, status, code):
    try:
        api(path, data)
    except HTTPError as error:
        assert error.code == status and json.load(error)["code"] == code
        return
    raise AssertionError(f"Expected {status} {code}")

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
        for kind in SAMPLES.keys() - {"EXPENSE", "PAYMENT", "PROCUREMENT", "ASSET", "INVENTORY"}:
            assert api("/sync/events", sample(kind, kind))["syncStatus"] == "AWAITING_MODULE"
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
        asset = sample("ASSET", "asset")
        asset_result = api("/sync/events", asset)
        assert asset_result["syncStatus"] == "SAVED"
        assert api("/sync/events", asset)["documentNo"] == asset_result["documentNo"]
        budget = sample("BUDGET", "budget-check")
        budget["fields"] = {"projectCode": "PRJ001", "requestedAmount": 5000, "currency": "CNY"}
        checked = api("/dashboard/budget/check", budget)
        assert checked["allowed"] and checked["availableAmount"] == 8000
        budget["fields"] = {"projectCode": "PRJ002", "requestedAmount": 1500, "currency": "CNY"}
        checked = api("/dashboard/budget/check", budget)
        assert not checked["allowed"] and checked["shortfall"] == 500
        overview = api("/dashboard/tasks")
        assert any(t["instanceId"] == asset["instanceId"] for t in overview["tasks"])
        detail = api("/dashboard/tasks/" + asset["instanceId"])
        assert detail["task"]["status"] == "SAVED"
        assert detail["documents"][0]["documentNo"] == asset_result["documentNo"]
        assert any(log["operation"] == "SAVE_DOCUMENT" for log in detail["logs"])
        travel = dict(expense, fields=dict(expense["fields"], details=[{"transportAmount": 900, "lodgingAmount": 300}]))
        assert api("/sync/events", travel)["syncStatus"] == "REVIEW_REQUIRED"
        for expense_type, detail in (
            ("TRAVEL", {"transportAmount": 0.1, "lodgingAmount": 0.2}),
            ("MEETING_TRAINING", {"expenseCategory": "DEMO_TRAINING", "amount": 0.3}),
            ("GENERAL", {"expenseItem": "DEMO_OFFICE", "amount": 0.3}),
        ):
            item = sample("EXPENSE", expense_type)
            item["fields"] = dict(item["fields"], expenseType=expense_type, amount=0.3, details=[detail])
            saved = api("/sync/events", item)
            request = api("/documents/" + saved["documentNo"])["source"]
            assert request["lines"] == [detail] and request["target"] is None
            assert "details" not in request["fields"]
            assert api("/sync/events", item)["documentNo"] == saved["documentNo"]
            invalid = dict(item, fields=dict(item["fields"], amount=0.31))
            expect_error("/sync/events", dict(invalid, instanceId=item["instanceId"] + "-invalid"), 400, "INVALID_INPUT")
        meeting = sample("EXPENSE", "meeting-form")
        meeting_lines = [
            {"expenseCategory": "场地租赁费", "expenseItemCode": "DEMO-RENT",
             "expenseDate": "2026-12-16", "amount": 400, "amountExcludingTax": 380,
             "taxAmount": 20, "remark": "演示场地",
             "attachmentRefs": ["DEMO-LINE-FILE"]},
            {"expenseCategory": "资料杂费费", "amount": 100},
        ]
        meeting["fields"] = dict(meeting["fields"], expenseType="MEETING_TRAINING", amount=500,
            approvalSerialNo="DEMO-MEETING-SERIAL", expenseReason="演示会议报销",
            applicationDate="2026-12-16", expenseCompanyCode="DEMO-COMPANY",
            expenseDepartmentCode="DEMO-DEPARTMENT",
            payees=[{"payeeRef": "DEMO-PAYEE", "paymentMethod": "DEMO-TRANSFER", "amount": 500}],
            requiresLeaderApproval="是", submittedOnBehalf="否", attachmentRefs=["DEMO-HEADER-FILE"],
            relatedApprovalRefs=["DEMO-RELATED-APPROVAL"], details=meeting_lines)
        meeting_saved = api("/sync/events", meeting)
        meeting_doc = api("/documents/" + meeting_saved["documentNo"])["source"]
        assert meeting_doc["lines"] == meeting_lines
        for key in ("approvalSerialNo", "expenseReason", "attachmentRefs", "relatedApprovalRefs",
                    "applicationDate", "expenseCompanyCode", "expenseDepartmentCode", "payees"):
            assert meeting_doc["fields"][key] == meeting["fields"][key]
        assert meeting_doc["fields"]["requiresLeaderApproval"] is True
        assert meeting_doc["fields"]["submittedOnBehalf"] is False
        normalized_fields = dict(meeting["fields"], requiresLeaderApproval=True, submittedOnBehalf=False)
        meeting_replay = api("/sync/events", dict(meeting, fields=normalized_fields))
        assert meeting_replay["syncStatus"] == "SAVED" and meeting_replay["documentNo"] == meeting_saved["documentNo"]
        invalid_meeting = dict(meeting, instanceId=RUN + "-bad-meeting",
                               fields=dict(meeting["fields"], requiresLeaderApproval="待定"))
        expect_error("/sync/events", invalid_meeting, 400, "INVALID_INPUT")
        negative_tax = [dict(meeting_lines[0], amountExcludingTax=-1), meeting_lines[1]]
        expect_error("/sync/events", dict(meeting, instanceId=RUN + "-bad-tax",
                     fields=dict(meeting["fields"], details=negative_tax)), 400, "INVALID_INPUT")
        travel_with_allowance = sample("EXPENSE", "travel-allowance")
        travel_with_allowance["fields"] = dict(travel_with_allowance["fields"], amount=1300,
            mealAllowance=100, additionalExpenseAmount=20, includedTravelExtras=["mealAllowance"],
            travelRequestRef="DEMO-TRIP", projectName="Demo project",
            travelTypeCode="DEMO-TRAVEL-TYPE",
            details=[{"transportAmount": 800, "lodgingAmount": 400, "travelerCount": 2,
                      "departureDate": "2026-12-01", "transportMethod": "Demo transport",
                      "attachmentRefs": ["DEMO-ATTACHMENT"]}])
        allowance_saved = api("/sync/events", travel_with_allowance)
        allowance_doc = api("/documents/" + allowance_saved["documentNo"])["source"]
        assert allowance_doc["fields"]["mealAllowance"] == 100
        assert allowance_doc["fields"]["additionalExpenseAmount"] == 20
        assert allowance_doc["fields"]["includedTravelExtras"] == ["mealAllowance"]
        assert allowance_doc["fields"]["travelRequestRef"] == "DEMO-TRIP"
        assert allowance_doc["fields"]["travelTypeCode"] == "DEMO-TRAVEL-TYPE"
        assert allowance_doc["lines"] == travel_with_allowance["fields"]["details"]
        bad_allowance = dict(travel_with_allowance, instanceId=RUN + "-bad-allowance",
                             fields=dict(travel_with_allowance["fields"], mealAllowance=-1))
        expect_error("/sync/events", bad_allowance, 400, "INVALID_INPUT")
        excluded_fields = dict(travel_with_allowance["fields"], amount=1200, includedTravelExtras=[])
        excluded = dict(travel_with_allowance, instanceId=RUN + "-travel-excluded", fields=excluded_fields)
        assert api("/sync/events", excluded)["syncStatus"] == "SAVED"
        for suffix, fields in (
            ("travel-total-mismatch", dict(travel_with_allowance["fields"], amount=1320)),
            ("travel-excluded-mismatch", dict(excluded_fields, amount=1300)),
            ("travel-unspecified-extras", {k: v for k, v in excluded_fields.items() if k != "includedTravelExtras"}),
            ("travel-duplicate-extra", dict(excluded_fields, includedTravelExtras=["mealAllowance", "mealAllowance"])),
            ("travel-absent-extra", dict(excluded_fields, includedTravelExtras=["localTransportAllowance"])),
        ):
            instance_id = RUN + "-" + suffix
            expect_error("/sync/events", dict(travel_with_allowance, instanceId=instance_id, fields=fields),
                         400, "INVALID_INPUT")
            expect_error("/sync/" + instance_id, None, 404, "NOT_FOUND")
        allowance_only_fields = {k: v for k, v in travel_with_allowance["fields"].items() if k != "details"}
        allowance_only = dict(travel_with_allowance, instanceId=RUN + "-allowance-only",
                              fields=dict(allowance_only_fields, amount=100))
        assert api("/sync/events", allowance_only)["syncStatus"] == "SAVED"
        expect_error("/sync/events", dict(allowance_only, instanceId=RUN + "-allowance-only-mismatch",
                     fields=dict(allowance_only_fields, amount=101)), 400, "INVALID_INPUT")
        invoice = "0" + str(int(RUN, 16)).zfill(19)[-19:]
        payment = sample("PAYMENT", "payment")
        payment["fields"] = dict(payment["fields"], invoiceNumbers=[invoice], details=[
            {"expenseItem": "DEMO_SERVICE", "paymentReason": "Demo payment", "amount": 800},
        ])
        assert api("/finance/invoices/extract-and-check", {
            "instanceId": payment["instanceId"], "text": f"发票号码：{invoice}\n金额：800",
        }) == {"invoiceNumber": invoice, "available": True}
        expect_error("/finance/invoices/extract-and-check", {
            "instanceId": payment["instanceId"], "text": "发票号码：00000001\n发票号码：00000002",
        }, 400, "INVALID_INPUT")
        duplicate = sample("EXPENSE", "dup")
        duplicate["fields"] = dict(duplicate["fields"], invoiceNumbers=[invoice])
        assert api("/finance/invoices/check", {
            "instanceId": duplicate["instanceId"], "invoiceNumbers": [invoice],
        })["available"]
        expect_error("/finance/invoices/check", {
            "instanceId": duplicate["instanceId"], "invoiceNumbers": [invoice, invoice],
        }, 409, "DUPLICATE_INVOICE")
        expect_error("/finance/invoices/check", {
            "instanceId": duplicate["instanceId"], "invoiceNumbers": [12345678],
        }, 400, "INVALID_INPUT")

        def submit_with_invoice(item):
            try:
                return api("/sync/events", item)
            except HTTPError as error:
                assert error.code == 409 and json.load(error)["code"] == "DUPLICATE_INVOICE"
                return None

        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            competing = list(pool.map(submit_with_invoice, [payment, duplicate]))
        assert sum(result is not None for result in competing) == 1
        owner = payment if competing[0] else duplicate
        other = duplicate if competing[0] else payment
        assert api("/sync/events", owner)["syncStatus"] == "SAVED"
        expect_error("/sync/events", other, 409, "DUPLICATE_INVOICE")
        expect_error("/sync/" + other["instanceId"], None, 404, "NOT_FOUND")
        clean_payment = sample("PAYMENT", "clean-payment")
        clean_payment["fields"] = dict(payment["fields"], invoiceNumbers=[])
        saved_payment = api("/sync/events", clean_payment)
        assert saved_payment["syncStatus"] == "SAVED"
        assert api("/documents/" + saved_payment["documentNo"])["source"]["lines"] == payment["fields"]["details"]
        bank_payment = sample("PAYMENT", "bank-account")
        bank_fields = {"amount": 800, "bankAccountRef": "DEMO-BANK-ACCOUNT", "paymentDate": "2026-12-16",
                       "relatedApprovalRefs": ["DEMO-APPROVAL"], "attachmentRefs": ["DEMO-FILE"],
                       "details": payment["fields"]["details"]}
        bank_payment["fields"] = bank_fields
        bank_saved = api("/sync/events", bank_payment)
        bank_doc = api("/documents/" + bank_saved["documentNo"])["source"]
        assert bank_saved["syncStatus"] == "SAVED" and bank_doc["target"] is None
        assert "supplierCode" not in bank_doc["fields"]
        for key in ("bankAccountRef", "paymentDate", "relatedApprovalRefs", "attachmentRefs"):
            assert bank_doc["fields"][key] == bank_fields[key]
        missing_ref = dict(bank_payment, instanceId=RUN + "-no-payee",
                           fields={k: v for k, v in bank_fields.items() if k != "bankAccountRef"})
        expect_error("/sync/events", missing_ref, 400, "INVALID_INPUT")
        invalid_edit = dict(clean_payment, fields=dict(clean_payment["fields"], amount=-1))
        assert api("/sync/events", invalid_edit)["syncStatus"] == "REVIEW_REQUIRED"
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
        expect_error("/finance/invoices/check", {
            "instanceId": other["instanceId"], "invoiceNumbers": [invoice],
        }, 409, "DUPLICATE_INVOICE")
    finally:
        stop(proc)
print("PASS: finance, procurement, assets, invoice conflicts, six routes, concurrent replay, cancellation, restart and lost response")
