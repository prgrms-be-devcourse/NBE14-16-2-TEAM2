import unittest
from unittest.mock import Mock
from urllib.error import HTTPError

import jira_sync as j


REF = "refs/heads/develop"
HEAD = "a" * 40
MERGE = "b" * 40
BRANCH = "chore/HEDGEV2-1-infra-jira-sync"


def pr_record(draft=False, merged=False, state="open", number=13):
    return {"number": number, "title": "[HEDGEV2-1] chore: test",
            "head": {"ref": BRANCH, "sha": HEAD, "repo": {"full_name": j.REPO}},
            "base": {"ref": "develop", "repo": {"full_name": j.REPO}},
            "state": state, "draft": draft, "merged": merged,
            "merge_commit_sha": MERGE if merged else None}


def run_event(source="push"):
    return {"repository": {"full_name": j.REPO}, "action": "completed",
            "workflow_run": {"id": 7, "run_attempt": 2, "workflow_id": 11,
                             "name": "jira-checks", "event": source, "conclusion": "success",
                             "head_repository": {"full_name": j.REPO}, "head_branch": BRANCH,
                             "head_sha": HEAD}}


def push_event():
    return {"repository": {"full_name": j.REPO}, "ref": REF, "after": MERGE,
            "created": False, "deleted": False, "forced": False}


def replay_event(number="13"):
    return {"repository": {"full_name": j.REPO}, "inputs": {"pr_number": number}}


class FakeGitHub:
    def __init__(self, pr=None, job="title-check", conclusion="success"):
        self.pr = pr if pr is not None else pr_record()
        self.job, self.conclusion = job, conclusion
        self.workflow_id = 11
        self.prs = [self.pr]
        self.calls, self.index_delays = [], 0
        self.job_count = 1
        self.total_count = None

    def get(self, path):
        self.calls.append(path)
        if path == "/actions/workflows/jira-checks.yml":
            return {"id": self.workflow_id}
        if path == "/actions/runs/7/attempts/2/jobs?per_page=100":
            jobs = [{"name": self.job, "conclusion": self.conclusion}] * self.job_count
            return {"jobs": jobs, "total_count": len(jobs) if self.total_count is None else self.total_count}
        if path.startswith("/pulls?"):
            return self.prs
        if path == f"/commits/{MERGE}/pulls?per_page=100":
            if self.index_delays:
                self.index_delays -= 1
                return []
            return self.prs
        if path == "/pulls/13":
            return self.pr
        if path == "/pulls/14":
            return next(p for p in self.prs if p["number"] == 14)
        raise AssertionError(path)


