"""HEDGEV2-only Jira REST integration. No third-party Python dependencies."""
import argparse
import base64
import json
import os
import re
import sys
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import HTTPRedirectHandler, Request, build_opener

REPO = "prgrms-be-devcourse/NBE14-16-2-TEAM2"
API = "https://api.atlassian.com/ex/jira/61d7239b-1dc4-41a5-a9b2-969821b4078d/rest/api/3"
PROJECT_KEY = "HEDGEV2"
PROJECT_ID = "10034"
BOOTSTRAP_BRANCH = "chore/hedgev2-collaboration-bootstrap"
BOOTSTRAP_TITLE = "chore: HEDGEV2 협업 설정 초기화"
TYPES = r"feat|fix|refactor|docs|test|chore"
BRANCH = re.compile(rf"(?:{TYPES})/(HEDGEV2-[1-9][0-9]*)-[a-z0-9][a-z0-9-]*")
TITLE = re.compile(rf"\[(HEDGEV2-[1-9][0-9]*)\] (?:{TYPES}): \S[^\r\n]*")
TODO, PROGRESS, DONE = "할 일", "진행 중", "완료"


class SyncError(Exception):
    pass


def branch_key(branch):
    match = BRANCH.fullmatch(branch)
    return match.group(1) if match else None


def pr_key(branch, title):
    # New repository: no legacy or ticketless PRs in the normal flow.
    key = branch_key(branch)
    match = TITLE.fullmatch(title)
    if not key or not match or key != match.group(1):
        raise SyncError("Use matching HEDGEV2 branch and PR title: [HEDGEV2-1] chore: summary")
    return key


def positive_int(value):
    return type(value) is int and value > 0


def valid_sha(value):
    return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{40}", value) is not None


def same_repo_pr(pr):
    head, base = pr.get("head", {}), pr.get("base", {})
    return ((head.get("repo") or {}).get("full_name") == REPO
            and (base.get("repo") or {}).get("full_name") == REPO
            and base.get("ref") == "develop")


def pr_action(pr, review=None):
    """Only call on a live PR record fetched from the fixed GitHub repo."""
    if not same_repo_pr(pr):
        return None
    if pr.get("state") == "closed":
        if pr.get("merged") is not True:
            return None
        if not valid_sha(pr.get("merge_commit_sha")):
            raise SyncError("Merged PR is missing a valid merge commit SHA")
        # The initial configuration PR predates the first Jira ticket.
        # Recognize only that exact merged PR shape; never write Jira for it.
        if (pr["head"].get("ref") == BOOTSTRAP_BRANCH
                and pr.get("title") == BOOTSTRAP_TITLE):
            return None
        target = DONE
    elif pr.get("state") == "open" and pr.get("draft") is False and pr.get("merged") is False:
        target = review or PROGRESS
    else:
        return None
    key = pr_key(pr["head"].get("ref", ""), pr.get("title", ""))
    number = pr.get("number")
    if not positive_int(number):
        raise SyncError("Invalid PR number")
    return key, target, number


def fetch_pr(github, number):
    if not positive_int(number):
        raise SyncError("Invalid PR number")
    pr = github.get(f"/pulls/{number}")
    if pr.get("number") != number:
        raise SyncError("GitHub returned a different PR")
    return pr


def verify_check(github, run, job):
    """Check workflow identity and the original run attempt, not PR artifacts."""
    run_id, attempt = run.get("id"), run.get("run_attempt")
    if not positive_int(run_id) or not positive_int(attempt):
        raise SyncError("Invalid GitHub workflow run identity")
    workflow = github.get("/actions/workflows/jira-checks.yml")
    if not positive_int(workflow.get("id")) or run.get("workflow_id") != workflow["id"]:
        raise SyncError("Unexpected GitHub workflow identity")
    jobs = github.get(f"/actions/runs/{run_id}/attempts/{attempt}/jobs?per_page=100")
    if jobs.get("total_count") != len(jobs["jobs"]):
        raise SyncError("Incomplete workflow job proof")
    matches = [j for j in jobs["jobs"] if j.get("name") == job]
    return len(matches) == 1 and matches[0].get("conclusion") == "success"


