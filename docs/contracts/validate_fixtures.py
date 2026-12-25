"""Stdlib-only consistency checks for the contract examples, not implementation tests."""
from datetime import datetime, time, timedelta, timezone
from pathlib import Path
import json
import copy

def require(condition, description):
    if not condition:
        raise ValueError(description)

def validate_screen(screen, keys):
    require(set(screen) == keys, "Screen keys")
    require(len(screen["text"]) <= 20_000, "Screen length")
    numbered = [line for line in screen["text"].split("\n") if line.startswith("[")]
    require(len(numbered) == len(screen["items"]), "Items cover every numbered line")
    targets = {t["elementNo"]: t for t in screen["submissionTargets"]}
    require(set(targets) <= {i["elementNo"] for i in screen["items"]}, "Submit target is an item")
    for no, (line, item) in enumerate(zip(numbered, screen["items"]), 1):
        require(set(item) == {"elementNo", "kind", "label"} and item["elementNo"] == no, "Item keys and order")
        require(item["kind"] in {"링크", "버튼", "입력칸", "선택"}, "Item kind")
        require(line.startswith(f"[{no}] {item['label']} {item['kind']}"), "Item matches screen text")
        require(item["kind"] != "선택" or "(고를 수 있는 값: " in line, "Choices are visible")
        if no in targets:
            require(line.endswith(f"(제출 대상: {targets[no]['contextLabel']})"), "Submit target is visible")

def validate(data):
    plan = data["cards"]["PLAN"]
    approved_values = {f["label"]: f["value"] for f in plan["fields"]}
    require(len(approved_values) == len(plan["fields"]), "Unique plan labels")
    approval = data["approvalRequest"]
    require(approval["decision"] == "APPROVE" and approval["planVersion"] == plan["planVersion"], "Approval version")
    require(data["approvalResponse"] == {"taskId": 35, "status": "APPROVED"}, "Approval response")
    active = data["messagesResponse"]["activeTasks"][0]
    require(active["status"] == "AWAITING_APPROVAL" and active["planVersion"] == plan["planVersion"], "Active task")
    require(data["messagesResponse"]["messages"][0]["payload"] == plan, "Card payload identity")
    call = data["workerCases"]["askPlanCall"]
    require(call["fields"] == plan["fields"] and call["target"] == plan["target"], "Proposal maps to card")
    act = data["workerCases"]["actInputCall"]
    require({x["field"] for x in act["inputs"]} == set(approved_values), "Model only selects approved labels")
    expected_keys = {"commandId","taskId","commandNo","type","isWrite","planVersion","siteOrigin","url","screenCommandId","elementNo","label","value","direction","expectedValues","expiresAt","expectedTarget"}
    errors = {"ELEMENT_NOT_FOUND","SCREEN_CHANGED","VALUE_MISMATCH","SITE_NOT_ALLOWED","NOT_APPROVED","COMMAND_EXPIRED","PAGE_LOAD_FAILED","RESULT_UNKNOWN"}
    keys_screen = {"url","title","text","truncated","hasPasswordField","submissionTargets","items"}
    commands = data["commands"]
    results = data["commandResults"]
    seen = {}
    for idx, command in enumerate(commands, 1):
        require(set(command) == expected_keys, "Command keys")
        require(command["commandNo"] == idx and command["taskId"] == 35, "Task and sequence")
        require(command["commandId"] not in seen, "Unique ID")
        require(datetime.fromisoformat(command["expiresAt"]).utcoffset() is not None, "Timestamp must have offset")
        require(command["siteOrigin"] == plan["siteOrigin"], "Origin")
        kind = command["type"]
        require(kind in {"OPEN","READ","SCROLL","INPUT","CLICK"}, "Command enum")
        require((command["url"] is not None) == (kind == "OPEN"), "OPEN url")
        require((command["direction"] is not None) == (kind == "SCROLL"), "SCROLL direction")
        require((command["elementNo"] is not None) == (kind in {"INPUT","CLICK"}), "Element")
        require((command["value"] is not None) == (kind == "INPUT"), "INPUT value")
        require((command["label"] is not None) == (kind == "INPUT"), "INPUT label")
        if command["isWrite"]:
            require(command["planVersion"] == plan["planVersion"], "Write planVersion")
            require(command["screenCommandId"] == list(seen)[-1], "Latest snapshot")
            if kind == "INPUT":
                label = next(x["field"] for x in act["inputs"] if x["elementNo"] == command["elementNo"])
                require(command["label"] == label, "Approved label")
                require(command["value"] == approved_values[label], "Approved value")
                items = results[str(command["screenCommandId"])]["screen"]["items"]
                require(any(i["elementNo"] == command["elementNo"] and i["label"] == label for i in items), "Label on latest screen")
            elif kind == "CLICK":
                require({f["label"]: f["value"] for f in command["expectedValues"]} == approved_values, "Submit values")
                snapshot = results[str(command["screenCommandId"])]["screen"]
                target = next(x for x in snapshot["submissionTargets"] if x["elementNo"] == command["elementNo"])
                require(command["expectedTarget"] == {k:v for k,v in target.items() if k != "elementNo"}, "Submit target")
                require(command["expectedTarget"]["contextLabel"] == plan["target"], "Visible target")
        else:
            require(command["planVersion"] is None, "Read lacks approval")
        result = results[str(command["commandId"])]
        require(result["status"] == "DONE" and result["errorCode"] is None, "Happy-path result")
        validate_screen(result["screen"], keys_screen)
        if kind == "CLICK":
            require(data["pageResults"][str(command["commandId"])] == {"status": "DONE", "errorCode": None, "screen": None}, "Click result before the follow-up read")
        seen[command["commandId"]] = command
    for result in data["negativeResults"].values():
        require(result["status"] == "FAILED" and result["errorCode"] in errors, "Failure codes")
        if result["screen"] is not None:
            validate_screen(result["screen"], keys_screen)
    require(data["negativeResults"]["commandExpired"] == {"status": "FAILED", "errorCode": "COMMAND_EXPIRED", "screen": None}, "Expired command")
    require(data["negativeResults"]["unknown"]["screen"] is None, "Unknown result has no screen")
    require(data["negativeResults"]["pageLoadFailed"] == {"status": "FAILED", "errorCode": "PAGE_LOAD_FAILED", "screen": None}, "Unreadable page")
    require(commands[-1]["type"] == "READ" and not commands[-1]["isWrite"], "Reconciliation is read-only")
    require(data["cards"]["RESULT"]["fields"] == plan["fields"], "Result card values")
    require(data["cards"]["RESULT"]["status"] == "DONE", "Happy-path result status")