class Rules(unittest.TestCase):
    def test_title_valid(self):
        self.assertEqual(j.pr_key("feat/HEDGEV2-12-be-test", "[HEDGEV2-12] feat: good"), "HEDGEV2-12")

    def test_legacy_and_ticketless_rejected(self):
        for branch, title in [
            ("feat/#12-test", "feat: test"),
            ("develop", "Release"),
            ("feat/HEDGE-1-test", "[HEDGE-1] feat: old project"),
            ("feat/HEDGEV2-1-test", "[HEDGE-1] feat: old title"),
            ("feat/HEDGE-1-test", "[HEDGEV2-1] feat: old branch"),
            (j.BOOTSTRAP_BRANCH, j.BOOTSTRAP_TITLE),
        ]:
            with self.subTest(branch=branch, title=title), self.assertRaises(j.SyncError):
                j.pr_key(branch, title)

    def test_old_branch_event_never_reaches_api(self):
        for source in ("push", "pull_request"):
            event = run_event(source)
            event["workflow_run"]["head_branch"] = "chore/HEDGE-1-infra-jira-sync"
            gh = FakeGitHub()
            self.assertIsNone(j.plan("workflow_run", event, gh, REF, MERGE))
            self.assertFalse(gh.calls)

    def test_manual_replay_rejects_old_project(self):
        for merged in (False, True):
            pr = pr_record(state="closed" if merged else "open", merged=merged)
            pr["head"]["ref"] = "chore/HEDGE-1-infra-jira-sync"
            pr["title"] = "[HEDGE-1] chore: old project"
            with self.assertRaises(j.SyncError):
                j.plan("workflow_dispatch", replay_event(), FakeGitHub(pr), REF, MERGE)

    def test_invalid(self):
        for branch, title in [("feat/HEDGEV2-12-be-test", "[HEDGEV2-99] feat: wrong"),
                              ("feat/HEDGEV2-12-be-test", "feat: no key"),
                              ("feat/HEDGEV2-12-be-test", "[HEDGEV2-12]feat: no space"),
                              ("feat/HEDGEV2-0-be-test", "[HEDGEV2-0] feat: zero"),
                              ("feat/HEDGEV2-12-be-test", "[HEDGEV2-12] feat: "),
                              ("feat/HEDGEV2-12-be-test", "[HEDGEV2-12] feat: ok\n::error::"),
                              ("feat/HEDGEV2-12-be-test;echo", "[HEDGEV2-12] feat: test"),
                              ("feat/#12-test", "[HEDGEV2-12] feat: test")]:
            with self.subTest(branch=branch, title=title), self.assertRaises(j.SyncError):
                j.pr_key(branch, title)

    def test_first_push_requires_proof(self):
        for conclusion in ["skipped", "failure", "cancelled"]:
            with self.subTest(conclusion=conclusion):
                self.assertIsNone(j.plan("workflow_run", run_event(), FakeGitHub(job="first-push", conclusion=conclusion), REF, MERGE))
        self.assertEqual(j.plan("workflow_run", run_event(), FakeGitHub(job="first-push"), REF, MERGE),
                         ("HEDGEV2-1", j.PROGRESS, None))

    def test_first_push_wrong_source(self):
        for field, value in [("event", "workflow_dispatch"), ("conclusion", "failure"), ("name", "other"),
                             ("head_repository", {"full_name": "fork/repo"}), ("head_branch", "feat/OTHER-1-test")]:
            event = run_event()
            event["workflow_run"][field] = value
            self.assertIsNone(j.plan("workflow_run", event, FakeGitHub(), REF, MERGE))

    def test_workflow_identity_and_attempt(self):
        gh = FakeGitHub(job="first-push")
        gh.workflow_id = 999
        with self.assertRaisesRegex(j.SyncError, "identity"):
            j.plan("workflow_run", run_event(), gh, REF, MERGE)
        event = run_event()
        event["workflow_run"]["run_attempt"] = "2/evil"
        with self.assertRaisesRegex(j.SyncError, "identity"):
            j.plan("workflow_run", event, FakeGitHub(), REF, MERGE)

    def test_workflow_job_proof_exact(self):
        gh = FakeGitHub(job="first-push")
        gh.job_count = 2
        self.assertIsNone(j.plan("workflow_run", run_event(), gh, REF, MERGE))
        gh.total_count = 101
        with self.assertRaisesRegex(j.SyncError, "Incomplete"):
            j.plan("workflow_run", run_event(), gh, REF, MERGE)

    def test_open_and_review(self):
        env = run_event("pull_request")
        gh = FakeGitHub()
        self.assertEqual(j.plan("workflow_run", env, gh, REF, MERGE), ("HEDGEV2-1", j.PROGRESS, 13))
        self.assertEqual(j.plan("workflow_run", env, gh, REF, MERGE, "리뷰 중"), ("HEDGEV2-1", "리뷰 중", 13))
        self.assertIn("/actions/runs/7/attempts/2/jobs?per_page=100", gh.calls)
        self.assertIn("/pulls/13", gh.calls)
        self.assertTrue(any("head=prgrms-be-devcourse%3Achore%2FHEDGEV2-1-" in p for p in gh.calls))

    def test_open_requires_title_proof(self):
        for job, conclusion in [("first-push", "success"), ("title-check", "failure"), ("title-check", "skipped")]:
            gh = FakeGitHub(job=job, conclusion=conclusion)
            self.assertIsNone(j.plan("workflow_run", run_event("pull_request"), gh, REF, MERGE))
            self.assertFalse(any(p.startswith("/pulls") for p in gh.calls))

    def test_open_draft_closed_and_stale(self):
        for pr in [pr_record(draft=True), pr_record(state="closed"), pr_record(state="closed", merged=True)]:
            self.assertIsNone(j.plan("workflow_run", run_event("pull_request"), FakeGitHub(pr), REF, MERGE))
        pr = pr_record()
        pr["head"]["sha"] = "c" * 40
        self.assertIsNone(j.plan("workflow_run", run_event("pull_request"), FakeGitHub(pr), REF, MERGE))

    def test_other_repo_and_main(self):
        for side, value in [("head", {"ref": BRANCH, "repo": {"full_name": "fork/repo"}}),
                            ("base", {"ref": "main", "repo": {"full_name": j.REPO}})]:
            pr = pr_record()
            pr[side] = value
            self.assertIsNone(j.plan("workflow_run", run_event("pull_request"), FakeGitHub(pr), REF, MERGE))
            self.assertIsNone(j.plan("workflow_dispatch", replay_event(), FakeGitHub(pr), REF, MERGE))
        event = run_event()
        event["repository"]["full_name"] = "other/repo"
        gh = FakeGitHub()
        self.assertIsNone(j.plan("workflow_run", event, gh, REF, MERGE))
        self.assertFalse(gh.calls)
        self.assertIsNone(j.plan("workflow_dispatch", replay_event(), gh, "refs/heads/feature", MERGE))
        self.assertFalse(gh.calls)

    def test_open_ambiguous_association(self):
        gh = FakeGitHub()
        gh.prs.append(pr_record(number=14))
        with self.assertRaisesRegex(j.SyncError, "Ambiguous"):
            j.plan("workflow_run", run_event("pull_request"), gh, REF, MERGE)

    def test_open_validates_live_title(self):
        pr = pr_record()
        pr["title"] = "[HEDGEV2-99] chore: mismatch"
        with self.assertRaises(j.SyncError):
            j.plan("workflow_run", run_event("pull_request"), FakeGitHub(pr), REF, MERGE)

    def test_merge_verified_squash(self):
        gh = FakeGitHub(pr_record(state="closed", merged=True))
        self.assertEqual(j.plan("push", push_event(), gh, REF, MERGE), ("HEDGEV2-1", j.DONE, 13))
        self.assertIn(f"/commits/{MERGE}/pulls?per_page=100", gh.calls)

    def test_merge_index_delay_and_no_match(self):
        gh = FakeGitHub(pr_record(state="closed", merged=True))
        gh.index_delays = 2
        wait = Mock()
        self.assertEqual(j.merged_action(gh, MERGE, None, wait), ("HEDGEV2-1", j.DONE, 13))
        self.assertEqual(wait.call_count, 2)
        for pr in [pr_record(state="closed"), pr_record(), pr_record(state="closed", merged=True)]:
            if pr["merged"]:
                pr["merge_commit_sha"] = HEAD
            with self.subTest(pr=pr), self.assertRaisesRegex(j.SyncError, "No verified"):
                j.merged_action(FakeGitHub(pr), MERGE, None, Mock())

    def test_merged_fork_and_bootstrap_skipped(self):
        pr = pr_record(state="closed", merged=True)
        pr["head"]["repo"]["full_name"] = "fork/repo"
        self.assertIsNone(j.merged_action(FakeGitHub(pr), MERGE, None, Mock()))
        pr = pr_record(state="closed", merged=True)
        pr["head"]["ref"], pr["title"] = j.BOOTSTRAP_BRANCH, j.BOOTSTRAP_TITLE
        self.assertIsNone(j.merged_action(FakeGitHub(pr), MERGE, None, Mock()))
        self.assertIsNone(j.plan("workflow_dispatch", replay_event(), FakeGitHub(pr), REF, MERGE))
        pr["head"]["ref"], pr["title"] = "feat/legacy", "feat: legacy"
        with self.assertRaises(j.SyncError):
            j.merged_action(FakeGitHub(pr), MERGE, None, Mock())

    def test_dont_trust_push_payload(self):
        for field, value in [("ref", "refs/heads/main"), ("after", HEAD), ("forced", True),
                             ("created", True), ("deleted", True)]:
            event = push_event()
            event[field] = value
            gh = FakeGitHub()
            self.assertIsNone(j.plan("push", event, gh, REF, MERGE))
            self.assertFalse(gh.calls)

    def test_replay_requires_numeric_and_current_state(self):
        for number in ["0", "13/path", "-1", "13\n", 13, "1" * 11]:
            gh = FakeGitHub()
            with self.assertRaises(j.SyncError):
                j.plan("workflow_dispatch", replay_event(number), gh, REF, MERGE)
            self.assertFalse(gh.calls)
        self.assertEqual(j.plan("workflow_dispatch", replay_event(), FakeGitHub(), REF, MERGE),
                         ("HEDGEV2-1", j.PROGRESS, 13))
        self.assertEqual(j.plan("workflow_dispatch", replay_event(), FakeGitHub(pr_record(state="closed", merged=True)), REF, MERGE),
                         ("HEDGEV2-1", j.DONE, 13))
        self.assertIsNone(j.plan("workflow_dispatch", replay_event(), FakeGitHub(pr_record(state="closed")), REF, MERGE))

    def test_invalid_or_mismatched_number(self):
        pr = pr_record()
        pr["number"] = "13/path"
        with self.assertRaises(j.SyncError):
            j.pr_action(pr)
        with self.assertRaises(j.SyncError):
            j.plan("workflow_dispatch", replay_event(), FakeGitHub(pr), REF, MERGE)

    def test_legacy_untrusted_event_no_api(self):
        gh = FakeGitHub()
        self.assertIsNone(j.plan("pull_request_target", {}, gh, REF, MERGE))
        self.assertIsNone(j.plan("pull_request", {"repository": {"full_name": j.REPO}}, gh, REF, MERGE))
        self.assertFalse(gh.calls)

    def test_github_read_error_sanitized(self):
        gh = j.GitHub("FAKE")
        gh.opener = Mock()
        gh.opener.open.side_effect = HTTPError("https://example.invalid", 403, "FAKE", {}, None)
        with self.assertRaisesRegex(j.SyncError, "GitHub HTTP 403"):
            gh.get("/pulls/13")
        req = gh.opener.open.call_args.args[0]
        self.assertEqual(req.full_url, f"https://api.github.com/repos/{j.REPO}/pulls/13")
        self.assertEqual(req.get_method(), "GET")


