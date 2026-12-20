"""Feishu approval long-connection receiver. Files remain on the deployment host."""
import json
import logging
import os
import re
import tempfile
from pathlib import Path
from queue import Queue
from threading import Thread

import lark_oapi as lark
from lark_oapi.api.approval.v4 import GetInstanceRequest, SubscribeApprovalRequest

logging.basicConfig(level=logging.INFO)
log = logging.getLogger("approval-relay")
directory = Path(os.environ["INTEGRATION_REAL_TEST_CREDENTIALS"])
config = json.loads((directory / "approval-templates.json").read_text(encoding="utf-8"))
codes = {item["code"] for item in config["templates"]}
app_id = os.environ["INTEGRATION_REAL_TEST_FEISHU_APP_ID"]
secret = (directory / "feishu-app-secret").read_text().strip()
api = lark.Client.builder().app_id(app_id).app_secret(secret).timeout(15).build().approval.v4
inbox = directory / "approval-events"
inbox.mkdir(mode=0o700, exist_ok=True)
pending = Queue(maxsize=256)


def write_event(event, details):
    instance = event["instance_code"]
    if not re.fullmatch(r"[A-Za-z0-9_-]+", instance):
        return
    file = inbox / (instance + ".json")
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=inbox, delete=False) as staged:
        json.dump({"event": event, "details": details}, staged, ensure_ascii=False)
        path = Path(staged.name)
    path.replace(file)


def receive(data):
    event = data.event or {}
    code = event.get("approval_code") or event.get("definition_code")
    if code in codes and event.get("instance_code"):
        pending.put_nowait(dict(event, approval_code=code))


def worker():
    while True:
        event = pending.get()
        try:
            request = GetInstanceRequest.builder().instance_id(event["instance_code"]).build()
            response = api.instance.get(request)
            if response.success() and response.data is not None:
                details = json.loads(lark.JSON.marshal(response.data))
                if isinstance(details.get("form"), str):
                    details["form"] = json.loads(details["form"])
                write_event(event, details)
                log.info("Received approved template event for %s", event["approval_code"])
            else:
                log.warning("Approval details unavailable: %s", response.code)
        except Exception as error:
            log.warning("Approval event processing failed: %s", type(error).__name__)
        finally:
            pending.task_done()


for code in sorted(codes):
    response = api.approval.subscribe(SubscribeApprovalRequest.builder().approval_code(code).build())
    if response.success() or response.code == 1390007:
        log.info("Template subscription active: %s", code)
    else:
        log.warning("Template subscription unavailable: %s (%s)", code, response.code)

Thread(target=worker, daemon=True).start()
handler = (lark.EventDispatcherHandler.builder("", "")
           .register_p1_customized_event("approval", receive)
           .register_p1_customized_event("approval_instance", receive)
           .build())
lark.ws.Client(app_id, secret, event_handler=handler, log_level=lark.LogLevel.INFO).start()
