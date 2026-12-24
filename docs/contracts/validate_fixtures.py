"""Stdlib-only consistency checks for the contract examples, not implementation tests."""
from datetime import datetime
from pathlib import Path
import json
import copy

def require(condition, description):
    if not condition:
        raise ValueError(description)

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
    expected_keys = {"commandId","taskId","commandNo","type","isWrite","planVersion","siteOrigin","url","screenCommandId","elementNo","value","direction","expectedValues","expiresAt","expectedTarget"}
    errors = {"ELEMENT_NOT_FOUND","SCREEN_CHANGED","VALUE_MISMATCH","SITE_NOT_ALLOWED","NOT_APPROVED","PAGE_LOAD_FAILED","RESULT_UNKNOWN"}
    keys_screen = {"url","title","text","truncated","hasPasswordField","submissionTargets"}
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
        if command["isWrite"]:
            require(command["planVersion"] == plan["planVersion"], "Write planVersion")
            require(command["screenCommandId"] == list(seen)[-1], "Latest snapshot")
            if kind == "INPUT":
                label = next(x["field"] for x in act["inputs"] if x["elementNo"] == command["elementNo"])
                require(command["value"] == approved_values[label], "Approved value")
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
        require(set(result["screen"]) == keys_screen, "Screen keys")
        require(len(result["screen"]["text"]) <= 20_000, "Screen length")
        seen[command["commandId"]] = command
    for result in data["negativeResults"].values():
        require(result["status"] == "FAILED" and result["errorCode"] in errors, "Failure codes")
    require(data["negativeResults"]["unknown"]["screen"] is None, "Unknown result has no screen")
    require(commands[-1]["type"] == "READ" and not commands[-1]["isWrite"], "Reconciliation is read-only")
    require(data["cards"]["RESULT"]["fields"] == plan["fields"], "Result card values")
    require(data["cards"]["RESULT"]["status"] == "DONE", "Happy-path result status")

def check_rejects_corrupt_examples(data):
    mutations = [
        ("approval version", lambda x: x["approvalRequest"].update(planVersion=99)),
        ("unapproved input", lambda x: x["commands"][2].update(value="다른 값")),
        ("screen mismatch", lambda x: x["commands"][3].update(screenCommandId=501)),
        ("changed target", lambda x: x["commands"][4]["expectedTarget"].update(contextLabel="다른 신청 대상")),
        ("missing key", lambda x: x["commands"][2].pop("planVersion")),
    ]
    for description, mutate in mutations:
        corrupt = copy.deepcopy(data)
        mutate(corrupt)
        try:
            validate(corrupt)
        except (ValueError, KeyError, StopIteration):
            continue
        raise ValueError(f"Validator accepted corrupt fixture: {description}")

if __name__ == "__main__":
    fixtures = json.loads(Path(__file__).with_name("fixtures.json").read_text(encoding="utf-8"))
    validate(fixtures)
    check_rejects_corrupt_examples(fixtures)
    print("PASS: contract fixture keys, enums, approval, approved values, screen chain, target and failure cases")
    print("PASS: 5 corrupted fixture rejection checks")
