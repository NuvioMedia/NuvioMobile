const assert = require("node:assert/strict");
const test = require("node:test");
const { assess, triage, labelUnclassified, closeUnanswered } = require("./triage");

const repo = { owner: "owner", repo: "repo" };
const description = "Opening the details screen on Android shows two overlapping sets of tabs at the bottom of the screen.";
const question = "### Did the app crash or close unexpectedly?";
const report = { number: 1, title: "[Bug]: Overlapping tabs", body: description, labels: [], state: "open" };

test("only classify unambiguous reports and respect existing labels", () => {
  const classify = (title, body = "", labels = []) => assess({ title, body, labels }).label;
  assert.equal(classify(report.title, description), "bug");
  assert.equal(classify("Playback", "### Bug description\nAudio is out of sync"), "bug");
  assert.equal(classify("[Feature]: Offline mode"), "enhancement");
  assert.equal(classify("Offline", "### Problem statement\nNo data\n### Proposed solution\nShow downloads"), "enhancement");
  assert.equal(classify("Playback question"), undefined);
  assert.equal(classify("[Feature]: Playback", "### Bug description\nLag"), undefined);
  assert.equal(classify(report.title, description, [{ name: "enhancement" }]), undefined);
  const body = description + "\n## Steps to reproduce\nOpen Settings\n## Expected\nOne tab\n## Actual\nTwo";
  assert.deepEqual(assess({ ...report, body }).problems, []);
});

test("non-crash reports and reproduction steps do not trigger log requests", () => {
  for (const text of [
    "There's no error or crash.", "No error message or crash occurs.", "No crash or freeze occurs.",
    "No crash or error code occurs.", "Nothing crashes.", "The application does not crash or freeze.",
    "This issue is unrelated to app crashes.", "The app crashes are gone but the subtitle bug remains.",
  ]) {
    const body = "### Bug description\n### Description\n" + description +
      "\n### Steps to reproduce\nForce close the app and reopen it.\n### Actual behavior\n" + text;
    assert.deepEqual(assess({ ...report, body }).problems, [], text);
  }
});

test("use the explicit crash answer first and recognize clear legacy crash reports", () => {
  const missingLogs = body => assess({ ...report, body }).problems.some(problem => problem.includes("crash log"));
  assert.equal(missingLogs(description + "\n" + question + "\nYes\n### Logs\n_No response_"), true);
  assert.equal(missingLogs("The app crashes.\n" + question + "\nNo"), false);
  assert.equal(missingLogs("The app crashes.\n" + question + "\nNot sure"), false);
  assert.equal(missingLogs("The app crashes without warning."), true);
  assert.equal(missingLogs("No crash on Android, but the app crashes on iOS."), true);
  assert.equal(missingLogs("The player force closes on launch."), true);
});

function tracker() {
  const issue = { ...report, body: description + "\n" + question + "\nYes", labels: [] };
  const events = [];
  const comments = [];
  const issues = {
    get: () => ({ data: issue }),
    listEvents: () => events,
    listComments: () => comments,
    addLabels: ({ labels }) => issue.labels.push(...labels.map(name => ({ name }))),
    removeLabel: ({ name }) => { issue.labels = issue.labels.filter(label => label.name !== name); },
    createComment: ({ body }) => comments.push({ user: { login: "github-actions[bot]" }, body }),
    update: ({ state }) => { issue.state = state; },
  };
  const github = {
    rest: { issues, search: { issuesAndPullRequests: () => [issue] } },
    paginate: method => method(),
  };
  return { github, issue, events, comments };
}

test("ask once before closing and clear the bot label when logs are supplied", async () => {
  const { github, issue, comments } = tracker();
  await triage(github, repo, 1);
  await triage(github, repo, 1);
  assert.equal(issue.state, "open");
  assert.deepEqual(issue.labels.map(label => label.name), ["bug", "needs-info"]);
  assert.equal(comments.length, 1);
  assert.match(comments[0].body, /crash log/);
  issue.body += "\n### Logs (required for crash reports)\n```shell\nFATAL EXCEPTION: main thread on startup\n```";
  await triage(github, repo, 1);
  assert.deepEqual(issue.labels, [{ name: "bug" }]);
});

test("manual backfill only adds labels and respects manual removals", async () => {
  const { github, events, issue, comments } = tracker();
  await labelUnclassified(github, repo);
  assert.deepEqual(issue.labels, [{ name: "bug" }]);
  assert.equal(comments.length, 0);
  events.push({ event: "unlabeled", label: issue.labels.pop() });
  await triage(github, repo, 1);
  assert.deepEqual(issue.labels, []);
});

test("editing a reopened or manually reviewed report does not restart automatic requests", async () => {
  for (const event of [{ event: "reopened" }, { event: "unlabeled", label: { name: "needs-info" } }]) {
    const { github, issue, events, comments } = tracker();
    events.push(event);
    await triage(github, repo, 1);
    assert.deepEqual(issue.labels, [{ name: "bug" }]);
    assert.equal(comments.length, 0);
  }
});

test("only close an unanswered bot request after at least a day", async () => {
  const { github, issue, comments } = tracker();
  await triage(github, repo, 1);
  issue.updated_at = comments[0].created_at = new Date().toISOString();
  await closeUnanswered(github, repo);
  assert.equal(issue.state, "open");
  issue.updated_at = comments[0].created_at = new Date(Date.now() - 25 * 3600000).toISOString();
  await closeUnanswered(github, repo);
  assert.equal(issue.state, "closed");
});

test("protect replies, edits, reopens and manual triage from the one-day sweep", async () => {
  for (const change of [
    ({ comments }) => comments.push({ user: { login: "reporter" }, body: "Logs attached" }),
    ({ comments }) => { comments[0].user.login = "reporter"; },
    ({ comments }) => comments.pop(),
    ({ issue }) => { issue.updated_at = new Date().toISOString(); },
    ({ issue }) => { issue.body = description; },
    ({ issue }) => issue.labels.pop(),
    ({ events }) => events.push({ event: "reopened" }),
    ({ events }) => events.push({ event: "labeled", label: { name: "needs-info" }, actor: { login: "reviewer" } }),
  ]) {
    const state = tracker();
    await triage(state.github, repo, 1);
    state.issue.updated_at = state.comments[0].created_at = "2026-01-01T00:00:00Z";
    change(state);
    await closeUnanswered(state.github, repo);
    assert.equal(state.issue.state, "open");
  }
});