KST = timezone(timedelta(hours=9))
TERMINAL = {"COMPLETED", "REJECTED", "CANCELED", "EXPIRED", "FAILED"}
RUNNING = {"RECEIVED", "PLANNING", "APPROVED", "EXECUTING"}

def at(text):
    moment = datetime.fromisoformat(text)
    require(moment.utcoffset() is not None, "Timestamp must have offset")
    return moment

# Each expected_* function restates one candidate rule, so a fixture cannot drift from the documents unnoticed.
def expected_expiry(case, command):
    late, before = case["lateResult"], case["taskStatus"]
    if at(case["now"]) < at(command["expiresAt"]):
        return {"commandStatus": "SENT" if case["sent"] else "PENDING", "errorCode": None, "reconciliationRequired": case["reconciliationRequired"], "taskStatus": before}
    unknown = command["isWrite"] and case["sent"] and (
        late is None or late["errorCode"] == "RESULT_UNKNOWN" or (late["status"] == "DONE" and command["type"] == "CLICK"))
    code = "RESULT_UNKNOWN" if unknown else (late or {}).get("errorCode") or "COMMAND_EXPIRED"
    waits = case["isLatestCommand"] and before not in TERMINAL
    return {"commandStatus": "TIMEOUT", "errorCode": code, "reconciliationRequired": unknown or case["reconciliationRequired"], "taskStatus": "AWAITING_APP" if waits else before}

def expected_late_result(case):
    conflict = case["storedResult"] not in (None, case["receivedResult"])
    return {"httpStatus": 409 if conflict else 204, "code": "BROWSER_RESULT_CONFLICT" if conflict else None,
            "commandStatus": "TIMEOUT", "taskStatus": case["taskStatus"], "queued": 0, "addedToHistory": False}

