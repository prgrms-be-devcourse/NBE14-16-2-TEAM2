"""Stdlib-only consistency checks for the contract examples, not implementation tests."""
from datetime import datetime, time, timedelta, timezone
from pathlib import Path
import json
import copy
import itertools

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

# Judged from what the phone answered, not from the errorCode the server stored when it stopped waiting.
DAY = 24 * 60 * 60
COMMAND_LIFETIME_MS = 30_000
LATENESS = timedelta(minutes=60)
DAILY_LIMIT = 3
COUNTED = {"RESERVED", "UNKNOWN", "ACCEPTED"}

# guarantee: the phone checks its STARTED record first (02). Without it a failure may follow an earlier click.
def judge_write(write, guarantee=True):
    result = write["result"]
    if not write["sent"] or write.get("confirmed"):
        return "SETTLED"
    if result is None or result["errorCode"] == "RESULT_UNKNOWN":
        return "UNRESOLVED"
    if result["status"] == "DONE":
        return "UNRESOLVED" if write["type"] == "CLICK" else "SETTLED"
    return "SETTLED" if guarantee and write.get("deliveries", 1) == 1 else "UNPROVEN"

# P2 candidate (B proposed, A, C and D agreed with the direction, 2027-01-02): a submit that failed without evidence may have run on an earlier delivery.
# Whatever the failure code, it is confirmed before any write, like an unknown result. The stored code stays as the phone answered.
def unproven_submit(write, guarantee=True):
    return write.get("type") == "CLICK" and judge_write(write, guarantee) == "UNPROVEN"

# An ended task can only lose the flag. An unproven failure of a field neither raises nor clears it.
def needs_confirmation(writes, flagged, ended=False, guarantee=True):
    found = {judge_write(w, guarantee) for w in writes}
    unresolved = "UNRESOLVED" in found or (flagged and "UNPROVEN" in found) or any(unproven_submit(w, guarantee) for w in writes)
    return flagged and unresolved if ended else unresolved

# D01 (A proposed, D agreed on 12/31): only filled-in fields are unknown and no submit can have run.
# A submit that is unknown, unproven or confirmed keeps the task out of this rule.
def only_fields_unknown(writes, guarantee=True):
    unknown = [w for w in writes if judge_write(w, guarantee) != "SETTLED"]
    return bool(unknown) and all(w["type"] == "INPUT" for w in unknown) and not any(w["type"] == "CLICK" and w.get("confirmed") for w in writes)

def expired_code(command):
    if command["isWrite"] and judge_write(command) == "UNRESOLVED":
        return "RESULT_UNKNOWN"
    return (command["result"] or {}).get("errorCode") or "COMMAND_EXPIRED"

def expected_expiry(case, command):
    before = case["taskStatus"]
    if at(case["now"]) < at(command["expiresAt"]):
        return {"commandStatus": "SENT" if case["sent"] else "PENDING", "errorCode": None, "reconciliationRequired": case["reconciliationRequired"], "taskStatus": before}
    expired = {"type": command["type"], "isWrite": command["isWrite"], "sent": case["sent"], "result": case["lateResult"]}
    flag = needs_confirmation(case["otherWrites"] + [expired] * command["isWrite"], case["reconciliationRequired"], before in TERMINAL)
    waits = case["isLatestCommand"] and before not in TERMINAL
    return {"commandStatus": "TIMEOUT", "errorCode": expired_code(expired), "reconciliationRequired": flag, "taskStatus": "AWAITING_APP" if waits else before}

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
    is_write = bool(command) and commands[command["commandId"]]["isWrite"]
    for event in case["order"]:
        if event == "CLAIM" and not canceled and status == "PENDING":
            status = "SENT"
        elif event == "CANCEL":
            canceled = True
            sent = {"type": None, "sent": status == "SENT", "result": None}
            unknown = needs_confirmation(case["otherWrites"] + [sent] * is_write, unknown)
            status = "CANCELED" if status == "PENDING" else status
    return {"httpStatus": 200, "code": None, "commandStatus": status,
            "body": {"taskId": 35, "status": "CANCELED", "reconciliationRequired": unknown}}

def expected_wait_expiry(case):
    due = case["taskStatus"] not in TERMINAL and at(case["now"]) >= at(case["expiresAt"])
    flag = needs_confirmation(case["writes"], case["reconciliationRequired"]) if due else case["reconciliationRequired"]
    return {"taskStatus": "EXPIRED" if due else case["taskStatus"], "reconciliationRequired": flag, "newWrite": False}

# Without the STARTED guarantee no failure proves that the write did not run, so none keeps the approval.
def is_used_up(write, guarantee=True):
    status = write["status"]
    if status == "FAILED":
        return not (guarantee and write.get("deliveries", 1) == 1) or write["errorCode"] not in {"ELEMENT_NOT_FOUND", "PAGE_LOAD_FAILED"}
    if status == "CANCELED":
        return write["sent"]
    return status in {"SENT", "TIMEOUT"} or (status == "DONE" and (write["type"] == "CLICK" or write.get("stoppedMidway", False)))

# INPUT exception (B proposed, A, C and D agreed, 2027-01-02). It is not turned on before P2 (B proposed, A and C agreed on 2027-01-02). Whatever the delivery count, a field that failed on time with one of these
# two codes may be filled again under the same approval, once the screen was read again and matches the approved one. A submit never gets this.
def may_refill(write, same_screen):
    return same_screen and write["type"] == "INPUT" and write["status"] == "FAILED" and write["errorCode"] in {"ELEMENT_NOT_FOUND", "PAGE_LOAD_FAILED"}

def expected_resume(case):
    def answer(http, code=None, status=None, unknown=None, queued=0):
        body = {"taskId": 35, "status": status, "reconciliationRequired": unknown} if status else None
        return {"httpStatus": http, "code": code, "body": body, "queued": queued}
    status, approval = case["taskStatus"], case["approval"]
    if approval is not None:
        require(case["outcomeUnknown"] == needs_confirmation(approval["writes"], case["reconciliationRequired"], guarantee=case["startedGuarantee"]), "Unknown outcome comes from stored writes")
    if case["deviceId"] not in (None, case["requestDeviceId"]):
        return answer(409, "DEVICE_MISMATCH")
    if status in RUNNING:
        return answer(200, status=status, unknown=case["outcomeUnknown"])
    if status != "AWAITING_APP":
        return answer(409, "INVALID_STATE")
    if at(case["now"]) >= at(case["expiresAt"]):
        return answer(409, "INVALID_STATE")
    approved = approval is not None and approval["planVersion"] == approval["latestPlanVersion"] \
        and not approval["discarded"] and not any(is_used_up(w, case["startedGuarantee"]) for w in approval["writes"])
    executing = case["outcomeUnknown"] or approved
    return answer(202, status="EXECUTING" if executing else "PLANNING", unknown=case["outcomeUnknown"], queued=1)

def expected_confirmation_read(case):
    return {"issue": case["taskStatus"] == "CANCELED" and case["reconciliationRequired"] and case["sitePermission"] == "ALLOWED"
            and case["type"] == "READ" and not case["isWrite"] and case["sentWriteSettled"] and case["confirmationReadsDelivered"] == 0
            and not (case["reallowedAfterWrite"] or case["otherTaskCommandDelivered"] or case["confirmationPeriodOver"])}

# "proposed" is the Q16 follow-up ticket, not part of 1.3.0. Only "current" may be implemented.
# "plans" only records the states of the plans. A replaced or closed plan does not end the confirmation, so the answer does not depend on it (C, 2027-01-02).
def expected_revocation(case):
    running = case["taskStatus"] == "EXECUTING" or any(w["status"] == "SENT" for w in case["writes"])
    current = 409 if running or case["reconciliationRequired"] else 204
    settled = all(w["status"] != "SENT" or w["result"] is not None for w in case["writes"])
    return {"current": current, "proposed": 204 if case["taskStatus"] in {"CANCELED", "EXPIRED"} and settled else current}

# What develop does now (HEDGEV2-39). It looks at the saved flag only, so a submit that may have run is missed until the flag is saved, and its records are erased.
# C raised it on 2027-01-02. What to answer then is undecided, so such a case is refused. An ended task never blocks the deletion.
def expected_account_deletion(case):
    active = case["taskStatus"] not in TERMINAL
    if active and (case["taskStatus"] == "EXECUTING" or case["reconciliationRequired"]):
        return {"httpStatus": 409, "code": "EXECUTION_IN_PROGRESS", "recordsKept": True}
    require(not active or not any(w["type"] == "CLICK" and judge_write(w) != "SETTLED" for w in case["writes"]), "Deleting the account before the flag is saved is undecided")
    return {"httpStatus": 204, "code": None, "recordsKept": False}

def expected_phone_start(case):
    if case["record"] == "RESULT_SAVED":
        return {"execute": False, "report": "SAVED_RESULT"}
    if case["isWrite"] and case["record"] in {"STARTED", "UNREADABLE"}:
        return {"execute": False, "report": "RESULT_UNKNOWN"}
    if case["remaining"] in {"NONE", "TOO_SHORT"}:
        return {"execute": False, "report": "COMMAND_EXPIRED"}
    if case["isWrite"] and not case["canSaveStarted"]:
        return {"execute": False, "report": "PAGE_LOAD_FAILED"}
    return {"execute": True, "report": None}

# Waiting before the claim uses up the same 30 seconds. The margin and the minimum are samples until D measures them.
def expected_execution_budget(case):
    budget = COMMAND_LIFETIME_MS - case["sinceCreatedMs"] - case["sendMarginMs"]
    if budget < case["minimumMs"]:
        return {"start": False, "limitMs": None, "report": "COMMAND_EXPIRED"}
    return {"start": True, "limitMs": min(case["stepLimitMs"], budget), "report": None}

# The conditional update: only an unfinished command past its limit changes, and only once.
def expected_timeout(case, command):
    due = case["status"] in {"PENDING", "SENT"} and at(case["now"]) >= at(command["expiresAt"])
    if not due:
        return {"changedRows": 0, "status": case["status"], "errorCode": case["errorCode"], "completedAt": case["completedAt"]}
    expired = {"type": command["type"], "isWrite": command["isWrite"], "sent": case["status"] == "SENT", "result": case["lateResult"]}
    return {"changedRows": 1, "status": "TIMEOUT", "errorCode": expired_code(expired), "completedAt": case["now"]}

# What the loop sees of a command. A late screen is evidence for the server only.
def expected_history_step(case):
    if case["completedAt"] is None:
        return {"inHistory": False, "errorCode": None, "page": None}
    return {"inHistory": True, "errorCode": case["errorCode"], "page": None if case["status"] == "TIMEOUT" else case["storedPage"]}

# What the model is told about a failed submit (A proposed on 2027-01-02, B made it a candidate). The model does not know the delivery count, so a submit that may have run is told as RESULT_UNKNOWN.
# Only the record given to the model changes: the stored code stays as the phone answered, and the apps see nothing new. A field, a link and a failure after one delivery keep their code.
# The model may ignore it, so this is not what prevents a second submit.
# The cases here were answered before the limit, so the stored code is the phone's answer.
def expected_model_history_code(case):
    stored, result = case["storedErrorCode"], case["result"]
    require(result is None or stored == result["errorCode"], "The stored code is what the phone answered")
    write = {"type": case["type"], "sent": case["deliveries"] != 0, "result": result, "deliveries": case["deliveries"]}
    told_unknown = case["p2"] and case["isWrite"] and unproven_submit(write)
    return {"storedErrorCode": stored, "modelErrorCode": "RESULT_UNKNOWN" if told_unknown else stored}

# "valuesOnly" shows what accepting approved values and links alone would conclude.
def expected_screen_evidence(case):
    values_only = case["approvedValuesShown"] and case["onlyLinksListed"]
    proven = values_only and case["hasUnavailableItems"] is False and case["agreedEvidence"]
    return {"valuesOnly": "APPLIED" if values_only else "UNKNOWN", "candidate": "APPLIED" if proven else "UNKNOWN"}

def expected_outcome(case):
    before, applied = case["taskStatus"], case["evidence"] == "VERIFIED_READ"
    if case["evidence"] == "CLICK_DONE":  # Unchanged until the follow-up READ
        return {"taskStatus": before, "reconciliationRequired": case["reconciliationRequired"], "newWrite": False}
    if before in TERMINAL:
        return {"taskStatus": before, "reconciliationRequired": not applied, "newWrite": False}
    after = {"VERIFIED_READ": "COMPLETED", "USER_APPLIED": "COMPLETED", "USER_NOT_APPLIED": "FAILED", "USER_UNSURE": "AWAITING_INPUT", "NONE": "AWAITING_INPUT"}[case["evidence"]]
    return {"taskStatus": after, "reconciliationRequired": after == "AWAITING_INPUT", "newWrite": False}

# Merged R3 behaviour: only the practice site has completion evidence, and it needs the page opened by the submit.
# The screen is judged in the transaction that saves the result. An ended task never stores it.
def expected_read_result(case):
    ended = case["taskStatus"] in TERMINAL
    applied = case["onTime"] and case["site"] == "PRACTICE" and case["submitPageKept"] and case["completionShown"] and not case["otherUnresolvedWrites"]
    if ended:
        return {"taskStatus": case["taskStatus"], "reconciliationRequired": not applied, "message": "TEXT", "screenStored": False, "loopCalled": False}
    if not case["onTime"]:
        return {"taskStatus": case["taskStatus"], "reconciliationRequired": True, "message": None, "screenStored": False, "loopCalled": False}
    return {"taskStatus": "COMPLETED" if applied else "AWAITING_INPUT", "reconciliationRequired": not applied,
            "message": "RESULT" if applied else "QUESTION", "screenStored": not applied, "loopCalled": False}

# Only the option chosen on the server's own card counts. It ends the task when nothing else is unresolved.
# last_plan: the last approved plan when it has no write of its own. Otherwise it is the newest plan among the writes.
def judge_answer(option, covered, writes, recorded, guarantee, last_plan=None):
    unresolved = {str(w["commandId"]): w for w in writes if judge_write(w, guarantee) != "SETTLED"}
    if not unresolved:  # A late result settled everything after the card was shown
        return "PLANNING", recorded
    if option not in {"APPLIED", "NOT_APPLIED"}:
        return "AWAITING_INPUT", recorded
    recorded = {**recorded, **{n: option for n in unresolved if n in covered}}
    if any(n not in recorded for n in unresolved):
        return "AWAITING_INPUT", recorded
    latest = max(unresolved, key=lambda n: (unresolved[n]["planVersion"], int(n)))
    require(unresolved[latest]["type"] == "CLICK", "The end of a task that only filled in fields is undecided")
    require(unresolved[latest]["planVersion"] == (last_plan or max(w["planVersion"] for w in writes)), "The end when the last approval was not submitted is undecided")
    return ("COMPLETED" if recorded[latest] == "APPLIED" else "FAILED"), recorded

def expected_user_confirmation(case):
    def answer(http, code=None, status=case["taskStatus"], flag=case["reconciliationRequired"], recorded=case["recorded"], card=case["pendingMessageId"]):
        return {"httpStatus": http, "code": code, "taskStatus": status, "reconciliationRequired": flag, "recorded": recorded,
                "sameCard": status == "AWAITING_INPUT" and card == case["pendingMessageId"], "newWrite": False, "loopCalled": status == "PLANNING"}
    if case["taskUserId"] != case["userId"] or case["taskDeviceId"] not in (None, case["deviceId"]):
        return answer(404, "COMMON_NOT_FOUND")
    if case["taskStatus"] != "AWAITING_INPUT":
        return answer(409, "INVALID_STATE")
    if case["messageId"] != case["pendingMessageId"]:
        return answer(409, "QUESTION_OUTDATED")
    if at(case["now"]) >= at(case["expiresAt"]):
        return answer(409, "INVALID_STATE")
    require((case["optionId"] is None) != (case["text"] is None), "Option or text, not both")
    kind = case.get("card", "SERVER_CONFIRMATION")  # Saved with the card by the server. A case without it is the server's card
    require(kind in {"SERVER_CONFIRMATION", "MODEL_QUESTION"}, "Card kind is the server's own record")
    if kind == "MODEL_QUESTION":  # Back to the loop. No write is judged or recorded, and the flag stays as it is
        require(not needs_confirmation(case["writes"], case["reconciliationRequired"], guarantee=case["startedGuarantee"]), "A model card waits only when no write needs confirmation")
        return answer(202, status="PLANNING")
    status, recorded = judge_answer(case["optionId"], [str(n) for n in case["cardCommandIds"]], case["writes"], case["recorded"], case["startedGuarantee"], case.get("lastApprovedPlan"))
    next_card = status == "AWAITING_INPUT" and recorded != case["recorded"]
    return answer(202, status=status, flag=status == "AWAITING_INPUT", recorded=recorded, card=None if next_card else case["pendingMessageId"])