class FakeJira:
    def __init__(self, state=j.TODO, project="HEDGEV2", allowed=(j.PROGRESS, j.DONE, "리뷰 중"), project_id=j.PROJECT_ID, issue_key="HEDGEV2-1"):
        self.state, self.project, self.allowed = state, project, allowed
        self.project_id, self.issue_key = project_id, issue_key
        self.calls, self.links = [], {}
    def request(self, method, path, body=None):
        self.calls.append((method, path, body))
        if path.endswith("?fields=status,project"):
            return {"key": self.issue_key, "fields": {"project": {"key": self.project, "id": self.project_id}, "status": {"name": self.state}}}
        if method == "GET" and path.endswith("/transitions"):
            return {"transitions": [{"id": str(i), "to": {"name": s}} for i, s in enumerate(self.allowed)]}
        if method == "POST" and path.endswith("/transitions"):
            self.state = self.allowed[int(body["transition"]["id"])]
        if method == "POST" and path.endswith("/remotelink"):
            self.links[body["globalId"]] = body["object"]


class Sync(unittest.TestCase):
    def test_start(self):
        fake = FakeJira()
        j.synchronize(fake, "HEDGEV2-1", j.PROGRESS)
        self.assertEqual(fake.state, j.PROGRESS)
        self.assertEqual(len(fake.calls), 3)

    def test_duplicate_and_late_push(self):
        fake = FakeJira(j.DONE)
        j.synchronize(fake, "HEDGEV2-1", j.PROGRESS)
        self.assertEqual(len(fake.calls), 1)
        self.assertEqual(fake.state, j.DONE)

    def test_pr_links_upsert(self):
        fake = FakeJira()
        for _ in range(2):
            j.synchronize(fake, "HEDGEV2-1", j.PROGRESS, 13)
        self.assertEqual(len(fake.links), 1)
        self.assertEqual(list(fake.links.values())[0]["url"], f"https://github.com/{j.REPO}/pull/13")

    def test_review_and_done(self):
        fake = FakeJira(j.PROGRESS)
        j.synchronize(fake, "HEDGEV2-1", "리뷰 중", 13, review="리뷰 중")
        self.assertEqual(fake.state, "리뷰 중")
        j.synchronize(fake, "HEDGEV2-1", j.DONE, 13, review="리뷰 중")
        self.assertEqual(fake.state, j.DONE)

    def test_other_project_no_write(self):
        for fake in (FakeJira(project="OTHER"), FakeJira(project="HEDGE"),
                     FakeJira(project_id="99999"), FakeJira(project_id=None),
                     FakeJira(issue_key="HEDGE-1")):
            with self.subTest(project=fake.project, project_id=fake.project_id, key=fake.issue_key):
                with self.assertRaises(j.SyncError):
                    j.synchronize(fake, "HEDGEV2-1", j.DONE, 13)
                self.assertEqual([c[0] for c in fake.calls], ["GET"])

    def test_unknown_state_no_transition(self):
        fake = FakeJira("보류")
        with self.assertRaises(j.SyncError):
            j.synchronize(fake, "HEDGEV2-1", j.DONE, 13)
        self.assertEqual(len(fake.calls), 1)

    def test_no_unique_transition(self):
        for allowed in [(), (j.PROGRESS, j.PROGRESS)]:
            fake = FakeJira(allowed=allowed)
            with self.assertRaises(j.SyncError):
                j.synchronize(fake, "HEDGEV2-1", j.PROGRESS)
            self.assertFalse(any(call[0] == "POST" for call in fake.calls))

    def test_invalid_key_never_calls(self):
        for key in ("OTHER-1", "HEDGE-1", "hedgev2-1", "HEDGEV2-0", "HEDGEV2-01", "HEDGEV2-1/evil"):
            fake = FakeJira()
            with self.subTest(key=key), self.assertRaises(j.SyncError):
                j.synchronize(fake, key, j.DONE)
            self.assertFalse(fake.calls)

    def test_api_rejects_redirect(self):
        self.assertIsNone(j.NoRedirect().redirect_request(None, None, 302, "", {}, "https://bad.example"))
        api = j.Jira("test@example.invalid", "FAKE")
        api.opener = Mock()
        api.opener.open.side_effect = HTTPError("https://example.invalid", 403, "FAKE", {}, None)
        with self.assertRaisesRegex(j.SyncError, "403"):
            api.request("GET", "/issue/HEDGEV2-1")
        self.assertEqual(api.opener.open.call_count, 1)