def open_action(github, run, review):
    branch, sha = run["head_branch"], run.get("head_sha")
    if not valid_sha(sha):
        raise SyncError("Invalid PR workflow head SHA")
    owner = REPO.split("/")[0]
    query = urlencode({"state": "open", "base": "develop", "head": f"{owner}:{branch}", "per_page": 100})
    candidates = github.get("/pulls?" + query)
    if len(candidates) >= 100:
        raise SyncError("Too many candidate PRs; no Jira write")
    numbers = {pr["number"] for pr in candidates if same_repo_pr(pr)
               and pr["head"].get("ref") == branch}
    if not numbers:
        print("No current same-repository open PR; skip")
        return None
    if len(numbers) != 1:
        raise SyncError("Ambiguous PR association; no Jira write")
    pr = fetch_pr(github, next(iter(numbers)))
    if not same_repo_pr(pr) or pr["head"].get("ref") != branch or pr["head"].get("sha") != sha:
        print("Stale or mismatched PR event; skip")
        return None
    if pr.get("state") != "open":
        return None  # develop push handles the merge; a close alone changes nothing.
    return pr_action(pr, review)


def merged_action(github, sha, review, wait=time.sleep):
    """Squash-and-merge advances protected develop by the PR's squash SHA."""
    if not valid_sha(sha):
        raise SyncError("Invalid develop push SHA")
    # The commit-to-PR index may lag just after a merge.
    for delay in (0, 2, 5):
        if delay:
            wait(delay)
        candidates = github.get(f"/commits/{sha}/pulls?per_page=100")
        if len(candidates) >= 100:
            raise SyncError("Too many merge candidates; no Jira write")
        matches = []
        for number in {p["number"] for p in candidates}:
            pr = fetch_pr(github, number)
            if ((pr.get("base", {}).get("repo") or {}).get("full_name") == REPO
                    and pr.get("base", {}).get("ref") == "develop" and pr.get("state") == "closed"
                    and pr.get("merged") is True and pr.get("merge_commit_sha") == sha):
                matches.append(pr)
        if len(matches) == 1:
            return pr_action(matches[0], review)
        if len(matches) > 1:
            raise SyncError("Ambiguous merged PR; no Jira write")
    raise SyncError("No verified PR for develop push; use manual PR replay after checking")


def plan(event_name, event, github, ref, sha, review=None):
    """Resolve an eligible Jira action using only GitHub API data and trusted events."""
    if event.get("repository", {}).get("full_name") != REPO or ref != "refs/heads/develop":
        return None
    if event_name == "workflow_run":
        run = event.get("workflow_run", {})
        branch = run.get("head_branch") or ""
        if not (event.get("action") == "completed" and run.get("name") == "jira-checks"
                and run.get("conclusion") == "success"
                and (run.get("head_repository") or {}).get("full_name") == REPO
                and branch_key(branch)):
            return None
        if run.get("event") == "push":
            if verify_check(github, run, "first-push"):
                return branch_key(branch), PROGRESS, None
            return None
        if run.get("event") == "pull_request" and verify_check(github, run, "title-check"):
            return open_action(github, run, review)
        return None
    if event_name == "push":
        if (event.get("ref") != ref or event.get("created") or event.get("deleted")
                or event.get("forced") or event.get("after") != sha):
            return None
        return merged_action(github, sha, review)
    if event_name == "workflow_dispatch":
        number = (event.get("inputs") or {}).get("pr_number")
        if not isinstance(number, str) or not re.fullmatch(r"[1-9][0-9]{0,9}", number):
            raise SyncError("Provide a positive numeric PR number")
        return pr_action(fetch_pr(github, int(number)), review)
    return None


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class GitHub:
    """Read-only fixed-repository API; never follow redirects or read PR code."""
    def __init__(self, token):
        self.opener = build_opener(NoRedirect())
        self.headers = {"Authorization": f"Bearer {token}", "Accept": "application/vnd.github+json"}

    def get(self, path):
        req = Request(f"https://api.github.com/repos/{REPO}" + path, headers=self.headers)
        try:
            with self.opener.open(req, timeout=10) as res:
                return json.load(res)
        except HTTPError as exc:
            raise SyncError(f"GitHub HTTP {exc.code}; no unverified Jira write") from None
        except (URLError, TimeoutError, ValueError, OSError):
            raise SyncError("GitHub request failed; no unverified Jira write") from None