def expected_cancel(case, commands):
    command = case["command"]
    if case["taskStatus"] in TERMINAL:
        return {"httpStatus": 409, "code": "INVALID_STATE", "body": None, "commandStatus": None}
    status = command and ("SENT" if command["sent"] else "PENDING")
    unknown, canceled = case["reconciliationRequired"], False
    for event in case["order"]:
        if event == "CLAIM" and not canceled and status == "PENDING":
            status = "SENT"
        elif event == "CANCEL":
            canceled = True
            unknown = unknown or status == "SENT" and commands[command["commandId"]]["isWrite"]
            status = "CANCELED" if status == "PENDING" else status
    return {"httpStatus": 200, "code": None, "commandStatus": status,
            "body": {"taskId": 35, "status": "CANCELED", "reconciliationRequired": unknown}}

def expected_wait_expiry(case):
    due = case["taskStatus"] not in TERMINAL and at(case["now"]) >= at(case["expiresAt"])
    return {"taskStatus": "EXPIRED" if due else case["taskStatus"], "reconciliationRequired": case["reconciliationRequired"], "newWrite": False}

def is_used_up(write):
    if write["status"] == "FAILED":
        return write["errorCode"] not in {"ELEMENT_NOT_FOUND", "PAGE_LOAD_FAILED"}
    return write["status"] == "TIMEOUT" or (write["status"] == "DONE" and write["type"] == "CLICK")

def is_unknown(write):
    return write["errorCode"] == "RESULT_UNKNOWN" or (write["status"] == "DONE" and write["type"] == "CLICK")

def expected_resume(case):
    def answer(http, code=None, status=None, unknown=None, queued=0):
        body = {"taskId": 35, "status": status, "reconciliationRequired": unknown} if status else None
        return {"httpStatus": http, "code": code, "body": body, "queued": queued}
    status, approval = case["taskStatus"], case["approval"]
    if approval is not None:
        require(case["outcomeUnknown"] == any(map(is_unknown, approval["writes"])), "Unknown outcome comes from stored writes")
    if case["deviceId"] not in (None, case["requestDeviceId"]):
        return answer(409, "DEVICE_MISMATCH")
    if status in RUNNING:
        return answer(200, status=status, unknown=case["outcomeUnknown"])
    if status != "AWAITING_APP":
        return answer(409, "INVALID_STATE")
    if at(case["now"]) >= at(case["expiresAt"]):
        return answer("UNDECIDED", "UNDECIDED")
    approved = approval is not None and approval["planVersion"] == approval["latestPlanVersion"] \
        and not approval["discarded"] and not any(map(is_used_up, approval["writes"]))
    executing = case["outcomeUnknown"] or approved
    return answer(202, status="EXECUTING" if executing else "PLANNING", unknown=case["outcomeUnknown"], queued=1)

def expected_confirmation_read(case):
    return {"issue": case["taskStatus"] == "CANCELED" and case["reconciliationRequired"] and case["sitePermission"] == "ALLOWED"
            and case["type"] == "READ" and not case["isWrite"] and case["sentWriteSettled"] and case["confirmationReadsIssued"] == 0}

def expected_outcome(case):
    before, applied = case["taskStatus"], case["evidence"] == "VERIFIED_READ"
    if case["evidence"] == "CLICK_DONE":  # Unchanged until the follow-up READ
        return {"taskStatus": before, "reconciliationRequired": case["reconciliationRequired"], "newWrite": False}
    if before in TERMINAL:
        after = before
    elif applied:
        after = "COMPLETED"
    else:
        after = "PLANNING" if case["evidence"] == "USER_REPLY" else "AWAITING_INPUT"
    return {"taskStatus": after, "reconciliationRequired": not applied, "newWrite": False}

def expected_briefing(case):
    now = at(case["now"]).astimezone(KST)
    clock = time.fromisoformat(case["briefingTime"])
    require(time(7) <= clock < time(22), "Briefing time is outside the night")
    due_at = datetime.combine(now.date(), clock, KST)
    changed = case["settingChangedAt"]
    key = f"BRIEFING:{now.date()}"
    create = case["enabled"] and now >= due_at and (changed is None or due_at > at(changed)) and key not in case["existingKeys"]
    return {"create": create, "dedupKey": key if create else None}