class EndToEndMock(unittest.TestCase):
    def test_push_open_merge_and_late_open(self):
        jira = FakeJira()
        events = [
            ("workflow_run", run_event(), FakeGitHub(job="first-push"), j.PROGRESS),
            ("workflow_run", run_event("pull_request"), FakeGitHub(), j.PROGRESS),
            ("push", push_event(), FakeGitHub(pr_record(state="closed", merged=True)), j.DONE),
            ("workflow_run", run_event("pull_request"), FakeGitHub(), j.DONE),
            ("workflow_dispatch", replay_event(), FakeGitHub(pr_record(state="closed", merged=True)), j.DONE),
        ]
        for name, event, gh, expected in events:
            action = j.plan(name, event, gh, REF, MERGE)
            j.synchronize(jira, *action)
            self.assertEqual(jira.state, expected)
        self.assertEqual(len(jira.links), 1)
        self.assertEqual(list(jira.links.values())[0]["url"], f"https://github.com/{j.REPO}/pull/13")
        transitions = [c for c in jira.calls if c[0] == "POST" and c[1].endswith("/transitions")]
        self.assertEqual(len(transitions), 2)

    def test_ambiguous_merge_fails(self):
        gh = FakeGitHub(pr_record(state="closed", merged=True))
        gh.prs.append(pr_record(state="closed", merged=True, number=14))
        with self.assertRaisesRegex(j.SyncError, "Ambiguous"):
            j.merged_action(gh, MERGE, None, Mock())

    def test_merged_without_commit_fails(self):
        pr = pr_record(state="closed", merged=True)
        pr["merge_commit_sha"] = None
        with self.assertRaisesRegex(j.SyncError, "merge commit SHA"):
            j.plan("workflow_dispatch", replay_event(), FakeGitHub(pr), REF, MERGE)


if __name__ == "__main__":
    unittest.main()