# D's proposal (12/31): the app cannot tell the server's card from a question and lets the user type on both.
# Typed text on the server's card is never read as an option. The card, its limit, the flag and the records stay, and a notice asks for a button.
def expected_typed_answer(case):
    answer = expected_user_confirmation(case)
    server_card = case.get("card", "SERVER_CONFIRMATION") == "SERVER_CONFIRMATION"
    notice = answer["httpStatus"] == 202 and answer["sameCard"] and server_card and case["text"] is not None
    return {**answer, "notice": "TEXT" if notice else None, "expiresAt": case["expiresAt"]}

def confirmation_over(sent_times, now, day):
    return now >= min(sent_times) + day

# A canceled task leaves the list after 24 hours. Its flag, commands and messages stay.
def expected_active_task(case):
    listed = case["taskStatus"] not in TERMINAL
    if case["taskStatus"] == "CANCELED" and case["reconciliationRequired"]:
        listed = not confirmation_over([at(t) for t in case["unresolvedWritesSentAt"]], at(case["now"]), timedelta(days=1))
    return {"listed": listed, "reconciliationRequired": case["reconciliationRequired"]}

def expected_briefing(case):
    now = at(case["now"]).astimezone(KST)
    clock = time.fromisoformat(case["briefingTime"])
    require(time(7) <= clock < time(22), "Briefing time is outside the night")
    due_at = datetime.combine(now.date(), clock, KST)
    changed = case["settingChangedAt"] or case.get("userCreatedAt")
    key = f"BRIEFING:{now.date()}"
    create = case["enabled"] and due_at <= now < due_at + LATENESS and (changed is None or due_at > at(changed)) and key not in case["existingKeys"]
    return {"create": create, "dedupKey": key if create else None}

# Only settings that move the briefing count. Saving the same values does not.
def expected_setting_change(case):
    moved = any(case["before"][k] != case["after"][k] for k in ("briefingEnabled", "briefingTime"))
    return {"changedAt": case["now"] if moved else case["changedAt"]}

def push_deadline(slot):
    slot = at(slot).astimezone(KST)
    return min(slot + LATENESS, datetime.combine(slot.date(), time(22), KST))

def expected_briefing_result(case):
    push = case["hasContent"] and case["enabled"] and at(case["now"]) < push_deadline(case["slot"])
    return {"taskStatus": "COMPLETED", "listed": False, "message": case["hasContent"], "pushRequested": push}

def expected_send_limit(case):
    require(all(x["outcome"] in {"RESERVED", "NOT_SENT", "UNKNOWN", "ACCEPTED", "REJECTED"} for x in case["sent"]), "Known send outcome")
    if case["kind"] == "APP_REQUIRED":
        return {"withinLimit": True}
    today = at(case["now"]).astimezone(KST).date()
    counted = [x for x in case["sent"] if x.get("kind") != "APP_REQUIRED" and x["outcome"] in COUNTED and at(x["sentAt"]).astimezone(KST).date() == today]
    return {"withinLimit": len(counted) < DAILY_LIMIT}

# Reserve in one short transaction, call Expo outside it, then record the outcome in another.
def run_reservations(case):
    rows = {}
    for e in case["events"]:
        row = rows.get(e["key"])
        if e["do"] == "RESERVE":
            today = at(e["now"]).astimezone(KST).date()
            used = sum(r["outcome"] in COUNTED and r["day"] == today and r["proactive"] for r in rows.values())
            free = row is None or row["outcome"] == "NOT_SENT"
            reserved = free and (not e["proactive"] or case["sentBefore"] + used < DAILY_LIMIT)
            if reserved:
                rows[e["key"]] = {"outcome": "RESERVED", "day": today, "proactive": e["proactive"]}
            require(e["expect"] == {"reserved": reserved}, f"{case['case']}: reserve")
        else:
            require(e["do"] == "OUTCOME" and row["outcome"] == "RESERVED" and e["outcome"] in {"NOT_SENT", "UNKNOWN", "ACCEPTED", "REJECTED"}, "Outcome of a reservation")
            row["outcome"] = e["outcome"]
    counted = case["sentBefore"] + sum(r["outcome"] in COUNTED and r["proactive"] for r in rows.values())
    return {"counted": counted, "outcomes": {k: r["outcome"] for k, r in rows.items()}, "taskStatus": case["taskStatus"]}

# A fixed device is never replaced. "updatedAt" only breaks a tie between tokens; it is not the last use.
def expected_push_target(case):
    mine = [d for d in case["devices"] if d["userId"] == case["userId"] and d["token"] is not None]
    if case["deviceId"] is not None:
        mine = [d for d in mine if d["id"] == case["deviceId"]]
    chosen = max(mine, key=lambda d: (at(d["updatedAt"]), d["id"]), default=None)
    return {"deviceId": chosen and chosen["id"], "token": chosen and chosen["token"], "savedToTask": False}

# Counted by the server when it marks a command as sent. An unknown count (older rows) proves nothing.
def expected_delivery_evidence(case):
    count, result = case["deliveries"], case["result"]
    require(count is None or count >= 0, "Delivery count")
    require(count != 0 or result is None, "A command that was never delivered has no result")  # null is an unknown count, not zero
    status = "PENDING" if count == 0 else "SENT" if result is None else result["status"]
    write = {"type": case["type"], "sent": count != 0, "result": result, "status": status,
             "errorCode": (result or {}).get("errorCode"), "deliveries": count}
    return {"judgement": judge_write(write), "approvalUsedUp": is_used_up(write)}

# One card asks about one target (review candidate. A and C agreed with the basis on 2027-01-02, D not answered). "target" is the server's own conclusion, not a field: writes share a card only when it is equal and they belong to the same approval.
# null means the server could not tell, so that write gets its own card. This basis is a candidate. A case without "target" has one target, as before.
# A field does not decide the end, so it is recorded with the first card.
def confirmation_cards(writes, guarantee=True):
    unresolved = [w for w in writes if judge_write(w, guarantee) != "SETTLED"]
    cards = {}
    for w in unresolved:
        if w["type"] == "CLICK":
            target = w.get("target", "")
            cards.setdefault(("UNKNOWN", w["commandId"]) if target is None else ("SAME", target, w.get("planVersion") if target else None), []).append(w["commandId"])
    first = next(iter(cards), None)
    return [[w["commandId"] for w in unresolved if w["commandId"] in asked or (key == first and w["type"] == "INPUT")] for key, asked in cards.items()]

# True when the user could not tell two submits apart, answered them differently, and swapping the two answers would change the end (C proposed and A agreed on 2027-01-02, D not answered).
# Then which one decides the end is unknown, so the task waits. When the swap changes nothing, the task ends with the last answer.
# The last approval may have several cards. Whether the newest one decides or any applied one is enough is undecided, so a task where that matters is refused.
def answers_cannot_be_matched(cards, looks, writes, recorded):
    plan = {w["commandId"]: w["planVersion"] for w in writes if w["type"] == "CLICK"}
    clicks = [[n for n in card if n in plan] for card in cards]
    answers = [recorded[str(card[0])] for card in clicks]
    last = [i for i, card in enumerate(clicks) if any(plan[n] == max(plan.values()) for n in card)]
    newest = max(last, key=lambda i: max(clicks[i]))
    def swaps_change(end):
        for i, j in itertools.combinations(range(len(cards)), 2):
            swapped = list(answers)
            swapped[i], swapped[j] = answers[j], answers[i]
            if looks[i] == looks[j] and end(swapped) != end(answers):
                return True
        return False
    newest_decides, any_decides = (lambda x: x[newest] == "APPLIED"), (lambda x: any(x[i] == "APPLIED" for i in last))
    by_newest = swaps_change(newest_decides)
    require(by_newest == swaps_change(any_decides) and (by_newest or newest_decides(answers) == any_decides(answers)), "Which submit of the last approval decides the end is undecided")
    return by_newest

# Asks the cards in turn. Every card keeps the limit of the first one. An answer counts only for the writes of its own card.
# When the answers cannot be matched to the submits, the task does not end. The last card stays, and only its answer can be changed.
def run_confirmation_cards(case):
    guarantee, writes, cards = case["startedGuarantee"], case["writes"], confirmation_cards(case["writes"], case["startedGuarantee"])
    shown = {w["commandId"]: w["shownAs"] for w in writes if w["type"] == "CLICK"}
    looks = [shown[next(n for n in card if n in shown)] for card in cards]
    limit = at(case["firstCardAt"]) + timedelta(hours=24)
    status, recorded, number = "AWAITING_INPUT", {}, 1
    for e in case["events"]:
        http, code, now = 202, None, at(e["now"])
        if e["do"] == "EXPIRE_WAIT":
            http = None
            if status == "AWAITING_INPUT" and now >= limit:
                status = "EXPIRED"
        elif status != "AWAITING_INPUT":
            http, code = 409, "INVALID_STATE"
        elif e["card"] != number:
            http, code = 409, "QUESTION_OUTDATED"
        elif now >= limit:
            http, code = 409, "INVALID_STATE"
        else:
            before = recorded
            status, recorded = judge_answer(e["option"], [str(n) for n in cards[number - 1]], writes, recorded, guarantee, case.get("lastApprovedPlan"))
            if status == "AWAITING_INPUT":
                number += recorded != before
            elif answers_cannot_be_matched(cards, looks, writes, recorded):
                status = "AWAITING_INPUT"
        waiting = status == "AWAITING_INPUT"
        flag = waiting or status == "EXPIRED"
        answer = {"httpStatus": http, "code": code, "taskStatus": status, "reconciliationRequired": flag, "card": number if waiting else None,
                  "about": cards[number - 1] if waiting else [], "expiresAt": limit.isoformat() if waiting else None}
        require(e["expect"] == answer, f"{case['case']} at {e['now']}")
    done = {"cards": cards, "recorded": recorded, "taskStatus": status, "reconciliationRequired": flag, "newWrite": False}
    answers = {(look, recorded.get(str(card[0]))) for card, look in zip(cards, looks)}
    if status in {"COMPLETED", "FAILED"} and any((look, "APPLIED") in answers and (look, "NOT_APPLIED") in answers for look in looks):
        done["notice"] = "EARLIER_RESULT_NOT_MATCHED"  # The end is sure, but which of the earlier look-alikes was applied is not. The notice must not name one (C)
    return done

# One card, not two: the model's own question is not shown beside the server's confirmation card.
def expected_model_question(case):
    require(case["tool"] == "QUESTION", "Only a model QUESTION is replaced")
    guarantee = case["startedGuarantee"]
    if not needs_confirmation(case["writes"], case["reconciliationRequired"], guarantee=guarantee):
        return {"card": "MODEL_QUESTION", "about": [], "cards": 1, "taskStatus": "AWAITING_INPUT", "reconciliationRequired": False}
    unresolved = [w for w in case["writes"] if judge_write(w, guarantee) != "SETTLED"]
    if only_fields_unknown(case["writes"], guarantee):  # No card and no loop. The server ends the task and says the fields may have changed
        return {"card": None, "about": [], "cards": 0, "taskStatus": "FAILED", "reconciliationRequired": False, "notice": "TEXT"}
    require(any(w["type"] == "CLICK" for w in unresolved), "The end of a task that only filled in fields is undecided")
    return {"card": "SERVER_CONFIRMATION", "about": confirmation_cards(case["writes"], guarantee)[0], "cards": 1,
            "taskStatus": "AWAITING_INPUT", "reconciliationRequired": True}

# P2 candidate (B proposed, A, C and D agreed with the direction, 2027-01-02). "Nothing was submitted" is said only when no submit can have run. C reproduced the wrong notice on a phone.
def expected_end_notice(case):
    def may_have_run(write):
        return write["type"] == "CLICK" and (write.get("confirmed", False) or judge_write(write, case["startedGuarantee"]) != "SETTLED")
    return {"maySayNotSubmitted": not any(may_have_run(w) for w in case["writes"])}

# A rejection of an old token must not erase a token registered since.
def expected_token_invalidation(case):
    same = case["currentToken"] is not None and case["currentToken"] == case["sentToken"]
    return {"clearToken": case["unregistered"] and same}

# The briefing text comes from A's own method. The agent loop is not called, so no request text is needed.
def expected_briefing_write(case):
    written = case["written"]
    require(written is None or written.strip(), "Blank briefing text is undecided")
    return {"taskStatus": "COMPLETED", "message": written is not None, "loopCalled": False, "originalRequest": None}

# Answering a briefing starts a new task on the phone that answered. The briefing itself stays ended.
def expected_briefing_reply(case):
    require(case["briefingTaskStatus"] == "COMPLETED", "A briefing is already ended")
    return {"newTask": True, "deviceId": case["replyDeviceId"], "briefingTaskStatus": "COMPLETED", "writeNeedsApproval": True}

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


# The INPUT exception is never on while P2 is off (B proposed, A and C agreed on 2027-01-02), nor while the server cannot check every condition of it.
# "rereadChecked": whether the server makes sure the screen was read again after the failure. Neither develop nor the server candidate does (HEDGEV2-40).
# This judges the settings only. develop's present reuse stays until P2, and P2 may come without the reread check (A and C agreed on 2027-01-02).
def expected_rollout(case):
    return {"allowed": not case["fieldException"] or (case["p2"] and case.get("rereadChecked", True))}