def expected_send_limit(case):
    if case["kind"] == "APP_REQUIRED":
        return {"withinLimit": "UNDECIDED"}
    require(all(x["outcome"] in {"NOT_SENT", "UNKNOWN", "ACCEPTED", "REJECTED"} for x in case["sent"]), "Known send outcome")
    today = at(case["now"]).astimezone(KST).date()
    counted = [x for x in case["sent"] if x["outcome"] in {"ACCEPTED", "UNKNOWN"} and at(x["sentAt"]).astimezone(KST).date() == today]
    return {"withinLimit": len(counted) < 3}

RECEIPT_BODY_KEYS = {
    "CREATE_TASK": {"taskId", "status"}, "ANSWER_TASK": {"taskId", "status"}, "DECIDE_APPROVAL": {"taskId", "status"},
    "CANCEL_TASK": {"taskId", "status", "reconciliationRequired"},
}

def expected_replay(case):
    receipt = case["receipt"]
    body, keys = receipt["responseBody"], RECEIPT_BODY_KEYS[receipt["commandType"]]
    if body is None:
        require(receipt["commandType"] != "CANCEL_TASK", "Cancel receipt needs its response body")
        # Only receipts written before response_body existed keep the status here.
        body = {"taskId": receipt["resultId"], "status": receipt["resultType"]}
    else:
        require(receipt["resultType"] == "TASK", "Result type is not the response")
    require(set(body) == keys, "Receipt body has only response fields")
    if not case["sameContent"]:
        return {"httpStatus": 409, "code": "IDEMPOTENCY_CONFLICT", "body": None}
    return {"httpStatus": receipt["responseCode"], "code": None, "body": body}

def expected_send(case, request):
    return {"send": case["recordedOutcome"] in (None, "NOT_SENT") and case["currentTaskVersion"] == request["taskVersion"]
            and case["token"] is not None and at(case["now"]) < at(request["notAfter"])
            and (request["kind"] != "BRIEFING_READY" or case["settingEnabled"])}

def validate_sprint2(data):
    cases = data["sprint2"]
    commands = {c["commandId"]: c for c in data["commands"]}
    groups = {
        "commandExpiry": lambda c: expected_expiry(c, commands[c["commandId"]]),
        "lateResults": expected_late_result,
        "waitExpiry": expected_wait_expiry,
        "cancel": lambda c: expected_cancel(c, commands),
        "resume": expected_resume,
        "confirmationReads": expected_confirmation_read,
        "outcomes": expected_outcome,
        "receiptReplays": expected_replay,
        "briefing": expected_briefing,
        "dailySendLimit": expected_send_limit,
        "notificationSends": lambda c: expected_send(c, cases["notificationRequests"][c["request"]]),
    }
    names = [c["case"] for c in data["negativeCases"]]
    for group, expected in groups.items():
        for case in cases[group]:
            names.append(case["case"])
            require(case["expected"] == expected(case), f"{group} {case['case']}")
    require(len(names) == len(set(names)), "Unique case names")

    http = cases["http"]
    require(http["cancel"]["headers"] == ["Authorization", "Idempotency-Key"], "Cancel headers")
    require(http["resume"]["headers"] == ["Authorization", "Device-Id"], "Resume headers")
    for name in ("cancel", "resume"):
        require(http[name]["requestBody"] is None, "No request body")
        for case in cases[name]:
            answer = [case["expected"]["httpStatus"], case["expected"]["code"]]
            require(answer in http[name]["responses"] or answer == ["UNDECIDED", "UNDECIDED"], f"Documented response {case['case']}")
    replays = [c for c in cases["receiptReplays"] if c["expected"]["httpStatus"] == 200]
    require(any(c["expected"]["body"]["reconciliationRequired"] != c["current"]["reconciliationRequired"] for c in replays), "Replay differs from current state")

    request_keys = {"taskId", "userId", "deviceId", "kind", "taskVersion", "occurredAt", "notAfter"}
    for request in cases["notificationRequests"].values():
        require(set(request) == request_keys, "Notification request keys")
        if request["kind"] == "APP_REQUIRED":
            require(request["deviceId"] is not None and request["notAfter"] is not None, "App request needs device and limit")
        else:
            require(request["kind"] == "BRIEFING_READY", "Notification kind")
            occurred = at(request["occurredAt"]).astimezone(KST)
            require(at(request["notAfter"]) == datetime.combine(occurred.date(), time(22), KST), "Briefing stops at 22:00 KST")
    keys = [f"{r['taskId']}:{r['kind']}:{r['taskVersion']}" for r in cases["notificationRequests"].values()]
    require(len(keys) == len(set(keys)), "Unique event keys")
    def is_push_data(value):
        return set(value) == {"taskId"} and type(value["taskId"]) is int
    require(is_push_data(cases["pushData"]["valid"]), "Push data has only taskId")
    require(not any(is_push_data(x) for x in cases["pushData"]["invalid"]), "Push data leaks")

