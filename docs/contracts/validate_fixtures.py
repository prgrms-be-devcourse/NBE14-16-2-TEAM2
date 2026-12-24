"""Stdlib-only consistency checks for the contract examples, not implementation tests."""
from datetime import datetime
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
    ]
    for description, mutate in mutations:
        corrupt = copy.deepcopy(data)
        mutate(corrupt)
        try:
            validate(corrupt)
        except (ValueError, KeyError, StopIteration, TypeError):
            continue
        raise ValueError(f"Validator accepted corrupt fixture: {description}")

if __name__ == "__main__":
    fixtures = json.loads(Path(__file__).with_name("fixtures.json").read_text(encoding="utf-8"))
    validate(fixtures)
    check_rejects_corrupt_examples(fixtures)
    print("PASS: contract fixture keys, enums, approval, approved values, screen chain, target and failure cases")
    print("PASS: 11 corrupted fixture rejection checks")