# Replays events in order, so rules that depend on earlier commands are checked together. "t" is seconds.
def run_sequence(case, types):
    guarantee, commands = case["startedGuarantee"], {}
    counted = True  # every sequence counts its own CLAIM events
    task = {"status": "EXECUTING", "flag": False, "waitUntil": None, "allowed": True, "allowedAt": -1, "otherTaskAt": None, "cancel": None, "recorded": {}, "sameScreen": False, "notices": []}

    def writes():
        followed = {c["continues"] for c in commands.values()}
        return [{**c, "stoppedMidway": c["hasMoreInputs"] and c["id"] not in followed} for c in commands.values() if c["isWrite"]]
    def judge(ended=False):
        task["flag"] = needs_confirmation(writes(), task["flag"], ended, guarantee)
    def add(number, type, is_write, t, **more):
        commands[number] = {"id": number, "type": type, "isWrite": is_write, "expiresAt": t + 30, "sent": False, "sentAt": None, "result": None,
                            "status": "PENDING", "errorCode": None, "hasMoreInputs": False, "continues": None, "confirmation": False, **more}
        return commands[number]
    def end(status):
        judge()
        task.update(status=status, waitUntil=None)
        for c in commands.values():
            if c["status"] == "PENDING":
                c["status"] = "CANCELED"

    # P2 looks at every write of the task, not at the saved flag or the writes of one approval (C proposed and A agreed on 2027-01-02, D not answered).
    # The flag is saved at the first check, not when P2 is turned on (B proposed, C agreed on 2027-01-02). "but": the command being delivered does not stop itself.
    def writes_blocked(but=None):
        if task["status"] not in TERMINAL and any(unproven_submit(w, guarantee) for w in writes()):
            task["flag"] = True
        return task["flag"] or needs_confirmation([w for w in writes() if w["id"] != but], False, guarantee=guarantee)

    def end_fields_only():  # D01. The flag is cleared because nothing was submitted (B's proposal)
        end("FAILED")
        task.update(flag=False, card=None)
        return {"card": None, "about": [], "notice": "TEXT"}

    def issue(e, t):
        type, is_write = types[e["id"]] if e["id"] in types else (e["type"], e["isWrite"])
        if is_write:
            allowed = task["status"] in {"APPROVED", "EXECUTING"} and not writes_blocked()
            followed = [w for w in writes() if w["id"] != e.get("continues") and not w.get("replaced")]
            before = [w for w in writes() if w["id"] == e.get("continues")]
            # A submit that failed without evidence keeps the exception out even while the flag is off (C)
            reread = task["sameScreen"] and not any(w["type"] == "CLICK" and judge_write(w, guarantee) != "SETTLED" for w in writes())
            allowed = allowed and not any(is_used_up(w, guarantee) and not may_refill(w, reread) for w in followed) and all(w["status"] == "DONE" for w in before)
        else:
            allowed = task["status"] in RUNNING
        if allowed:
            add(e["id"], type, is_write, t, hasMoreInputs=e.get("hasMoreInputs", False), continues=e.get("continues"))
        return {"issued": allowed}

    def claim(e, t):
        ended = task["status"] in TERMINAL
        if not ended and not e.get("rolledBack"):
            end_held_writes()
        unresolved = [w for w in writes() if judge_write(w, guarantee) != "SETTLED"]
        moved = bool(unresolved) and task["otherTaskAt"] is not None and task["otherTaskAt"] > min(w["sentAt"] for w in unresolved)
        may_repeat = task["flag"] and task["allowed"] and not moved
        waiting = [c for c in commands.values() if c["status"] in {"SENT", "PENDING"} and t < c["expiresAt"]
                   and (c["confirmation"] and may_repeat if ended else task["status"] in RUNNING)]
        waiting = [c for c in waiting if not (c["isWrite"] and writes_blocked(c["id"]))]  # Sent once before P2 was turned on. A read still goes
        waiting.sort(key=lambda c: (c["status"] != "SENT", c["id"]))
        if not waiting and unresolved:
            first = min(w["sentAt"] for w in unresolved)
            may_read = expected_confirmation_read({
                "taskStatus": task["status"], "reconciliationRequired": task["flag"], "sitePermission": "ALLOWED" if task["allowed"] else "REVOKED",
                "type": "READ", "isWrite": False, "sentWriteSettled": all(w["status"] != "SENT" or w["result"] for w in unresolved),
                "confirmationReadsDelivered": sum(c["confirmation"] for c in commands.values()), "reallowedAfterWrite": task["allowedAt"] > first,
                "otherTaskCommandDelivered": moved, "confirmationPeriodOver": confirmation_over([w["sentAt"] for w in unresolved], t, DAY)})
            if may_read["issue"] and not e.get("rolledBack"):
                waiting = [add(e["newId"], "READ", False, t, confirmation=True)]
        if not waiting:
            return {"delivered": None}
        command = waiting[0]
        if e.get("rolledBack"):  # The delivery record and its count are saved together, so a rollback keeps neither
            return {"delivered": None}
        command.update(status="SENT", sent=True, sentAt=t if command["sentAt"] is None else command["sentAt"])
        if counted:
            command["deliveries"] = command.get("deliveries", 0) + 1
        return {"delivered": command["id"]}

    def result(e, t):
        command, answer = commands[e["id"]], {"status": e["status"], "errorCode": e["errorCode"]}
        if command["result"] is not None:
            return {"httpStatus": 204 if command["result"] == answer else 409}
        command["result"] = answer
        late = command["status"] != "SENT" or t >= command["expiresAt"]
        if not late:
            command.update(status=e["status"], errorCode=e["errorCode"])
            if e["status"] == "FAILED":
                task["sameScreen"] = False  # Only a read after the failure counts
            elif command["type"] == "READ":
                task["sameScreen"] = e.get("sameScreen", False)  # The server's own comparison with the approved screen. Not compared means not the same
        unresolved = [c for c in commands.values() if c["isWrite"] and judge_write(c, guarantee) != "SETTLED"]
        verdict = None if late else e.get("verdict")  # A late screen never clears the flag
        if verdict == "APPLIED" and len(unresolved) == 1 and unresolved[0]["type"] == "CLICK":
            unresolved[0]["confirmed"] = True
            if task["status"] not in TERMINAL:
                task.update(status="COMPLETED", flag=False)
        elif verdict == "UNKNOWN" and task["status"] not in TERMINAL and only_fields_unknown(writes(), guarantee):
            if needs_confirmation(writes(), task["flag"], guarantee=guarantee):  # C. A field that failed without evidence does not raise the flag, so the task goes on
                end_fields_only()  # The server would ask here. About fields only it does not
        elif verdict == "UNKNOWN" and unresolved and needs_confirmation(writes(), task["flag"], guarantee=guarantee) and task["status"] not in TERMINAL:  # C. The same check in both branches
            task.update(status="AWAITING_INPUT", flag=True, waitUntil=t + DAY)
            task["card"] = "SERVER_CONFIRMATION"
        if task["status"] in TERMINAL:
            judge(ended=True)
        elif not late and (e["errorCode"] == "RESULT_UNKNOWN" or (command["isWrite"] and e["status"] == "FAILED" and unproven_submit(command, guarantee))):
            task["flag"] = True
        return {"httpStatus": 204}

    def expire(e, t):
        due = [c for c in commands.values() if c["status"] in {"PENDING", "SENT"} and t >= c["expiresAt"]]
        for c in due:
            c.update(status="TIMEOUT", errorCode=expired_code(c))
        if due:
            ended = task["status"] in TERMINAL
            judge(ended)
            if not ended and due[-1]["id"] == list(commands)[-1]:
                task.update(status="AWAITING_APP", waitUntil=t + DAY)
        return {"expired": {str(c["id"]): c["errorCode"] for c in due}}

    def cancel(e, t):
        if e.get("sameKey"):
            return dict(task["cancel"])
        require(task["status"] not in TERMINAL, "Only an active task is canceled")
        end("CANCELED")
        task["cancel"] = {"status": "CANCELED", "reconciliationRequired": task["flag"]}
        return dict(task["cancel"])

    def resume(e, t):
        require(task["status"] == "AWAITING_APP" and t < task["waitUntil"], "Only a waiting task resumes")
        judge()
        usable = not any(is_used_up(w, guarantee) for w in writes())
        task.update(status="EXECUTING" if task["flag"] or usable else "PLANNING", waitUntil=None)
        return {"status": task["status"], "reconciliationRequired": task["flag"]}

    def end_wait(e, t):
        if task["waitUntil"] is not None and t >= task["waitUntil"]:
            end("EXPIRED")
        return {"status": task["status"], "reconciliationRequired": task["flag"]}

    def ask(e, t):
        if e.get("by") != "MODEL" and needs_confirmation(writes(), task["flag"], guarantee=guarantee) and only_fields_unknown(writes(), guarantee):
            return end_fields_only()
        task.update(status="AWAITING_INPUT", waitUntil=t + DAY)
        task["card"] = "SERVER_CONFIRMATION"  # Unless the model's own question is shown as it is
        if e.get("by") == "MODEL":
            asked = [{**w, "commandId": w["id"]} for w in writes()]
            card = expected_model_question({"tool": "QUESTION", "writes": asked, "reconciliationRequired": task["flag"], "startedGuarantee": guarantee})
            if card["card"] is None:
                return end_fields_only()
            task["flag"] = card["reconciliationRequired"]
            task["card"] = card["card"]
            return {"card": card["card"], "about": card["about"]}

    def reply(e, t):
        if task["status"] != "AWAITING_INPUT" or t >= task["waitUntil"]:
            return {"httpStatus": 409, "code": "INVALID_STATE"}
        if task["card"] == "MODEL_QUESTION":  # The kind saved with the card decides, not the option. No write is judged again
            require(not needs_confirmation(writes(), task["flag"], guarantee=guarantee), "A model card waits only when no write needs confirmation")
            task.update(status="PLANNING", waitUntil=None)
            return {"status": task["status"], "reconciliationRequired": task["flag"]}
        answered = [{**w, "commandId": w["id"], "planVersion": 1 if w.get("replaced") else 2} for w in writes()]  # replaced: an earlier approval
        status, task["recorded"] = judge_answer(e["option"], [str(n) for n in e["about"]], answered, task["recorded"], guarantee, last_plan=2)
        if status != "AWAITING_INPUT":
            task.update(status=status, flag=False, waitUntil=None)
        return {"status": task["status"], "reconciliationRequired": task["flag"]}

    # A submit that failed without evidence counts before the flag is saved (C agreed under conditions on 2027-01-02). The user still sees only the approval card, so that task is canceled with a notice.
    # Any other active task is refused, as if the flag had been saved. A refusal saves nothing. A submit that answered DONE is not changed here. All commands and plans here belong to the revoked site.
    def revoke(e, t):
        found = task["status"] not in TERMINAL and any(unproven_submit(w, guarantee) for w in writes())
        waiting_plan = task["status"] == "AWAITING_APPROVAL"
        answer = expected_revocation({"taskStatus": task["status"], "reconciliationRequired": task["flag"] or (found and not waiting_plan), "writes": writes()})["current"]
        if answer == 204:
            task["allowed"] = False
            if found:  # Two facts, not one: the earlier submit is unknown, and the content of the card was not submitted (C)
                task["notices"] += ["EARLIER_SUBMIT_UNKNOWN", "CLOSED_PLAN_NOT_SUBMITTED"]
            if task["status"] not in TERMINAL:
                end("CANCELED")
        return {"httpStatus": answer}

    def allow(e, t):
        task.update(allowed=True, allowedAt=t)

    def new_approval(e, t):  # P2 candidate (B proposed, A, C and D agreed with the direction, 2027-01-02). No new plan is approved while a write waits for confirmation, and an ended task is not revived
        approved = task["status"] in RUNNING and not needs_confirmation(writes(), task["flag"], guarantee=guarantee)
        if approved:
            for c in commands.values():
                c["replaced"] = True  # The writes of the replaced plan do not use up the new approval
                if c["isWrite"] and c["status"] == "PENDING":
                    c["status"] = "CANCELED"
            task["status"] = "EXECUTING"
        return {"approved": approved}

    # Review candidate (D's condition on 2027-01-01, C agreed under conditions and A agreed with them on 2027-01-02). A waiting approval card is closed, not only refused, once a write needs confirmation.
    # The change stays even when the request is answered with 409. The 24 hours of the approval come first (C): after them nothing is changed here and the expiry ends the task.
    # 24 hours from the change for the first card is C's proposal and a candidate (A agreed on 2027-01-02, D not answered). The next cards keep that limit. The stored state of the closed plan is undecided.
    def close_pending_plan(t):
        if task["status"] != "AWAITING_APPROVAL" or t >= task["waitUntil"] or not needs_confirmation(writes(), task["flag"], guarantee=guarantee):
            return
        require(not only_fields_unknown(writes(), guarantee), "A waiting approval beside unknown fields only is undecided")
        task.update(status="AWAITING_INPUT", flag=True, card="SERVER_CONFIRMATION", plan=None, waitUntil=t + DAY)
        task["notices"].append("CLOSED_PLAN_NOT_SUBMITTED")  # Saved once with the change, so a later COMPLETED is not read as the closed plan (C)
    def check_plan(e, t):
        close_pending_plan(t)
        if task["status"] == "AWAITING_APPROVAL":
            return {"card": "PLAN", "about": []}
        return {"card": task["card"], "about": confirmation_cards([{**w, "commandId": w["id"]} for w in writes()], guarantee)[0]}
    def decide(e, t):
        close_pending_plan(t)
        if task["status"] != "AWAITING_APPROVAL" or t >= task["waitUntil"]:
            return {"httpStatus": 409, "code": "INVALID_STATE", "taskStatus": task["status"], "reconciliationRequired": task["flag"]}
        require(e["planVersion"] == task["plan"] and e["decision"] in {"APPROVE", "REJECT"}, "Decision on the waiting plan")
        if e["decision"] == "REJECT":
            end("REJECTED")
        else:
            for c in commands.values():
                c["replaced"] = True
            task.update(status="APPROVED", waitUntil=None)
        return {"httpStatus": 200 if e["decision"] == "REJECT" else 202, "code": None, "taskStatus": task["status"], "reconciliationRequired": task["flag"]}

    def turn_on_p2(e, t):  # Nothing is saved here. C withdrew that on 2027-01-02: a waiting approval would get the flag without a confirmation card
        return {"status": task["status"], "reconciliationRequired": task["flag"]}
    def check_task(e, t):
        waiting = task["status"] in {"AWAITING_APPROVAL", "AWAITING_INPUT"}
        card = "PLAN" if task["status"] == "AWAITING_APPROVAL" else task["card"] if waiting else None
        cards = confirmation_cards([{**w, "commandId": w["id"]} for w in writes()], guarantee) if card == "SERVER_CONFIRMATION" else []
        about = next((c for c in cards if any(str(n) not in task["recorded"] for n in c)), [])
        return {"status": task["status"], "reconciliationRequired": task["flag"], "card": card, "about": about, "waitUntil": task["waitUntil"], "notices": list(task["notices"])}

    # A held write is ended at once when it would be delivered, not after 30 seconds (B proposed, A and C agreed on 2027-01-02).
    # Only a write that was never sent is canceled. One that was sent may have run.
    def end_held_writes():
        held = [c for c in commands.values() if c["isWrite"] and c["status"] == "PENDING" and writes_blocked(c["id"])]
        for c in held:
            c["status"] = "CANCELED"
        return held
    def cancel_held(e, t):
        writes_blocked()  # Judging the task saves the flag, whether or not a write is held
        return {"canceled": [c["id"] for c in end_held_writes()], "reconciliationRequired": task["flag"]}

    def other_task(e, t):
        task["otherTaskAt"] = t

    steps = {"ISSUE": issue, "CLAIM": claim, "RESULT": result, "EXPIRE_COMMANDS": expire, "CANCEL": cancel, "RESUME": resume,
             "EXPIRE_WAIT": end_wait, "ASK_USER": ask, "ANSWER": reply, "REVOKE": revoke, "ALLOW": allow, "OTHER_TASK_COMMAND": other_task, "NEW_APPROVAL": new_approval,
             "CHECK_PENDING_PLAN": check_plan, "DECIDE": decide, "TURN_ON_P2": turn_on_p2, "CHECK_TASK": check_task, "CANCEL_HELD_WRITES": cancel_held}
    for old in case.get("history", []):
        if old.get("pending"):  # Made but not delivered yet
            add(old["id"], old["type"], old["isWrite"], old["t"])
            continue
        add(old["id"], *types.get(old["id"], (old.get("type"), old.get("isWrite"))), old["t"], sent=True, sentAt=old["t"], result=old["result"],
            **(old["result"] or {"status": "SENT", "errorCode": None}), **{k: old[k] for k in ("deliveries", "replaced", "target") if k in old})  # replaced: a write of an earlier approval
    if "pendingPlan" in case:  # The card was saved before the write was found to need confirmation
        task.update(status="AWAITING_APPROVAL", plan=case["pendingPlan"], waitUntil=DAY)
    elif case.get("flagNotSaved"):  # Approved and running before P2 was turned on
        task["status"] = case["start"]
    elif any("deliveries" in old for old in case.get("history", [])):
        judge()  # P2 saves the flag as soon as the failure arrives, so a counted past failure starts with it
    last = 0
    for e in case["events"]:
        require(e["t"] >= last, "Events are in time order")
        last = e["t"]
        answer = steps[e["do"]](e, last)
        require(e.get("expect") == answer or (answer == {"issued": True} and "expect" not in e), f"{case['case']} at {last}: {e['do']}")
    return {"taskStatus": task["status"], "reconciliationRequired": task["flag"]}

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
        "readResults": expected_read_result,
        "userConfirmations": expected_user_confirmation,
        "typedAnswers": expected_typed_answer,
        "activeTasks": expected_active_task,
        "sequences": lambda c: run_sequence(c, {n: (x["type"], x["isWrite"]) for n, x in commands.items()}),
        "fieldExceptionRollout": expected_rollout,
        "phoneStarts": expected_phone_start,
        "executionBudget": expected_execution_budget,
        "timeouts": lambda c: expected_timeout(c, commands[c["commandId"]]),
        "historySteps": expected_history_step,
        "modelHistoryCodes": expected_model_history_code,
        "screenEvidence": expected_screen_evidence,
        "revocations": expected_revocation,
        "accountDeletions": expected_account_deletion,
        "receiptReplays": expected_replay,
        "briefing": expected_briefing,
        "settingChanges": expected_setting_change,
        "briefingResults": expected_briefing_result,
        "dailySendLimit": expected_send_limit,
        "sendReservations": run_reservations,
        "pushTargets": expected_push_target,
        "deliveryEvidence": expected_delivery_evidence,
        "modelQuestions": expected_model_question,
        "confirmationCards": run_confirmation_cards,
        "endNotices": expected_end_notice,
        "tokenInvalidations": expected_token_invalidation,
        "briefingWrites": expected_briefing_write,
        "briefingReplies": expected_briefing_reply,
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
            require(answer in http[name]["responses"], f"Documented response {case['case']}")
    replays = [c for c in cases["receiptReplays"] if c["expected"]["httpStatus"] == 200]
    require(any(c["expected"]["body"]["reconciliationRequired"] != c["current"]["reconciliationRequired"] for c in replays), "Replay differs from current state")

    request_keys = {"taskId", "userId", "deviceId", "kind", "taskVersion", "occurredAt", "notAfter"}
    for name, request in cases["notificationRequests"].items():
        require(set(request) == request_keys, "Notification request keys")
        if request["kind"] == "APP_REQUIRED":
            require(request["deviceId"] is not None and request["notAfter"] is not None, "App request needs device and limit")
        else:
            require(request["kind"] == "BRIEFING_READY", "Notification kind")
            slot = cases["briefingSlots"][name]
            require(at(slot) <= at(request["occurredAt"]), "Briefing is ready after its slot")
            require(at(request["notAfter"]) == push_deadline(slot), "Briefing stops 60 minutes after its slot, or at 22:00 KST")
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
        ("read timeout hides submit", lambda x: find_case(x, "READ_EXPIRES_AFTER_SUBMIT_DONE")["expected"].update(reconciliationRequired=False)),
        ("cancel hides finished submit", lambda x: find_case(x, "CANCEL_AFTER_SUBMIT_DONE")["expected"]["body"].update(reconciliationRequired=False)),
        ("24 hours hide submit", lambda x: find_case(x, "APP_WAIT_EXPIRES_AFTER_SUBMIT_DONE")["expected"].update(reconciliationRequired=False)),
        ("half-filled form keeps approval", lambda x: find_case(x, "RESUME_AFTER_PARTIAL_INPUT_NEEDS_NEW_APPROVAL")["expected"]["body"].update(status="EXECUTING")),
        ("failure without STARTED clears flag", lambda x: find_case(x, "FAILURE_WITHOUT_STARTED_GUARANTEE_KEEPS_FLAG")["expected"].update(reconciliationRequired=False)),
        ("other unknown write is ignored", lambda x: find_case(x, "OTHER_UNKNOWN_WRITE_KEEPS_FLAG")["expected"].update(reconciliationRequired=False)),
        ("canceled task revives", lambda x: find_case(x, "NOT_SUBMITTED_AFTER_CANCEL_CLEARS_FLAG")["expected"].update(taskStatus="PLANNING")),
        ("replayed cancel shows new flag", lambda x: find_case(x, "NOT_SUBMITTED_AFTER_CANCEL_CLEARS_FLAG")["events"][-1]["expect"].update(reconciliationRequired=False)),
        ("second confirmation read", lambda x: find_case(x, "TWO_CLAIMS_DELIVER_ONE_READ")["events"][-1]["expect"].update(delivered=508)),
        ("read again after expiry", lambda x: find_case(x, "DELIVERED_READ_IS_THE_ONLY_CHANCE")["events"][-1]["expect"].update(delivered=508)),
        ("read after site is allowed again", lambda x: find_case(x, "NO_READ_AFTER_REVOKE_AND_ALLOW")["events"][-1]["expect"].update(delivered=507)),
        ("read of another task's page", lambda x: find_case(x, "NO_READ_AFTER_OTHER_TASK_MOVED_PAGE")["events"][-1]["expect"].update(delivered=507)),
        ("write while outcome is unknown", lambda x: find_case(x, "RESUME_CONFIRMS_WITHOUT_NEW_WRITE")["events"][-1].pop("expect")),
        ("lost delivery counts as not sent", lambda x: find_case(x, "LOST_WRITE_DELIVERY_IS_UNKNOWN")["events"][-1]["expect"]["expired"].update({"505": "COMMAND_EXPIRED"})),
        ("result on time at the limit", lambda x: find_case(x, "RESULT_AT_LIMIT_IS_LATE")["events"][-1]["expect"].update(expired={})),
        ("late result wakes task", lambda x: find_case(x, "LATE_FAILURE_WAITS_FOR_RESUME")["events"][4]["expect"].update(status="PLANNING")),
        ("unproven failure clears flag on resume", lambda x: find_case(x, "RESUME_AFTER_UNPROVEN_FAILURE_KEEPS_FLAG")["expected"]["body"].update(reconciliationRequired=False)),
        ("write after unproven late failure", lambda x: find_case(x, "UNPROVEN_LATE_FAILURE_BLOCKS_WRITES")["events"][-1].pop("expect")),
        ("unproven failure keeps approval", lambda x: find_case(x, "UNPROVEN_FAILURE_USES_UP_APPROVAL")["events"][-1].pop("expect")),
        ("click again after STARTED", lambda x: find_case(x, "STARTED_WRITE_IS_NOT_REPEATED")["expected"].update(execute=True, report=None)),
        ("expiry reported before STARTED", lambda x: find_case(x, "STARTED_IS_CHECKED_BEFORE_EXPIRY")["expected"].update(report="COMMAND_EXPIRED")),
        ("start without time to report", lambda x: find_case(x, "NO_TIME_TO_REPORT_RESULT")["expected"].update(execute=True, report=None)),
        ("missing screen field is safe", lambda x: find_case(x, "OLD_APP_WITHOUT_FIELD")["expected"].update(candidate="APPLIED")),
        ("failure notice completes task", lambda x: find_case(x, "FAILURE_NOTICE_WITH_APPROVED_VALUES")["expected"].update(candidate="APPLIED")),
        ("Q16 change applied early", lambda x: find_case(x, "REVOKE_AFTER_CANCELED_WRITE_TIMED_OUT")["expected"].update(current=204)),
        ("revoke while write is running", lambda x: find_case(x, "REVOKE_WHILE_CANCELED_WRITE_RUNS")["expected"].update(proposed=204)),
        ("click completes task", lambda x: find_case(x, "CLICK_DONE_IS_NOT_EVIDENCE")["expected"].update(taskStatus="COMPLETED")),
        ("second resume enqueues", lambda x: find_case(x, "RESUME_TWICE")["expected"].update(queued=1)),
        ("read after revocation", lambda x: find_case(x, "NO_READ_AFTER_REVOCATION")["expected"].update(issue=True)),
        ("unsure answer completes task", lambda x: find_case(x, "USER_IS_NOT_SURE")["expected"].update(taskStatus="COMPLETED")),
        ("free text completes task", lambda x: find_case(x, "FREE_TEXT_IS_NOT_A_CONFIRMATION")["expected"].update(taskStatus="COMPLETED")),
        ("not applied counts as completed", lambda x: find_case(x, "USER_CONFIRMS_NOT_APPLIED")["expected"].update(taskStatus="COMPLETED")),
        ("not applied submits again", lambda x: find_case(x, "USER_CONFIRMS_NOT_APPLIED")["expected"].update(newWrite=True)),
        ("confirmation calls the loop", lambda x: find_case(x, "USER_CONFIRMS_APPLIED")["expected"].update(loopCalled=True)),
        ("partial confirmation ends task", lambda x: find_case(x, "OTHER_WRITE_IS_STILL_UNKNOWN")["expected"].update(taskStatus="COMPLETED")),
        ("partial confirmation clears flag", lambda x: find_case(x, "OTHER_WRITE_IS_STILL_UNKNOWN")["expected"].update(reconciliationRequired=False)),
        ("filled fields end the task", lambda x: find_case(x, "USER_CONFIRMS_APPLIED")["writes"][0].update(type="INPUT", result=None)),
        ("settled write is still confirmed", lambda x: find_case(x, "NOTHING_LEFT_TO_CONFIRM")["expected"].update(taskStatus="COMPLETED")),
        ("answer to an old card", lambda x: find_case(x, "ANSWER_TO_OLD_CARD")["expected"].update(httpStatus=202, code=None)),
        ("answer of another user", lambda x: find_case(x, "ANSWER_OF_OTHER_USER")["expected"].update(httpStatus=202, code=None)),
        ("answer revives canceled task", lambda x: find_case(x, "ANSWER_AFTER_CANCEL")["expected"].update(taskStatus="COMPLETED")),
        ("answer revives expired task", lambda x: find_case(x, "ANSWER_AFTER_EXPIRY")["expected"].update(taskStatus="FAILED")),
        ("second answer changes the end", lambda x: find_case(x, "SECOND_ANSWER_DOES_NOT_CHANGE_THE_END")["events"][-1]["expect"].update(httpStatus=202)),
        ("read repeats after another task", lambda x: find_case(x, "NO_REDELIVERY_AFTER_OTHER_TASK")["events"][-1]["expect"].update(delivered=507)),
        ("late screen clears flag", lambda x: find_case(x, "LATE_READ_SCREEN_KEEPS_FLAG")["expected"].update(reconciliationRequired=False)),
        ("general site values complete task", lambda x: find_case(x, "GENERAL_SITE_IS_UNKNOWN")["expected"].update(taskStatus="COMPLETED")),
        ("ended task stores the screen", lambda x: find_case(x, "CANCELED_READ_IS_JUDGED_WITHOUT_STORING")["expected"].update(screenStored=True)),
        ("lost page counts as evidence", lambda x: find_case(x, "CANCELED_READ_WITHOUT_SUBMIT_PAGE")["expected"].update(reconciliationRequired=False)),
        ("canceled task stays listed", lambda x: find_case(x, "CANCELED_AT_24H")["expected"].update(listed=True)),
        ("leaving the list clears flag", lambda x: find_case(x, "CANCELED_AT_24H")["expected"].update(reconciliationRequired=False)),
        ("latest write extends the period", lambda x: find_case(x, "EARLIEST_WRITE_SETS_THE_PERIOD")["expected"].update(listed=True)),
        ("read at 24 hours", lambda x: find_case(x, "NO_READ_AFTER_CONFIRMATION_PERIOD")["events"][-1]["expect"].update(delivered=507)),
        ("resume at 24 hours", lambda x: find_case(x, "RESUME_AT_24H")["expected"].update(httpStatus=202, code=None)),
        ("late resume from other device", lambda x: find_case(x, "RESUME_AT_24H_FROM_OTHER_DEVICE")["expected"].update(code="INVALID_STATE")),
        ("start without saving STARTED", lambda x: find_case(x, "STARTED_CANNOT_BE_SAVED")["expected"].update(execute=True, report=None)),
        ("later failure hides the first click", lambda x: find_case(x, "SAVE_FAILURE_AFTER_REDELIVERY_IS_NOT_PROOF")["expected"].update(reconciliationRequired=False)),
        ("claim wait is not counted", lambda x: find_case(x, "CLAIM_WAIT_SHORTENS_THE_LIMIT")["expected"].update(limitMs=10000)),
        ("minimum lends time", lambda x: find_case(x, "BELOW_MINIMUM_DOES_NOT_START")["expected"].update(start=True, limitMs=2000, report=None)),
        ("timeout without completedAt", lambda x: find_case(x, "TIMEOUT_SAVES_COMPLETED_AT")["expected"].update(completedAt=None)),
        ("second timeout moves completedAt", lambda x: find_case(x, "SECOND_SCAN_CHANGES_NOTHING")["expected"].update(changedRows=1, completedAt="2027-01-05T09:02:10+09:00")),
        ("timeout overwrites a result", lambda x: find_case(x, "RESULT_WON_THE_RACE")["expected"].update(status="TIMEOUT")),
        ("late screen reaches the loop", lambda x: find_case(x, "TIMEOUT_SHOWS_CODE_WITHOUT_LATE_PAGE")["expected"].update(page="LATE_PAGE")),
        ("timeout is hidden from the loop", lambda x: find_case(x, "TIMEOUT_SHOWS_CODE_WITHOUT_LATE_PAGE")["expected"].update(inHistory=False)),
        ("follow-up allows a running write", lambda x: find_case(x, "ONE_OF_TWO_WRITES_STILL_RUNS")["expected"].update(proposed=204)),
        ("follow-up covers other ends", lambda x: find_case(x, "FOLLOW_UP_IS_ONLY_FOR_CANCELED_OR_EXPIRED")["expected"].update(proposed=204)),
        ("briefing 60 minutes late", lambda x: find_case(x, "LATE_AT_60_MINUTES")["expected"].update(create=True, dedupKey="BRIEFING:2027-01-05")),
        ("unrelated setting moves the briefing", lambda x: find_case(x, "ONLY_SUGGESTION_CHANGED")["expected"].update(changedAt="2027-01-05T09:00:00+09:00")),
        ("empty briefing is pushed", lambda x: find_case(x, "NOTHING_TO_TELL")["expected"].update(pushRequested=True)),
        ("empty briefing stays active", lambda x: find_case(x, "NOTHING_TO_TELL")["expected"].update(listed=True)),
        ("two workers reserve one push", lambda x: find_case(x, "TWO_WORKERS_RESERVE_ONCE")["events"][-1]["expect"].update(reserved=True)),
        ("fourth reservation", lambda x: find_case(x, "LAST_PLACE_IS_TAKEN_ONCE")["events"][-1]["expect"].update(reserved=True)),
        ("crash frees the reservation", lambda x: find_case(x, "CRASH_KEEPS_THE_RESERVATION")["expected"].update(counted=0)),
        ("send failure fails the task", lambda x: find_case(x, "REJECTED_PUSH_KEEPS_THE_TASK")["expected"].update(taskStatus="FAILED")),
        ("push to a moved token", lambda x: find_case(x, "TOKEN_MOVED_TO_OTHER_USER")["expected"].update(deviceId=8, token="T7")),
        ("push to another device", lambda x: find_case(x, "FIXED_DEVICE_IS_NOT_REPLACED")["expected"].update(deviceId=8, token="T8")),
        ("push target becomes the task device", lambda x: find_case(x, "BRIEFING_PICKS_ONE_DEVICE")["expected"].update(savedToTask=True)),
        ("second briefing after time change", lambda x: find_case(x, "TIME_CHANGED_AFTER_CREATION")["expected"].update(create=True, dedupKey="BRIEFING:2027-01-05")),
        ("time in briefing key", lambda x: find_case(x, "AT_SLOT")["expected"].update(dedupKey="BRIEFING:2027-01-05:0800")),
        ("fourth send", lambda x: find_case(x, "FOURTH_SEND_OF_DAY")["expected"].update(withinLimit=True)),
        ("unknown send outcome", lambda x: find_case(x, "FIRST_SEND_OF_DAY")["sent"].append({"sentAt": "2027-01-05T09:00:00+09:00", "outcome": "NO_CONTENT"})),
        ("app request is limited", lambda x: find_case(x, "APP_REQUIRED_IS_NOT_LIMITED")["expected"].update(withinLimit=False)),
        ("app request uses the limit", lambda x: find_case(x, "APP_REQUIRED_DOES_NOT_USE_THE_LIMIT")["expected"].update(withinLimit=False)),
        ("app request waits for morning", lambda x: find_case(x, "APP_REQUIRED_AT_NIGHT")["expected"].update(send=False)),
        ("late briefing push", lambda x: find_case(x, "BRIEFING_PUSH_AT_60_MINUTES")["expected"].update(send=True)),
        ("briefing push outlives 60 minutes", lambda x: x["sprint2"]["notificationRequests"]["BRIEF_MORNING"].update(notAfter="2027-01-05T22:00:00+09:00")),
        ("push at night", lambda x: find_case(x, "BRIEFING_AT_22")["expected"].update(send=True)),
        ("resend when unknown", lambda x: find_case(x, "NO_RETRY_WHEN_UNKNOWN")["expected"].update(send=True)),
        ("briefing without limit", lambda x: x["sprint2"]["notificationRequests"]["BRIEF"].update(notAfter=None)),
        ("push data leak", lambda x: x["sprint2"]["pushData"]["valid"].update(title="백엔드 모임 신청")),
        ("redelivered failure counts as proof", lambda x: find_case(x, "REDELIVERED_FAILURE_IS_NOT_EVIDENCE")["expected"].update(judgement="SETTLED")),
        ("unknown count keeps approval", lambda x: find_case(x, "UNKNOWN_COUNT_IS_NOT_EVIDENCE")["expected"].update(approvalUsedUp=False)),
        ("first failure wastes approval", lambda x: find_case(x, "FIRST_DELIVERY_FAILURE_IS_EVIDENCE")["expected"].update(approvalUsedUp=True)),
        ("count rule without the evidence", lambda x: find_case(x, "FIRST_DELIVERY_FAILURE_IS_EVIDENCE")["expected"].update(judgement="UNPROVEN")),
        ("write after redelivered failure", lambda x: find_case(x, "REDELIVERED_FAILURE_NEEDS_NEW_APPROVAL_BY_COUNT")["events"][-1].pop("expect")),
        ("redelivered late failure clears flag", lambda x: find_case(x, "REDELIVERED_LATE_FAILURE_KEEPS_FLAG_BY_COUNT")["expected"].update(reconciliationRequired=False)),
        ("first late failure keeps flag", lambda x: find_case(x, "FIRST_DELIVERY_LATE_FAILURE_CLEARS_FLAG_BY_COUNT")["expected"].update(reconciliationRequired=True)),
        ("model card beside server card", lambda x: find_case(x, "MODEL_QUESTION_WITH_UNKNOWN_SUBMIT")["expected"].update(cards=2)),
        ("model question stays a model card", lambda x: find_case(x, "MODEL_QUESTION_WITH_UNKNOWN_SUBMIT")["expected"].update(card="MODEL_QUESTION", about=[])),
        ("server card without unknown write", lambda x: find_case(x, "MODEL_QUESTION_WITHOUT_UNKNOWN_WRITE")["expected"].update(card="SERVER_CONFIRMATION")),
        ("model question about filled fields only", lambda x: find_case(x, "MODEL_QUESTION_WITH_UNKNOWN_SUBMIT")["writes"][0].update(type="INPUT", result=None)),
        ("same confirmation asked twice", lambda x: find_case(x, "MODEL_QUESTION_BECOMES_THE_SERVER_CARD")["events"][-1]["expect"].update(status="AWAITING_INPUT", reconciliationRequired=True)),
        ("model question after proven failure is replaced", lambda x: find_case(x, "MODEL_QUESTION_AFTER_FIRST_DELIVERY_FAILURE")["expected"].update(card="SERVER_CONFIRMATION", about=[505])),
        ("stale rejection clears new token", lambda x: find_case(x, "UNREGISTERED_AFTER_TOKEN_REPLACED")["expected"].update(clearToken=True)),
        ("any rejection clears token", lambda x: find_case(x, "OTHER_REJECTION_KEEPS_TOKEN")["expected"].update(clearToken=True)),
        ("briefing calls the loop", lambda x: find_case(x, "BRIEFING_TEXT_IS_SAVED_WITHOUT_LOOP")["expected"].update(loopCalled=True)),
        ("blank briefing text", lambda x: find_case(x, "BRIEFING_TEXT_IS_SAVED_WITHOUT_LOOP").update(written=" ")),
        ("empty briefing leaves a message", lambda x: find_case(x, "EMPTY_WRITE_MEANS_NOTHING_TO_TELL")["expected"].update(message=True)),
        ("reply continues the briefing task", lambda x: find_case(x, "REPLY_TO_BRIEFING_STARTS_NEW_TASK")["expected"].update(newTask=False)),
        ("reply uses the push device", lambda x: find_case(x, "REPLY_FROM_ANOTHER_PHONE")["expected"].update(deviceId=7)),
        ("reply writes without approval", lambda x: find_case(x, "REPLY_TO_BRIEFING_STARTS_NEW_TASK")["expected"].update(writeNeedsApproval=False)),
        ("tokenless device is picked", lambda x: find_case(x, "NEWER_DEVICE_WITHOUT_TOKEN_IS_SKIPPED")["expected"].update(deviceId=8)),
        ("answer to the model card keeps waiting", lambda x: find_case(x, "MODEL_QUESTION_AFTER_REDELIVERED_FIELD_FAILURE_RETURNS_TO_THE_LOOP")["events"][5]["expect"].update(status="AWAITING_INPUT")),
        ("write after the model card without approval", lambda x: find_case(x, "MODEL_QUESTION_AFTER_REDELIVERED_FAILURE_RETURNS_TO_THE_LOOP")["events"][-1].pop("expect")),
        ("model card option confirms the write", lambda x: find_case(x, "MODEL_CARD_OPTION_IS_NOT_A_CONFIRMATION")["events"][5]["expect"].update(status="COMPLETED")),
        ("held unproven failure keeps the model card", lambda x: find_case(x, "HELD_UNPROVEN_FAILURE_GETS_THE_SERVER_CARD")["events"][6]["expect"].update(card="MODEL_QUESTION", about=[])),
        ("unsure answer clears the held flag", lambda x: find_case(x, "HELD_UNPROVEN_FAILURE_GETS_THE_SERVER_CARD")["events"][7]["expect"].update(reconciliationRequired=False)),
        ("phone expiry after redelivery clears flag", lambda x: find_case(x, "PHONE_EXPIRY_AFTER_REDELIVERY_KEEPS_FLAG")["expected"].update(reconciliationRequired=False)),
        ("phone expiry on first delivery keeps flag", lambda x: find_case(x, "PHONE_EXPIRY_ON_FIRST_DELIVERY_CLEARS_FLAG")["expected"].update(reconciliationRequired=True)),
        ("stored expiry code keeps approval", lambda x: find_case(x, "SERVER_EXPIRY_CODE_AFTER_FILLED_FIELD_NEEDS_NEW_APPROVAL")["events"][4]["expect"].update(status="EXECUTING")),
        ("rolled-back delivery is counted", lambda x: find_case(x, "ROLLED_BACK_WRITE_DELIVERY_IS_NOT_COUNTED")["events"][-1].update(expect={"issued": False})),
        ("rolled-back delivery leaves a record", lambda x: find_case(x, "ROLLED_BACK_WRITE_DELIVERY_LEAVES_NO_RECORD")["events"][-1]["expect"]["expired"].update({"505": "RESULT_UNKNOWN"})),
        ("model card answer stays waiting", lambda x: find_case(x, "MODEL_CARD_ANSWER_RETURNS_TO_THE_LOOP")["expected"].update(taskStatus="AWAITING_INPUT", loopCalled=False)),
        ("model card answer skips the loop", lambda x: find_case(x, "MODEL_CARD_ANSWER_RETURNS_TO_THE_LOOP")["expected"].update(loopCalled=False)),
        ("model card beside a write that needs confirmation", lambda x: find_case(x, "MODEL_CARD_ANSWER_RETURNS_TO_THE_LOOP").update(reconciliationRequired=True)),
        ("card kind taken from the answer", lambda x: find_case(x, "MODEL_CARD_ANSWER_RETURNS_TO_THE_LOOP").update(card="APPLIED")),
        ("model card option ends the task", lambda x: find_case(x, "MODEL_CARD_OPTION_NAMED_APPLIED_IS_NOT_A_CONFIRMATION")["expected"].update(taskStatus="COMPLETED", recorded={"503": "APPLIED"}, loopCalled=False)),
        ("model card answered as a server card", lambda x: find_case(x, "MODEL_CARD_TEXT_APPLIED_IS_NOT_A_CONFIRMATION").pop("card")),
        ("old model card is answered", lambda x: find_case(x, "ANSWER_TO_OLD_MODEL_CARD")["expected"].update(httpStatus=202, code=None)),
        ("late answer to a model card", lambda x: find_case(x, "MODEL_CARD_ANSWER_AFTER_24H")["expected"].update(httpStatus=202, code=None, taskStatus="PLANNING", sameCard=False, loopCalled=True)),
        ("server card answered as a model card", lambda x: find_case(x, "HELD_UNPROVEN_FAILURE_IS_ANSWERED_ON_THE_SERVER_CARD").update(card="MODEL_QUESTION")),
        ("unflagged redelivered failure gets the server card", lambda x: find_case(x, "MODEL_QUESTION_WITH_UNPROVEN_FIELD_WITHOUT_FLAG")["expected"].update(card="SERVER_CONFIRMATION", about=[503], reconciliationRequired=True)),
        ("phone expiry after redelivery counts as proof", lambda x: find_case(x, "REDELIVERED_PHONE_EXPIRY_IS_NOT_EVIDENCE")["expected"].update(judgement="SETTLED")),
        ("phone expiry on first delivery is not proof", lambda x: find_case(x, "FIRST_DELIVERY_PHONE_EXPIRY_IS_EVIDENCE")["expected"].update(judgement="UNPROVEN")),
        ("phone expiry keeps approval", lambda x: find_case(x, "FIRST_DELIVERY_PHONE_EXPIRY_IS_EVIDENCE")["expected"].update(approvalUsedUp=False)),
        ("unknown count with phone expiry counts as proof", lambda x: find_case(x, "UNKNOWN_COUNT_PHONE_EXPIRY_IS_NOT_EVIDENCE")["expected"].update(judgement="SETTLED")),
        ("unknown count read as never delivered", lambda x: find_case(x, "UNKNOWN_COUNT_WITHOUT_RESULT_IS_NOT_ZERO")["expected"].update(judgement="SETTLED", approvalUsedUp=False)),
        ("result of a command never delivered", lambda x: find_case(x, "NEVER_DELIVERED_IS_NOT_SUBMITTED").update(result={"status": "FAILED", "errorCode": "COMMAND_EXPIRED"})),
        ("redelivered field expiry counts as proof", lambda x: find_case(x, "REDELIVERED_FIELD_EXPIRY_IS_NOT_EVIDENCE")["expected"].update(judgement="SETTLED")),
        ("unknown field gets a confirmation card", lambda x: find_case(x, "MODEL_QUESTION_WITH_ONLY_AN_UNKNOWN_FIELD").update(expected={"card": "SERVER_CONFIRMATION", "about": [503], "cards": 1, "taskStatus": "AWAITING_INPUT", "reconciliationRequired": True})),
        ("unknown field keeps the model card", lambda x: find_case(x, "MODEL_QUESTION_WITH_ONLY_AN_UNKNOWN_FIELD").update(expected={"card": "MODEL_QUESTION", "about": [], "cards": 1, "taskStatus": "AWAITING_INPUT", "reconciliationRequired": False})),
        ("unknown field completes the task", lambda x: find_case(x, "MODEL_QUESTION_WITH_ONLY_AN_UNKNOWN_FIELD")["expected"].update(taskStatus="COMPLETED")),
        ("unknown field ends without a notice", lambda x: find_case(x, "MODEL_QUESTION_WITH_ONLY_AN_UNKNOWN_FIELD")["expected"].pop("notice")),
        ("fields-only end keeps the flag", lambda x: find_case(x, "MODEL_QUESTION_WITH_ONLY_AN_UNKNOWN_FIELD")["expected"].update(reconciliationRequired=True)),
        ("proven submit failure still asks", lambda x: find_case(x, "MODEL_QUESTION_WITH_UNKNOWN_FIELD_AFTER_PROVEN_SUBMIT_FAILURE").update(expected={"card": "SERVER_CONFIRMATION", "about": [603], "cards": 1, "taskStatus": "AWAITING_INPUT", "reconciliationRequired": True})),
        ("unknown submit ends without a card", lambda x: find_case(x, "MODEL_QUESTION_WITH_FIELD_AND_SUBMIT_UNKNOWN").update(expected={"card": None, "about": [], "cards": 0, "taskStatus": "FAILED", "reconciliationRequired": False, "notice": "TEXT"})),
        ("unproven submit ends without a card", lambda x: find_case(x, "MODEL_QUESTION_WITH_UNKNOWN_FIELD_AFTER_REDELIVERED_SUBMIT_FAILURE").update(expected={"card": None, "about": [], "cards": 0, "taskStatus": "FAILED", "reconciliationRequired": False, "notice": "TEXT"})),
        ("unflagged unproven field ends the task", lambda x: find_case(x, "MODEL_QUESTION_WITH_UNPROVEN_FIELD_WITHOUT_FLAG").update(expected={"card": None, "about": [], "cards": 0, "taskStatus": "FAILED", "reconciliationRequired": False, "notice": "TEXT"})),
        ("write after the fields-only end", lambda x: find_case(x, "UNKNOWN_FIELD_ENDS_WITHOUT_A_CARD")["events"][7].pop("expect")),
        ("read verdict asks about a field", lambda x: find_case(x, "UNKNOWN_FIELD_ENDS_WITHOUT_A_CARD")["expected"].update(taskStatus="AWAITING_INPUT", reconciliationRequired=True)),
        ("answer after the fields-only end", lambda x: find_case(x, "UNKNOWN_FIELD_ENDS_WITHOUT_A_CARD")["events"][8].update(expect={"status": "COMPLETED", "reconciliationRequired": False})),
        ("model question about a field waits for an answer", lambda x: find_case(x, "MODEL_QUESTION_ABOUT_AN_UNKNOWN_FIELD_ENDS_THE_TASK")["events"][3].update(expect={"card": "SERVER_CONFIRMATION", "about": [503]})),
        ("server asks about a field after a proven submit failure", lambda x: find_case(x, "UNKNOWN_FIELD_AFTER_PROVEN_SUBMIT_FAILURE_ENDS_WITHOUT_A_CARD")["events"][6].pop("expect")),
        ("unknown submit ends as failed", lambda x: find_case(x, "USER_CONFIRMS_AFTER_UNKNOWN_READ")["events"][6].update(expect={"httpStatus": 409, "code": "INVALID_STATE"})),
        ("unclear answer opens a new card", lambda x: find_case(x, "USER_CHOOSES_UNSURE")["expected"].update(sameCard=False)),
        ("unclear answer extends the wait", lambda x: find_case(x, "UNSURE_ANSWER_DOES_NOT_EXTEND_24_HOURS")["events"][-1]["expect"].update(status="AWAITING_INPUT")),
        ("earlier plan decides the end", lambda x: find_case(x, "LATEST_PLAN_WAS_NOT_APPLIED")["expected"].update(taskStatus="COMPLETED")),
        ("typed text is read as an option", lambda x: find_case(x, "TYPED_OPTION_NAME_IS_NOT_AN_OPTION")["expected"].update(taskStatus="COMPLETED", reconciliationRequired=False, recorded={"505": "APPLIED"}, sameCard=False, notice=None)),
        ("typed text gets no notice", lambda x: find_case(x, "TYPED_TEXT_ON_THE_SERVER_CARD_GETS_A_NOTICE")["expected"].update(notice=None)),
        ("typed text opens a new card", lambda x: find_case(x, "TYPED_TEXT_ON_THE_SERVER_CARD_GETS_A_NOTICE")["expected"].update(sameCard=False)),
        ("typed text extends the wait", lambda x: find_case(x, "TYPED_TEXT_ON_THE_SERVER_CARD_GETS_A_NOTICE")["expected"].update(expiresAt="2027-01-06T09:20:00+09:00")),
        ("typed text clears the flag", lambda x: find_case(x, "TYPED_TEXT_ON_THE_SERVER_CARD_GETS_A_NOTICE")["expected"].update(reconciliationRequired=False)),
        ("model card answer gets the button notice", lambda x: find_case(x, "TYPED_TEXT_ON_THE_MODEL_CARD_IS_A_NORMAL_ANSWER")["expected"].update(notice="TEXT")),
        ("option answer gets the button notice", lambda x: find_case(x, "OPTION_ON_THE_SERVER_CARD_GETS_NO_NOTICE")["expected"].update(notice="TEXT")),
        ("write after typed text", lambda x: find_case(x, "TYPED_TEXT_KEEPS_THE_CARD_AND_ITS_24_HOURS")["events"][7].pop("expect")),
        ("typed text restarts the 24 hours", lambda x: find_case(x, "TYPED_TEXT_KEEPS_THE_CARD_AND_ITS_24_HOURS")["events"][-1]["expect"].update(status="AWAITING_INPUT")),
        ("briefing one second after 60 minutes", lambda x: find_case(x, "LATE_BY_60_00_01")["expected"].update(create=True, dedupKey="BRIEFING:2027-01-05")),
        ("push one second after 60 minutes", lambda x: find_case(x, "BRIEFING_PUSH_AFTER_60_MINUTES")["expected"].update(send=True)),
        ("push one second after 22:00", lambda x: find_case(x, "BRIEFING_AFTER_22")["expected"].update(send=True)),
        ("field failure answer keeps waiting", lambda x: find_case(x, "MODEL_QUESTION_AFTER_REDELIVERED_FIELD_FAILURE_RETURNS_TO_THE_LOOP")["events"][5]["expect"].update(status="AWAITING_INPUT")),
        ("unflagged redelivered field failure gets the server card", lambda x: find_case(x, "MODEL_QUESTION_AFTER_REDELIVERED_FIELD_FAILURE_RETURNS_TO_THE_LOOP")["events"][4].update(expect={"card": "SERVER_CONFIRMATION", "about": [503]})),
        ("write after the model card about a field", lambda x: find_case(x, "MODEL_QUESTION_AFTER_REDELIVERED_FIELD_FAILURE_RETURNS_TO_THE_LOOP")["events"][-1].pop("expect")),
        ("proven field failure ends the task", lambda x: find_case(x, "MODEL_QUESTION_AFTER_FIRST_DELIVERY_FIELD_FAILURE_RETURNS_TO_THE_LOOP")["events"][3].update(expect={"card": None, "about": [], "notice": "TEXT"})),
        ("model card about a field answered as a server card", lambda x: find_case(x, "MODEL_CARD_ANSWER_AFTER_REDELIVERED_FIELD_FAILURE").pop("card")),
        ("model card answer about a field records a confirmation", lambda x: find_case(x, "MODEL_CARD_ANSWER_AFTER_REDELIVERED_FIELD_FAILURE")["expected"].update(recorded={"503": "NOT_APPLIED"})),
        ("model card answer about a field skips the loop", lambda x: find_case(x, "MODEL_CARD_ANSWER_AFTER_FIRST_DELIVERY_FIELD_FAILURE")["expected"].update(loopCalled=False)),
        ("held unproven field gets the model card", lambda x: find_case(x, "MODEL_QUESTION_WITH_HELD_UNPROVEN_FIELD").update(expected={"card": "MODEL_QUESTION", "about": [], "cards": 1, "taskStatus": "AWAITING_INPUT", "reconciliationRequired": False})),
        ("held unproven field gets a confirmation card", lambda x: find_case(x, "MODEL_QUESTION_WITH_HELD_UNPROVEN_FIELD").update(expected={"card": "SERVER_CONFIRMATION", "about": [503], "cards": 1, "taskStatus": "AWAITING_INPUT", "reconciliationRequired": True})),
        ("held unproven field keeps the flag", lambda x: find_case(x, "MODEL_QUESTION_WITH_HELD_UNPROVEN_FIELD")["expected"].update(reconciliationRequired=True)),
        ("held field failure waits for an answer", lambda x: find_case(x, "HELD_UNPROVEN_FIELD_FAILURE_ENDS_WITHOUT_A_CARD")["events"][6].update(expect={"card": "SERVER_CONFIRMATION", "about": [503]})),
        ("answer after the held field end", lambda x: find_case(x, "HELD_UNPROVEN_FIELD_FAILURE_ENDS_WITHOUT_A_CARD")["events"][7].update(expect={"status": "PLANNING", "reconciliationRequired": False})),
        ("write after the held field end", lambda x: find_case(x, "HELD_UNPROVEN_FIELD_FAILURE_ENDS_WITHOUT_A_CARD")["events"][8].pop("expect")),
        ("held field end keeps the flag", lambda x: find_case(x, "HELD_UNPROVEN_FIELD_FAILURE_ENDS_WITHOUT_A_CARD")["expected"].update(reconciliationRequired=True)),
        ("mixed answer returns to the loop", lambda x: find_case(x, "SERVER_CARD_ABOUT_FIELD_AND_SUBMIT_FOLLOWS_THE_SUBMIT")["expected"].update(taskStatus="PLANNING", loopCalled=True)),
        ("mixed card answered as a model card", lambda x: find_case(x, "SERVER_CARD_ABOUT_FIELD_AND_SUBMIT_FOLLOWS_THE_SUBMIT").update(card="MODEL_QUESTION")),
        ("field answer alone ends the task", lambda x: find_case(x, "SERVER_CARD_ABOUT_FIELD_AND_SUBMIT_FOLLOWS_THE_SUBMIT").update(cardCommandIds=[503])),
        ("unflagged field failure ends after a read", lambda x: find_case(x, "READ_AFTER_REDELIVERED_FIELD_FAILURE_GOES_ON")["expected"].update(taskStatus="FAILED")),
        ("unflagged field failure asks after a read", lambda x: find_case(x, "READ_AFTER_REDELIVERED_FIELD_FAILURE_GOES_ON")["expected"].update(taskStatus="AWAITING_INPUT", reconciliationRequired=True)),
        ("unflagged field failure raises the flag after a read", lambda x: find_case(x, "READ_AFTER_REDELIVERED_FIELD_FAILURE_GOES_ON")["expected"].update(reconciliationRequired=True)),
        ("reread field failure still needs a new approval", lambda x: find_case(x, "READ_AFTER_REDELIVERED_FIELD_FAILURE_GOES_ON")["events"][7].update(expect={"issued": False})),
        ("field approval comes back without comparing the screen", lambda x: find_case(x, "READ_AFTER_REDELIVERED_FIELD_FAILURE_GOES_ON")["events"][6].pop("sameScreen")),
        ("read after a proven field failure ends the task", lambda x: find_case(x, "READ_AFTER_FIRST_DELIVERY_FIELD_FAILURE_GOES_ON")["expected"].update(taskStatus="FAILED")),
        ("read after a proven field failure uses up approval", lambda x: find_case(x, "READ_AFTER_FIRST_DELIVERY_FIELD_FAILURE_GOES_ON")["events"][-1].update(expect={"issued": False})),
        ("read after a proven submit failure asks", lambda x: find_case(x, "READ_AFTER_FIRST_DELIVERY_FAILURE_GOES_ON")["expected"].update(taskStatus="AWAITING_INPUT", reconciliationRequired=True)),
        ("held field failure goes on after a read", lambda x: find_case(x, "HELD_UNPROVEN_FIELD_FAILURE_ENDS_AFTER_AN_UNKNOWN_READ")["expected"].update(taskStatus="EXECUTING", reconciliationRequired=True)),
        ("write after the held field end by a read", lambda x: find_case(x, "HELD_UNPROVEN_FIELD_FAILURE_ENDS_AFTER_AN_UNKNOWN_READ")["events"][-1].pop("expect")),
        ("held submit failure goes on after a read", lambda x: find_case(x, "HELD_UNPROVEN_FAILURE_ASKS_AFTER_AN_UNKNOWN_READ")["expected"].update(taskStatus="EXECUTING")),
        ("held submit failure ends without a card after a read", lambda x: find_case(x, "HELD_UNPROVEN_FAILURE_ASKS_AFTER_AN_UNKNOWN_READ")["expected"].update(taskStatus="FAILED", reconciliationRequired=False)),
        ("write beside the card after a read", lambda x: find_case(x, "HELD_UNPROVEN_FAILURE_ASKS_AFTER_AN_UNKNOWN_READ")["events"][-1].pop("expect")),
        ("submit after the refilled field is refused", lambda x: find_case(x, "REFILLED_FIELD_LETS_THE_SAME_APPROVAL_SUBMIT")["events"][10].update(expect={"issued": False})),
        ("refill of unknown count is refused", lambda x: find_case(x, "UNKNOWN_COUNT_FIELD_FAILURE_REUSES_THE_APPROVAL_AFTER_A_REREAD")["events"][6].update(expect={"issued": False})),
        ("refill without a reread", lambda x: find_case(x, "FIELD_FAILURE_WITHOUT_A_REREAD_NEEDS_NEW_APPROVAL")["events"][4].update(expect={"issued": True})),
        ("refill on another screen", lambda x: find_case(x, "FIELD_FAILURE_ON_ANOTHER_SCREEN_NEEDS_NEW_APPROVAL")["events"][7].update(expect={"issued": True})),
        ("refill after another failure code", lambda x: find_case(x, "FIELD_FAILURE_WITH_ANOTHER_CODE_NEEDS_NEW_APPROVAL")["events"][7].update(expect={"issued": True})),
        ("refill after a late failure", lambda x: find_case(x, "LATE_FIELD_FAILURE_NEEDS_NEW_APPROVAL")["events"][5].update(expect={"status": "EXECUTING", "reconciliationRequired": False})),
        ("refill beside an unknown field", lambda x: find_case(x, "UNKNOWN_FIELD_KEEPS_THE_EXCEPTION_OUT")["events"][13].update(expect={"issued": True})),
        ("field exception used after a submit failure", lambda x: find_case(x, "REDELIVERED_SUBMIT_FAILURE_GETS_NO_FIELD_EXCEPTION")["events"][7].update(expect={"issued": True})),
        ("field exception used beside an earlier unproven submit", lambda x: find_case(x, "EARLIER_UNPROVEN_SUBMIT_KEEPS_THE_EXCEPTION_OUT")["events"][3].update(expect={"issued": True})),
        ("redelivered submit failure leaves the flag off", lambda x: find_case(x, "UNPROVEN_FAILURE_USES_UP_APPROVAL")["expected"].update(reconciliationRequired=False)),
        ("redelivered submit failure by count leaves the flag off", lambda x: find_case(x, "REDELIVERED_FAILURE_NEEDS_NEW_APPROVAL_BY_COUNT")["expected"].update(reconciliationRequired=False)),
        ("model question beside a redelivered submit failure keeps the model card", lambda x: find_case(x, "MODEL_QUESTION_AFTER_REDELIVERED_FAILURE_RETURNS_TO_THE_LOOP")["events"][4]["expect"].update(card="MODEL_QUESTION", about=[])),
        ("free answer on the server card returns to the loop", lambda x: find_case(x, "MODEL_QUESTION_AFTER_REDELIVERED_FAILURE_RETURNS_TO_THE_LOOP")["events"][5]["expect"].update(status="PLANNING", reconciliationRequired=False)),
        ("read issued beside the server card", lambda x: find_case(x, "MODEL_QUESTION_AFTER_REDELIVERED_FAILURE_RETURNS_TO_THE_LOOP")["events"][6].pop("expect")),
        ("unflagged redelivered submit failure keeps the model card", lambda x: find_case(x, "MODEL_QUESTION_AFTER_REDELIVERED_FAILURE_WITHOUT_FLAG")["expected"].update(card="MODEL_QUESTION", about=[], reconciliationRequired=False)),
        ("unflagged redelivered submit failure gets a card without the flag", lambda x: find_case(x, "MODEL_QUESTION_AFTER_REDELIVERED_FAILURE_WITHOUT_FLAG")["expected"].update(reconciliationRequired=False)),
        ("model card beside a redelivered submit failure", lambda x: find_case(x, "MODEL_CARD_ANSWER_RETURNS_TO_THE_LOOP")["writes"][0].update(deliveries=2)),
        ("model card beside a submit failure of unknown count", lambda x: find_case(x, "MODEL_CARD_ANSWER_RETURNS_TO_THE_LOOP")["writes"][0].update(deliveries=None)),
        ("model card option on a field confirms it", lambda x: find_case(x, "MODEL_CARD_OPTION_IS_NOT_A_CONFIRMATION")["events"][5]["expect"].update(status="FAILED")),
        ("new approval beside a redelivered submit failure", lambda x: find_case(x, "REDELIVERED_SUBMIT_FAILURE_BLOCKS_A_NEW_APPROVAL")["events"][4].update(expect={"approved": True})),
        ("write after the refused approval", lambda x: find_case(x, "REDELIVERED_SUBMIT_FAILURE_BLOCKS_A_NEW_APPROVAL")["events"][5].pop("expect")),
        ("redelivered submit failure ends without the flag", lambda x: find_case(x, "REDELIVERED_SUBMIT_FAILURE_BLOCKS_A_NEW_APPROVAL")["expected"].update(reconciliationRequired=False)),
        ("redelivered submit failure read as one delivery", lambda x: find_case(x, "REDELIVERED_SUBMIT_FAILURE_BLOCKS_A_NEW_APPROVAL")["events"].pop(1)),
        ("redelivered field failure refuses a new approval", lambda x: find_case(x, "REDELIVERED_FIELD_FAILURE_ALLOWS_A_NEW_APPROVAL")["events"][5].update(expect={"approved": False})),
        ("redelivered field failure raises the flag", lambda x: find_case(x, "REDELIVERED_FIELD_FAILURE_ALLOWS_A_NEW_APPROVAL")["expected"].update(reconciliationRequired=True)),
        ("redelivered field failure reuses its approval", lambda x: find_case(x, "REDELIVERED_FIELD_FAILURE_ALLOWS_A_NEW_APPROVAL")["events"][4].pop("expect")),
        ("write refused after the new approval", lambda x: find_case(x, "REDELIVERED_FIELD_FAILURE_ALLOWS_A_NEW_APPROVAL")["events"][6].update(expect={"issued": False})),
        ("first-delivery submit failure refuses a new approval", lambda x: find_case(x, "FIRST_DELIVERY_SUBMIT_FAILURE_ALLOWS_A_NEW_APPROVAL")["events"][4].update(expect={"approved": False})),
        ("first-delivery submit failure raises the flag", lambda x: find_case(x, "FIRST_DELIVERY_SUBMIT_FAILURE_ALLOWS_A_NEW_APPROVAL")["expected"].update(reconciliationRequired=True)),
        ("changed screen keeps the old approval", lambda x: find_case(x, "FIRST_DELIVERY_SUBMIT_FAILURE_ALLOWS_A_NEW_APPROVAL")["events"][3].pop("expect")),
        ("redelivered PAGE_LOAD_FAILED allows a new approval", lambda x: find_case(x, "REDELIVERED_SUBMIT_PAGE_LOAD_FAILED_BLOCKS_A_NEW_APPROVAL")["events"][4].update(expect={"approved": True})),
        ("redelivered SCREEN_CHANGED allows a new approval", lambda x: find_case(x, "REDELIVERED_SUBMIT_SCREEN_CHANGED_BLOCKS_A_NEW_APPROVAL")["events"][4].update(expect={"approved": True})),
        ("redelivered VALUE_MISMATCH allows a new approval", lambda x: find_case(x, "REDELIVERED_SUBMIT_VALUE_MISMATCH_BLOCKS_A_NEW_APPROVAL")["events"][4].update(expect={"approved": True})),
        ("redelivered SITE_NOT_ALLOWED allows a new approval", lambda x: find_case(x, "REDELIVERED_SUBMIT_SITE_NOT_ALLOWED_BLOCKS_A_NEW_APPROVAL")["events"][4].update(expect={"approved": True})),
        ("redelivered NOT_APPROVED allows a new approval", lambda x: find_case(x, "REDELIVERED_SUBMIT_NOT_APPROVED_BLOCKS_A_NEW_APPROVAL")["events"][4].update(expect={"approved": True})),
        ("redelivered COMMAND_EXPIRED allows a new approval", lambda x: find_case(x, "REDELIVERED_SUBMIT_COMMAND_EXPIRED_BLOCKS_A_NEW_APPROVAL")["events"][4].update(expect={"approved": True})),
        ("unknown count read as one delivery", lambda x: find_case(x, "UNKNOWN_COUNT_SUBMIT_FAILURE_BLOCKS_A_NEW_APPROVAL")["events"][3].update(expect={"approved": True})),
        ("unknown count leaves the flag off", lambda x: find_case(x, "UNKNOWN_COUNT_SUBMIT_FAILURE_BLOCKS_A_NEW_APPROVAL")["expected"].update(reconciliationRequired=False)),
        ("result of a redelivered DONE is refused", lambda x: find_case(x, "REDELIVERED_SUBMIT_DONE_IS_JUDGED_AS_BEFORE")["events"][3]["expect"].update(httpStatus=409)),
        ("write after a redelivered DONE", lambda x: find_case(x, "REDELIVERED_SUBMIT_DONE_IS_JUDGED_AS_BEFORE")["events"][4].pop("expect")),
        ("verified read after a redelivered DONE does not end the task", lambda x: find_case(x, "REDELIVERED_SUBMIT_DONE_IS_JUDGED_AS_BEFORE")["expected"].update(taskStatus="EXECUTING")),
        ("late failure before the sweep returns to planning", lambda x: find_case(x, "LATE_REDELIVERED_SUBMIT_FAILURE_BEFORE_THE_SWEEP_BLOCKS_A_NEW_APPROVAL")["events"][5].update(expect={"status": "PLANNING", "reconciliationRequired": False})),
        ("late failure before the sweep allows a new approval", lambda x: find_case(x, "LATE_REDELIVERED_SUBMIT_FAILURE_BEFORE_THE_SWEEP_BLOCKS_A_NEW_APPROVAL")["events"][6].update(expect={"approved": True})),
        ("sweep replaces the phone's code", lambda x: find_case(x, "LATE_REDELIVERED_SUBMIT_FAILURE_BEFORE_THE_SWEEP_BLOCKS_A_NEW_APPROVAL")["events"][4].update(expect={"expired": {"505": "RESULT_UNKNOWN"}})),
        ("read after a redelivered submit failure goes on", lambda x: find_case(x, "READ_AFTER_REDELIVERED_SUBMIT_FAILURE_ASKS_THE_USER")["expected"].update(taskStatus="EXECUTING", reconciliationRequired=False)),
        ("read after a redelivered submit failure ends the task", lambda x: find_case(x, "READ_AFTER_REDELIVERED_SUBMIT_FAILURE_ASKS_THE_USER")["expected"].update(taskStatus="FAILED", reconciliationRequired=False)),
        ("new approval beside the confirmation card", lambda x: find_case(x, "READ_AFTER_REDELIVERED_SUBMIT_FAILURE_ASKS_THE_USER")["events"][7].update(expect={"approved": True})),
        ("new approval revives a canceled task", lambda x: find_case(x, "NEW_APPROVAL_DOES_NOT_REVIVE_A_CANCELED_TASK")["events"][4].update(expect={"approved": True})),
        ("not applied revives the approval", lambda x: find_case(x, "REDELIVERED_SUBMIT_FAILURE_ANSWERED_NOT_APPLIED_STAYS_ENDED")["events"][6].update(expect={"approved": True})),
        ("write after the answer not applied", lambda x: find_case(x, "REDELIVERED_SUBMIT_FAILURE_ANSWERED_NOT_APPLIED_STAYS_ENDED")["events"][7].pop("expect")),
        ("not applied returns to planning", lambda x: find_case(x, "REDELIVERED_SUBMIT_FAILURE_ANSWERED_NOT_APPLIED_STAYS_ENDED")["events"][5].update(expect={"status": "PLANNING", "reconciliationRequired": False})),
        ("unsure allows a new approval", lambda x: find_case(x, "REDELIVERED_SUBMIT_FAILURE_ANSWERED_UNSURE_KEEPS_WAITING")["events"][6].update(expect={"approved": True})),
        ("unsure ends the task", lambda x: find_case(x, "REDELIVERED_SUBMIT_FAILURE_ANSWERED_UNSURE_KEEPS_WAITING")["events"][5].update(expect={"status": "FAILED", "reconciliationRequired": False})),
        ("expired wait loses the flag", lambda x: find_case(x, "REDELIVERED_SUBMIT_FAILURE_ANSWERED_UNSURE_KEEPS_WAITING")["expected"].update(reconciliationRequired=False)),
        ("expired task takes a new approval", lambda x: find_case(x, "REDELIVERED_SUBMIT_FAILURE_ANSWERED_UNSURE_KEEPS_WAITING")["events"][9].update(expect={"approved": True})),
        ("option on the server card after a model question is ignored", lambda x: find_case(x, "MODEL_QUESTION_AFTER_REDELIVERED_SUBMIT_FAILURE_IS_ANSWERED_ON_THE_SERVER_CARD")["events"][5].update(expect={"status": "PLANNING", "reconciliationRequired": False})),
        ("model question after a redelivered submit failure stays the model's", lambda x: find_case(x, "MODEL_QUESTION_AFTER_REDELIVERED_SUBMIT_FAILURE_IS_ANSWERED_ON_THE_SERVER_CARD")["events"][4].update(expect={"card": "MODEL_QUESTION", "about": []})),
        ("applied on an unproven submit failure ends as failed", lambda x: find_case(x, "REDELIVERED_SUBMIT_FAILURE_CONFIRMED_APPLIED_ENDS_COMPLETED")["expected"].update(taskStatus="FAILED")),
        ("applied on an unproven submit failure writes again", lambda x: find_case(x, "REDELIVERED_SUBMIT_FAILURE_CONFIRMED_APPLIED_ENDS_COMPLETED")["expected"].update(newWrite=True)),
        ("unknown count submit failure keeps the model card", lambda x: find_case(x, "MODEL_QUESTION_AFTER_UNKNOWN_COUNT_SUBMIT_FAILURE")["expected"].update(card="MODEL_QUESTION", about=[], reconciliationRequired=False)),
        ("redelivered value mismatch keeps the model card", lambda x: find_case(x, "MODEL_QUESTION_AFTER_REDELIVERED_VALUE_MISMATCH")["expected"].update(card="MODEL_QUESTION", about=[], reconciliationRequired=False)),
        ("resume after a redelivered submit failure plans again", lambda x: find_case(x, "RESUME_AFTER_REDELIVERED_SUBMIT_FAILURE_READS_FIRST")["expected"]["body"].update(status="PLANNING", reconciliationRequired=False)),
        ("resume hides the redelivered submit failure", lambda x: find_case(x, "RESUME_AFTER_REDELIVERED_SUBMIT_FAILURE_READS_FIRST").update(outcomeUnknown=False)),
        ("redelivered submit failure announced as not submitted", lambda x: find_case(x, "NOTICE_AFTER_REDELIVERED_SUBMIT_FAILURE")["expected"].update(maySayNotSubmitted=True)),
        ("submit failure of unknown count announced as not submitted", lambda x: find_case(x, "NOTICE_AFTER_UNKNOWN_COUNT_SUBMIT_FAILURE")["expected"].update(maySayNotSubmitted=True)),
        ("uncounted submit failure announced as not submitted", lambda x: find_case(x, "NOTICE_WITHOUT_A_COUNTED_DELIVERY")["expected"].update(maySayNotSubmitted=True)),
        ("done submit announced as not submitted", lambda x: find_case(x, "NOTICE_AFTER_SUBMIT_DONE")["expected"].update(maySayNotSubmitted=True)),
        ("unknown submit announced as not submitted", lambda x: find_case(x, "NOTICE_AFTER_SUBMIT_RESULT_UNKNOWN")["expected"].update(maySayNotSubmitted=True)),
        ("first-delivery submit failure may not be announced", lambda x: find_case(x, "NOTICE_AFTER_FIRST_DELIVERY_SUBMIT_FAILURE")["expected"].update(maySayNotSubmitted=False)),
        ("field failure hides that nothing was submitted", lambda x: find_case(x, "NOTICE_AFTER_REDELIVERED_FIELD_FAILURE")["expected"].update(maySayNotSubmitted=False)),
        ("confirmed submit announced as not submitted", lambda x: find_case(x, "NOTICE_AFTER_FIRST_DELIVERY_SUBMIT_FAILURE")["writes"][0].update(confirmed=True)),
        ("old approval of a closed plan is accepted", lambda x: find_case(x, "CLOSED_PLAN_IS_NOT_BROUGHT_BACK")["events"][1]["expect"].update(httpStatus=202, code=None, taskStatus="APPROVED", reconciliationRequired=False)),
        ("old rejection ends the waiting confirmation", lambda x: find_case(x, "CLOSED_PLAN_IS_NOT_BROUGHT_BACK")["events"][2]["expect"].update(httpStatus=200, code=None, taskStatus="REJECTED", reconciliationRequired=False)),
        ("new approval beside the converted card", lambda x: find_case(x, "CLOSED_PLAN_IS_NOT_BROUGHT_BACK")["events"][3]["expect"].update(approved=True)),
        ("write beside the converted card", lambda x: find_case(x, "CLOSED_PLAN_IS_NOT_BROUGHT_BACK")["events"][4]["expect"].update(issued=True)),
        ("old approval after the confirmation ended the task", lambda x: find_case(x, "CLOSED_PLAN_IS_NOT_BROUGHT_BACK")["events"][8]["expect"].update(httpStatus=202, code=None, taskStatus="APPROVED")),
        ("refused approval leaves the approval card waiting", lambda x: find_case(x, "APPROVAL_BEFORE_THE_CHECK_OPENS_THE_CONFIRMATION_CARD")["events"][0]["expect"].update(taskStatus="AWAITING_APPROVAL")),
        ("refused approval leaves the flag off", lambda x: find_case(x, "APPROVAL_BEFORE_THE_CHECK_OPENS_THE_CONFIRMATION_CARD")["events"][0]["expect"].update(reconciliationRequired=False)),
        ("converted card is a model card", lambda x: find_case(x, "APPROVAL_BEFORE_THE_CHECK_OPENS_THE_CONFIRMATION_CARD")["events"][1]["expect"].update(card="MODEL_QUESTION", about=[])),
        ("rejection ends a task that needs confirmation", lambda x: find_case(x, "REJECTION_BEFORE_THE_CHECK_OPENS_THE_CONFIRMATION_CARD")["events"][0]["expect"].update(httpStatus=200, code=None, taskStatus="REJECTED", reconciliationRequired=False)),
        ("plan closed after one proven failure", lambda x: find_case(x, "PLAN_AFTER_ONE_DELIVERY_CAN_BE_APPROVED")["events"][0]["expect"].update(card="SERVER_CONFIRMATION", about=[505])),
        ("plan refused after one proven failure", lambda x: find_case(x, "PLAN_AFTER_ONE_DELIVERY_CAN_BE_APPROVED")["events"][1]["expect"].update(httpStatus=409, code="INVALID_STATE", taskStatus="AWAITING_APPROVAL")),
        ("plan closed after a field failure", lambda x: find_case(x, "PLAN_AFTER_A_FIELD_FAILURE_CAN_BE_APPROVED")["events"][0]["expect"].update(card="SERVER_CONFIRMATION", about=[503])),
        ("ordinary rejection refused", lambda x: find_case(x, "PLAN_AFTER_ONE_DELIVERY_CAN_BE_REJECTED")["events"][1]["expect"].update(httpStatus=409, code="INVALID_STATE", taskStatus="AWAITING_APPROVAL")),
        ("old approval revives a canceled task", lambda x: find_case(x, "CANCELED_CONFIRMATION_IS_NOT_REVIVED_BY_AN_OLD_APPROVAL")["events"][2]["expect"].update(httpStatus=202, code=None, taskStatus="APPROVED")),
        ("answer about one target clears the flag", lambda x: find_case(x, "ONE_TARGET_ANSWER_KEEPS_THE_OTHER_BLOCKED")["events"][1]["expect"].update(reconciliationRequired=False)),
        ("new approval after one of two targets", lambda x: find_case(x, "ONE_TARGET_ANSWER_KEEPS_THE_OTHER_BLOCKED")["events"][2]["expect"].update(approved=True)),
        ("write after one of two targets", lambda x: find_case(x, "ONE_TARGET_ANSWER_KEEPS_THE_OTHER_BLOCKED")["events"][3]["expect"].update(issued=True)),
        ("one card for two targets", lambda x: find_case(x, "TWO_TARGETS_ARE_ASKED_IN_TURN")["expected"].update(cards=[[505, 605]])),
        ("first target ends the task", lambda x: find_case(x, "TWO_TARGETS_ARE_ASKED_IN_TURN")["events"][0]["expect"].update(taskStatus="COMPLETED", reconciliationRequired=False, card=None, about=[], expiresAt=None)),
        ("next card gets a new limit", lambda x: find_case(x, "TWO_TARGETS_ARE_ASKED_IN_TURN")["events"][0]["expect"].update(expiresAt="2027-01-06T10:00:00+09:00")),
        ("answer after both targets is accepted", lambda x: find_case(x, "TWO_TARGETS_ARE_ASKED_IN_TURN")["events"][2]["expect"].update(httpStatus=202, code=None)),
        ("same target asked twice", lambda x: find_case(x, "SAME_TARGET_SHARES_ONE_CARD")["expected"].update(cards=[[505], [605]])),
        ("unidentified targets share a card", lambda x: find_case(x, "UNIDENTIFIED_TARGETS_ARE_NOT_GROUPED")["expected"].update(cards=[[505, 605]])),
        ("indistinguishable target completes the task", lambda x: find_case(x, "INDISTINGUISHABLE_TARGETS_DO_NOT_END_THE_TASK")["events"][1]["expect"].update(taskStatus="COMPLETED", reconciliationRequired=False, card=None, about=[], expiresAt=None)),
        ("indistinguishable targets follow the last approval", lambda x: find_case(x, "INDISTINGUISHABLE_TARGETS_DO_NOT_END_THE_TASK")["events"][1]["expect"].update(taskStatus="FAILED", reconciliationRequired=False, card=None, about=[], expiresAt=None)),
        ("mixed answers open a new card", lambda x: find_case(x, "INDISTINGUISHABLE_TARGETS_DO_NOT_END_THE_TASK")["events"][1]["expect"].update(card=3)),
        ("mixed answers get a new limit", lambda x: find_case(x, "INDISTINGUISHABLE_TARGETS_DO_NOT_END_THE_TASK")["events"][1]["expect"].update(expiresAt="2027-01-06T11:00:00+09:00")),
        ("same answers about look-alike submits keep waiting", lambda x: find_case(x, "SAME_ANSWERS_ABOUT_LOOK_ALIKE_SUBMITS_END_THE_TASK")["events"][1]["expect"].update(taskStatus="AWAITING_INPUT", reconciliationRequired=True, card=2, about=[605], expiresAt="2027-01-06T09:00:00+09:00")),
        ("submits of two approvals share a card", lambda x: find_case(x, "SAME_ANSWERS_ABOUT_LOOK_ALIKE_SUBMITS_END_THE_TASK")["expected"].update(cards=[[505, 605]])),
        ("changed last answer is ignored", lambda x: find_case(x, "CHANGED_LAST_ANSWER_ABOUT_LOOK_ALIKE_SUBMITS_ENDS_THE_TASK")["events"][3]["expect"].update(taskStatus="AWAITING_INPUT", reconciliationRequired=True, card=2, about=[605], expiresAt="2027-01-06T09:00:00+09:00")),
        ("first answer about look-alike submits is changed", lambda x: find_case(x, "CHANGED_LAST_ANSWER_ABOUT_LOOK_ALIKE_SUBMITS_ENDS_THE_TASK")["events"][2]["expect"].update(httpStatus=202, code=None)),
        ("mixed answers inside one approval are judged", lambda x: [w.update(planVersion=1) for w in find_case(x, "INDISTINGUISHABLE_TARGETS_DO_NOT_END_THE_TASK")["writes"]]),
        ("unsubmitted last approval is judged", lambda x: find_case(x, "SAME_ANSWERS_ABOUT_LOOK_ALIKE_SUBMITS_END_THE_TASK")["writes"].append({"commandId": 705, "type": "CLICK", "planVersion": 3, "sent": True, "result": {"status": "FAILED", "errorCode": "SCREEN_CHANGED"}, "deliveries": 1, "target": "A", "shownAs": "월요일 모임 신청"})),
        ("indistinguishable target loses the flag at the limit", lambda x: find_case(x, "INDISTINGUISHABLE_TARGETS_DO_NOT_END_THE_TASK")["expected"].update(reconciliationRequired=False)),
        ("unsure on the next card opens another card", lambda x: find_case(x, "UNSURE_ON_THE_NEXT_CARD_KEEPS_THE_FIRST_LIMIT")["events"][1]["expect"].update(card=3, about=[])),
        ("next card outlives the first limit", lambda x: find_case(x, "UNSURE_ON_THE_NEXT_CARD_KEEPS_THE_FIRST_LIMIT")["events"][2]["expect"].update(httpStatus=202, code=None, taskStatus="FAILED", reconciliationRequired=False, card=None, about=[], expiresAt=None)),
        ("old card answers the next target", lambda x: find_case(x, "OLD_CARD_DOES_NOT_ANSWER_THE_NEXT_TARGET")["events"][1]["expect"].update(httpStatus=202, code=None)),
        ("field beside two targets gets its own card", lambda x: find_case(x, "FIELD_BESIDE_TWO_TARGETS_HAS_NO_CARD_OF_ITS_OWN")["expected"].update(cards=[[503], [505], [605]])),
        ("model question about two targets asks both at once", lambda x: find_case(x, "MODEL_QUESTION_WITH_TWO_TARGETS_ASKS_THE_FIRST")["expected"].update(about=[505, 605])),
        ("expired approval opens a confirmation card", lambda x: find_case(x, "DECISION_AFTER_24_HOURS_DOES_NOT_OPEN_A_CONFIRMATION_CARD")["events"][1]["expect"].update(taskStatus="AWAITING_INPUT", reconciliationRequired=True)),
        ("expired approval is accepted", lambda x: find_case(x, "DECISION_AFTER_24_HOURS_DOES_NOT_OPEN_A_CONFIRMATION_CARD")["events"][1]["expect"].update(httpStatus=202, code=None, taskStatus="APPROVED")),
        ("expired approval loses the flag", lambda x: find_case(x, "DECISION_AFTER_24_HOURS_DOES_NOT_OPEN_A_CONFIRMATION_CARD")["events"][4]["expect"].update(reconciliationRequired=False)),
        ("changed card keeps the limit of the approval", lambda x: find_case(x, "CHANGED_CARD_HAS_ITS_OWN_24_HOURS_AND_THE_NEXT_CARD_KEEPS_THEM")["events"][1]["expect"].update(waitUntil=86400)),
        ("next card gets its own 24 hours", lambda x: find_case(x, "CHANGED_CARD_HAS_ITS_OWN_24_HOURS_AND_THE_NEXT_CARD_KEEPS_THEM")["events"][4]["expect"].update(waitUntil=176400)),
        ("repeated decision gives a new limit", lambda x: find_case(x, "REPEATED_DECISIONS_DO_NOT_REPEAT_THE_CHANGE")["events"][4]["expect"].update(waitUntil=86600)),
        ("repeated decision repeats the notice", lambda x: find_case(x, "REPEATED_DECISIONS_DO_NOT_REPEAT_THE_CHANGE")["events"][4]["expect"].update(notices=["CLOSED_PLAN_NOT_SUBMITTED"] * 3)),
        ("closed plan is not announced", lambda x: find_case(x, "REPEATED_DECISIONS_DO_NOT_REPEAT_THE_CHANGE")["events"][1]["expect"].update(notices=[])),
        ("site is revoked after the plan is closed", lambda x: find_case(x, "SITE_CANNOT_BE_REVOKED_AFTER_THE_PLAN_IS_CLOSED")["events"][1]["expect"].update(httpStatus=204)),
        ("site stays locked after the answer", lambda x: find_case(x, "SITE_CANNOT_BE_REVOKED_AFTER_THE_PLAN_IS_CLOSED")["events"][5]["expect"].update(httpStatus=409)),
        ("revocation looks for an approved plan", lambda x: find_case(x, "REVOKE_AFTER_THE_PLANS_WERE_REPLACED_AND_CLOSED")["expected"].update(current=204)),
        ("turning on saves the flag without a card", lambda x: find_case(x, "TURNING_ON_P2_CHECKS_AN_APPROVED_TASK")["events"][0]["expect"].update(reconciliationRequired=True)),
        ("submit of an earlier approval ends an unsubmitted one", lambda x: find_case(x, "TURNING_ON_P2_CHECKS_AN_APPROVED_TASK")["events"][7].update(option="APPLIED", expect={"status": "COMPLETED", "reconciliationRequired": False})),
        ("waiting submit is delivered beside an earlier unproven one", lambda x: find_case(x, "WAITING_SUBMIT_IS_NOT_DELIVERED_BESIDE_AN_EARLIER_UNPROVEN_SUBMIT")["events"][0]["expect"].update(delivered=605)),
        ("submit sent once is sent again beside an earlier unproven one", lambda x: find_case(x, "SUBMIT_SENT_ONCE_IS_NOT_SENT_AGAIN_BESIDE_AN_EARLIER_UNPROVEN_SUBMIT")["events"][0]["expect"].update(delivered=605)),
        ("read is held with the submit", lambda x: find_case(x, "READ_IS_DELIVERED_WHILE_A_WAITING_SUBMIT_IS_HELD")["events"][2]["expect"].update(delivered=None)),
        ("submit is held after one proven failure", lambda x: find_case(x, "WAITING_SUBMIT_AFTER_ONE_DELIVERY_IS_DELIVERED")["events"][1]["expect"].update(delivered=None)),
        ("submit is held after a field failure", lambda x: find_case(x, "WAITING_SUBMIT_AFTER_A_FIELD_FAILURE_IS_DELIVERED")["events"][1]["expect"].update(delivered=None)),
        ("field exception looks at one approval only", lambda x: find_case(x, "EARLIER_UNPROVEN_SUBMIT_KEEPS_THE_EXCEPTION_OUT_BEFORE_THE_FLAG_IS_SAVED")["events"][3]["expect"].update(issued=True)),
        ("field exception is refused after one proven failure", lambda x: find_case(x, "EARLIER_SUBMIT_DELIVERED_ONCE_LEAVES_THE_EXCEPTION")["events"][3]["expect"].update(issued=False)),
        ("field exception is on before P2", lambda x: find_case(x, "FIELD_EXCEPTION_BEFORE_P2_IS_REFUSED")["expected"].update(allowed=True)),
        ("P2 waits for the field exception", lambda x: find_case(x, "P2_MAY_COME_WITHOUT_THE_FIELD_EXCEPTION")["expected"].update(allowed=False)),
        ("field exception is on without the reread check", lambda x: find_case(x, "FIELD_EXCEPTION_WITHOUT_THE_REREAD_CHECK_IS_REFUSED")["expected"].update(allowed=True)),
        ("proven failure is asked about", lambda x: find_case(x, "PROVEN_FAILURE_THEN_UNKNOWN_SUBMIT_ANSWERED_APPLIED")["events"][11]["expect"].update(about=[505])),
        ("proven failure keeps the task waiting", lambda x: find_case(x, "PROVEN_FAILURE_THEN_UNKNOWN_SUBMIT_ANSWERED_APPLIED")["events"][12]["expect"].update(status="AWAITING_INPUT", reconciliationRequired=True)),
        ("proven failure gets a card", lambda x: find_case(x, "PROVEN_FAILURE_THAT_LOOKS_THE_SAME_IS_NOT_ASKED")["expected"].update(cards=[[505], [605]])),
        ("same answers inside one approval keep waiting", lambda x: find_case(x, "SAME_ANSWERS_INSIDE_ONE_APPROVAL_END_THE_TASK")["events"][1]["expect"].update(taskStatus="AWAITING_INPUT", reconciliationRequired=True, card=2, about=[605], expiresAt="2027-01-06T09:00:00+09:00")),
        ("last approval without a write is ignored", lambda x: find_case(x, "PROVEN_FAILURE_THAT_LOOKS_THE_SAME_IS_NOT_ASKED").update(lastApprovedPlan=3)),
        ("held submit stays when it is ended at once", lambda x: find_case(x, "HELD_SUBMIT_MAY_BE_ENDED_AT_ONCE")["events"][0]["expect"].update(canceled=[])),
        ("held submit is delivered after it was ended", lambda x: find_case(x, "HELD_SUBMIT_MAY_BE_ENDED_AT_ONCE")["events"][1]["expect"].update(delivered=605)),
        ("submit that was never sent is asked about", lambda x: find_case(x, "HELD_SUBMIT_MAY_BE_ENDED_AT_ONCE")["events"][5]["expect"].update(about=[605])),
        ("ending a held submit loses the flag", lambda x: find_case(x, "HELD_SUBMIT_MAY_BE_ENDED_AT_ONCE")["events"][0]["expect"].update(reconciliationRequired=False)),
        ("sent submit is canceled as unsent", lambda x: find_case(x, "SENT_SUBMIT_IS_NOT_ENDED_AT_ONCE")["events"][0]["expect"].update(canceled=[605])),
        ("submit is ended after one proven failure", lambda x: find_case(x, "SUBMIT_AFTER_ONE_DELIVERY_IS_NOT_ENDED_AT_ONCE")["events"][0]["expect"].update(canceled=[605])),
        ("untrusted count is read as proof", lambda x: find_case(x, "FAILURE_IS_ASKED_ABOUT_WHEN_THE_COUNT_IS_NOT_TRUSTED")["expected"].update(cards=[[605]])),
        ("held submit waits for the 30 seconds", lambda x: find_case(x, "WAITING_SUBMIT_IS_NOT_DELIVERED_BESIDE_AN_EARLIER_UNPROVEN_SUBMIT")["events"][1]["expect"].update(expired={"605": "COMMAND_EXPIRED"})),
        ("held submit does not save the flag", lambda x: find_case(x, "WAITING_SUBMIT_IS_NOT_DELIVERED_BESIDE_AN_EARLIER_UNPROVEN_SUBMIT")["expected"].update(reconciliationRequired=False)),
        ("model is told to try the submit again", lambda x: find_case(x, "REDELIVERED_SUBMIT_PAGE_LOAD_FAILED_IS_TOLD_AS_UNKNOWN")["expected"].update(modelErrorCode="PAGE_LOAD_FAILED")),
        ("stored code is changed with the model record", lambda x: find_case(x, "REDELIVERED_SUBMIT_ELEMENT_NOT_FOUND_IS_TOLD_AS_UNKNOWN")["expected"].update(storedErrorCode="RESULT_UNKNOWN")),
        ("stored code is not what the phone answered", lambda x: find_case(x, "REDELIVERED_SUBMIT_ELEMENT_NOT_FOUND_IS_TOLD_AS_UNKNOWN").update(storedErrorCode="RESULT_UNKNOWN", expected={"storedErrorCode": "RESULT_UNKNOWN", "modelErrorCode": "RESULT_UNKNOWN"})),
        ("unknown count is told as a plain failure", lambda x: find_case(x, "SUBMIT_FAILURE_OF_UNKNOWN_COUNT_IS_TOLD_AS_UNKNOWN")["expected"].update(modelErrorCode="SCREEN_CHANGED")),
        ("proven failure is told as unknown", lambda x: find_case(x, "SUBMIT_FAILURE_AFTER_ONE_DELIVERY_KEEPS_ITS_CODE")["expected"].update(modelErrorCode="RESULT_UNKNOWN")),
        ("field failure is told as unknown", lambda x: find_case(x, "REDELIVERED_FIELD_FAILURE_KEEPS_ITS_CODE")["expected"].update(modelErrorCode="RESULT_UNKNOWN")),
        ("link failure is told as unknown", lambda x: find_case(x, "REDELIVERED_LINK_FAILURE_KEEPS_ITS_CODE")["expected"].update(modelErrorCode="RESULT_UNKNOWN")),
        ("unsent submit is told as unknown", lambda x: find_case(x, "SUBMIT_THAT_WAS_NEVER_SENT_KEEPS_ITS_CODE")["expected"].update(modelErrorCode="RESULT_UNKNOWN")),
        ("model record changes before P2", lambda x: find_case(x, "REDELIVERED_SUBMIT_FAILURE_BEFORE_P2_KEEPS_ITS_CODE")["expected"].update(modelErrorCode="RESULT_UNKNOWN")),
        ("revocation refuses a waiting approval", lambda x: find_case(x, "REVOKE_BEFORE_THE_CARD_IS_CHANGED_CANCELS_AND_TELLS_BOTH_FACTS")["events"][0]["expect"].update(httpStatus=409)),
        ("revocation loses the flag", lambda x: find_case(x, "REVOKE_BEFORE_THE_CARD_IS_CHANGED_CANCELS_AND_TELLS_BOTH_FACTS")["expected"].update(reconciliationRequired=False)),
        ("revocation notice says one fact only", lambda x: find_case(x, "REVOKE_BEFORE_THE_CARD_IS_CHANGED_CANCELS_AND_TELLS_BOTH_FACTS")["events"][1]["expect"].update(notices=["CLOSED_PLAN_NOT_SUBMITTED"])),
        ("revocation marks a proven failure as unknown", lambda x: find_case(x, "REVOKE_BEFORE_THE_CARD_IS_CHANGED_AFTER_ONE_DELIVERY")["events"][1]["expect"].update(reconciliationRequired=True, notices=["EARLIER_SUBMIT_UNKNOWN", "CLOSED_PLAN_NOT_SUBMITTED"])),
        ("revocation looks at the saved flag only", lambda x: find_case(x, "REVOKE_IS_REFUSED_BEFORE_THE_FLAG_IS_SAVED_IN_AN_APPROVED_TASK")["events"][0]["expect"].update(httpStatus=204)),
        ("refused revocation saves the flag", lambda x: find_case(x, "REVOKE_IS_REFUSED_BEFORE_THE_FLAG_IS_SAVED_IN_AN_APPROVED_TASK")["events"][1]["expect"].update(reconciliationRequired=True)),
        ("revocation passes beside another card", lambda x: find_case(x, "REVOKE_IS_REFUSED_BEFORE_THE_FLAG_IS_SAVED_BESIDE_ANOTHER_CARD")["events"][0]["expect"].update(httpStatus=204)),
        ("revocation is refused after one proven failure", lambda x: find_case(x, "REVOKE_AFTER_ONE_DELIVERY_IN_AN_APPROVED_TASK")["events"][0]["expect"].update(httpStatus=409)),
        ("account is deleted while a submit is confirmed", lambda x: find_case(x, "DELETE_ACCOUNT_WHILE_CONFIRMING")["expected"].update(httpStatus=204, code=None, recordsKept=False)),
        ("ended task blocks the account deletion", lambda x: find_case(x, "DELETE_ACCOUNT_AFTER_THE_TASK_ENDED_UNCONFIRMED")["expected"].update(httpStatus=409, code="EXECUTION_IN_PROGRESS", recordsKept=True)),
        ("account deletion before the flag is saved is judged", lambda x: find_case(x, "DELETE_ACCOUNT_AFTER_ONE_PROVEN_FAILURE")["writes"][0].update(deliveries=2)),
        ("account deletion before the flag is saved is refused without a decision", lambda x: find_case(x, "DELETE_ACCOUNT_WHILE_CONFIRMING").update(reconciliationRequired=False)),
        ("different earlier answers keep waiting", lambda x: find_case(x, "DIFFERENT_ANSWERS_ABOUT_EARLIER_LOOK_ALIKES_FOLLOW_THE_LAST")["expected"].update(taskStatus="AWAITING_INPUT", reconciliationRequired=True)),
        ("unmatched earlier result is not told", lambda x: find_case(x, "DIFFERENT_ANSWERS_ABOUT_EARLIER_LOOK_ALIKES_FOLLOW_THE_LAST")["expected"].pop("notice")),
        ("earlier answer decides the end", lambda x: find_case(x, "DIFFERENT_ANSWERS_INSIDE_AN_EARLIER_APPROVAL_FOLLOW_THE_LAST")["events"][2]["expect"].update(taskStatus="COMPLETED")),
        ("different answers about two targets of the last approval are judged", lambda x: [w.update(planVersion=1) for w in find_case(x, "TWO_TARGETS_ARE_ASKED_IN_TURN")["writes"]]),
        ("unclear last answer ends the task", lambda x: find_case(x, "ONE_EARLIER_LOOK_ALIKE_WITH_ANOTHER_ANSWER_IS_ENOUGH_TO_WAIT")["events"][2]["expect"].update(taskStatus="COMPLETED", reconciliationRequired=False, card=None, about=[], expiresAt=None)),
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
    print("PASS: 1.3.0 candidate cases (expiry, late results, 24-hour wait, cancel, replay, resume, confirmation, user confirmation, event sequences, phone start, time budget, screen evidence, revocation, briefing, send limit, reservation, push target, notification) and version")
    print(f"PASS: {rejected} corrupted fixture rejection checks")