def validate_version(data, readme):
    label = data["meta"]["version"] + (" 후보" if data["meta"].get("candidate") else "")
    require(f"Version: **{label}**" in readme, "README and fixture versions")

def reject_duplicate_keys(pairs):
    require(len(pairs) == len({key for key, _ in pairs}), "Duplicate JSON key")
    return dict(pairs)

def find_case(data, name):
    return next(c for group in data["sprint2"].values() if isinstance(group, list) for c in group if c["case"] == name)

def check_rejects_corrupt_examples(data):
    mutations = [
        ("approval version", lambda x: x["approvalRequest"].update(planVersion=99)),
        ("unapproved input", lambda x: x["commands"][2].update(value="다른 값")),
        ("screen mismatch", lambda x: x["commands"][3].update(screenCommandId=501)),
        ("changed target", lambda x: x["commands"][4]["expectedTarget"].update(contextLabel="다른 신청 대상")),
        ("missing submit target", lambda x: x["commands"][4].update(expectedTarget=None)),
        ("missing key", lambda x: x["commands"][2].pop("planVersion")),
        ("input label", lambda x: x["commands"][2].update(label="이메일")),
        ("item label", lambda x: x["commandResults"]["502"]["screen"]["items"][0].update(label="이메일")),
        ("missing item", lambda x: x["commandResults"]["502"]["screen"]["items"].pop()),
        ("hidden submit target", lambda x: x["commandResults"]["504"]["screen"].update(text=x["commandResults"]["504"]["screen"]["text"].replace(" (제출 대상: 백엔드 모임 신청)", ""))),
        ("click without screen", lambda x: x["commandResults"]["505"].update(screen=None)),
        ("write survives the limit", lambda x: find_case(x, "SENT_WRITE_AT_LIMIT")["expected"].update(commandStatus="SENT")),
        ("invented SCREEN_CHANGED", lambda x: find_case(x, "LATE_INPUT_DONE_BEFORE_SCAN")["expected"].update(errorCode="SCREEN_CHANGED")),
        ("late result revives task", lambda x: find_case(x, "LATE_RESULT_OF_CANCELED_TASK")["expected"].update(queued=1)),
        ("replay uses current state", lambda x: find_case(x, "CANCEL_REPLAY_AFTER_CONFIRMATION")["expected"]["body"].update(reconciliationRequired=False)),
        ("cancel receipt without body", lambda x: find_case(x, "CANCEL_REPLAY_AFTER_CONFIRMATION")["receipt"].update(responseBody=None)),
        ("response encoded in result type", lambda x: find_case(x, "CANCEL_REPLAY_AFTER_CONFIRMATION")["receipt"].update(resultType="CANCELED_UNCONFIRMED")),
        ("receipt stores request text", lambda x: find_case(x, "CREATE_REPLAY_AFTER_COMPLETION")["receipt"]["responseBody"].update(request="백엔드 모임 신청해 줘")),
        ("cancel hides a sent write", lambda x: find_case(x, "CLAIM_BEFORE_CANCEL")["expected"]["body"].update(reconciliationRequired=False)),
        ("expired write reuses approval", lambda x: find_case(x, "RESUME_AFTER_WRITE_EXPIRED_NEEDS_NEW_APPROVAL")["expected"]["body"].update(status="EXECUTING")),
        ("failed write reuses approval", lambda x: find_case(x, "RESUME_AFTER_SCREEN_CHANGED_NEEDS_NEW_APPROVAL")["expected"]["body"].update(status="EXECUTING")),
        ("unconfirmed submit is ignored", lambda x: find_case(x, "RESUME_AFTER_SUBMIT_DONE_READS_FIRST").update(outcomeUnknown=False)),
        ("expired read clears flag", lambda x: find_case(x, "CONFIRMATION_READ_EXPIRED_KEEPS_FLAG")["expected"].update(reconciliationRequired=False)),
        ("cancel clears flag", lambda x: find_case(x, "CANCEL_WHILE_WAITING_FOR_APP")["expected"]["body"].update(reconciliationRequired=False)),
        ("wait outlives 24 hours", lambda x: find_case(x, "APP_WAIT_AT_24H")["expected"].update(taskStatus="AWAITING_APP")),
        ("read before sent write settles", lambda x: find_case(x, "WAIT_FOR_SENT_WRITE")["expected"].update(issue=True)),
        ("click completes task", lambda x: find_case(x, "CLICK_DONE_IS_NOT_EVIDENCE")["expected"].update(taskStatus="COMPLETED")),
        ("second resume enqueues", lambda x: find_case(x, "RESUME_TWICE")["expected"].update(queued=1)),
        ("read after revocation", lambda x: find_case(x, "NO_READ_AFTER_REVOCATION")["expected"].update(issue=True)),
        ("user reply completes task", lambda x: find_case(x, "USER_SAYS_APPLIED")["expected"].update(taskStatus="COMPLETED")),
        ("second briefing after time change", lambda x: find_case(x, "TIME_CHANGED_AFTER_CREATION")["expected"].update(create=True, dedupKey="BRIEFING:2027-01-05")),
        ("time in briefing key", lambda x: find_case(x, "AT_SLOT")["expected"].update(dedupKey="BRIEFING:2027-01-05:0800")),
        ("fourth send", lambda x: find_case(x, "FOURTH_SEND_OF_DAY")["expected"].update(withinLimit=True)),
        ("unknown send outcome", lambda x: find_case(x, "FIRST_SEND_OF_DAY")["sent"].append({"sentAt": "2027-01-05T09:00:00+09:00", "outcome": "NO_CONTENT"})),
        ("undecided limit is decided", lambda x: find_case(x, "APP_REQUIRED_LIMIT_IS_UNDECIDED")["expected"].update(withinLimit=False)),
        ("push at night", lambda x: find_case(x, "BRIEFING_AT_22")["expected"].update(send=True)),
        ("resend when unknown", lambda x: find_case(x, "NO_RETRY_WHEN_UNKNOWN")["expected"].update(send=True)),
        ("briefing without limit", lambda x: x["sprint2"]["notificationRequests"]["BRIEF"].update(notAfter=None)),
        ("push data leak", lambda x: x["sprint2"]["pushData"]["valid"].update(title="백엔드 모임 신청")),
        ("duplicate case name", lambda x: x["negativeCases"].append({"case": "RESUME_TWICE"})),
    ]
    for description, mutate in mutations:
        corrupt = copy.deepcopy(data)
        mutate(corrupt)
        try:
            validate(corrupt)
            validate_sprint2(corrupt)
        except (ValueError, KeyError, StopIteration, TypeError):
            continue
        raise ValueError(f"Validator accepted corrupt fixture: {description}")
    return len(mutations)

if __name__ == "__main__":
    folder = Path(__file__).parent
    fixtures = json.loads((folder / "fixtures.json").read_text(encoding="utf-8"), object_pairs_hook=reject_duplicate_keys)
    validate(fixtures)
    validate_sprint2(fixtures)
    validate_version(fixtures, (folder / "README.md").read_text(encoding="utf-8"))
    rejected = check_rejects_corrupt_examples(fixtures)
    print("PASS: contract fixture keys, enums, approval, approved values, screen chain, target and failure cases")
    print("PASS: 1.3.0 candidate cases (expiry, late results, 24-hour wait, cancel, replay, resume, confirmation, briefing, send limit, notification) and version")
    print(f"PASS: {rejected} corrupted fixture rejection checks")