class Jira:
    def __init__(self, email, token):
        self.auth = "Basic " + base64.b64encode(f"{email}:{token}".encode()).decode("ascii")
        self.opener = build_opener(NoRedirect())

    def request(self, method, path, body=None):
        headers = {"Authorization": self.auth, "Accept": "application/json",
                   "Content-Type": "application/json"}
        req = Request(API + path, data=json.dumps(body).encode() if body is not None else None,
                      headers=headers, method=method)
        try:
            with self.opener.open(req, timeout=15) as res:
                raw = res.read()
                return json.loads(raw) if raw else None
        except HTTPError as exc:
            # Never log response body, credentials, or private issue details.
            raise SyncError(f"Jira HTTP {exc.code}; check scope, permission, configuration") from None
        except (URLError, TimeoutError, ValueError, OSError):
            raise SyncError("Jira request failed; verify actual state before retry") from None


def synchronize(jira, key, target, number=None, review=None):
    if not re.fullmatch(r"HEDGEV2-[1-9][0-9]*", key):
        raise SyncError("Invalid issue key")
    states = [TODO, PROGRESS] + ([review] if review else []) + [DONE]
    if len(states) != len(set(states)) or target not in states:
        raise SyncError("Invalid status configuration")
    path = f"/issue/{key}"
    issue = jira.request("GET", path + "?fields=status,project")
    fields = issue["fields"]
    if (issue["key"] != key or fields["project"]["key"] != PROJECT_KEY
            or fields["project"].get("id") != PROJECT_ID):
        raise SyncError("Issue does not belong to HEDGEV2")
    current = fields["status"]["name"]
    if current not in states:
        raise SyncError("Unknown Jira status; no transition performed")
    # Remote link is upserted, not appended. No private Jira fields in GitHub.
    if number is not None:
        if type(number) is not int or number <= 0:
            raise SyncError("Invalid PR number")
        jira.request("POST", path + "/remotelink", {
            "globalId": f"github:{REPO}:pr:{number}",
            "object": {"url": f"https://github.com/{REPO}/pull/{number}",
                       "title": f"GitHub PR #{number}"}})
    if states.index(current) >= states.index(target):
        print(f"{key}: already at or beyond requested state")
        return
    available = jira.request("GET", path + "/transitions")["transitions"]
    matches = [t["id"] for t in available if t.get("to", {}).get("name") == target]
    if len(matches) != 1:
        raise SyncError("No unique allowed transition to requested status; resolve in Jira")
    jira.request("POST", path + "/transitions", {"transition": {"id": matches[0]}})
    print(f"{key}: status updated")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("mode", choices=("check", "sync"))
    args = parser.parse_args()
    with open(os.environ["GITHUB_EVENT_PATH"], encoding="utf-8") as f:
        event = json.load(f)
    if args.mode == "check":
        pr = event["pull_request"]
        key = pr_key(pr["head"]["ref"], pr["title"])
        print(f"{key}: title/branch valid")
        return
    review = os.environ.get("JIRA_REVIEW_STATUS") or None
    gh_token = os.environ.get("GH_TOKEN")
    if not gh_token:
        raise SyncError("GitHub read token unavailable")
    action = plan(os.environ["GITHUB_EVENT_NAME"], event, GitHub(gh_token),
                  os.environ["GITHUB_REF"], os.environ["GITHUB_SHA"], review)
    if action is None:
        print("No eligible HEDGEV2 action")
        return
    email, token = os.environ.get("JIRA_USER_EMAIL"), os.environ.get("JIRA_API_TOKEN")
    if not email or not token:
        raise SyncError("Jira credentials are not configured; no API call made")
    synchronize(Jira(email, token), *action, review=review)


if __name__ == "__main__":
    try:
        main()
    except (SyncError, KeyError, TypeError, ValueError, OSError) as exc:
        print("::error::" + (str(exc) if isinstance(exc, SyncError) else "Invalid event or API response"))
        sys.exit(1)
