const requestMarker = "<!-- nuvio-bot:needs-info -->";
const bot = "github-actions[bot]";
const day = 24 * 60 * 60 * 1000;

function sections(body) {
  const fields = new Map();
  const parts = body.split(/^#{2,3}[ \t]+(.+)$/gm);
  for (let i = 1; i < parts.length; i += 2) {
    fields.set(parts[i].trim().toLowerCase(), parts[i + 1].trim());
  }
  const field = (...names) => names.map(name => fields.get(name)).find(Boolean) || "";
  return { field, introduction: parts[0].trim() };
}

function reportsCrash(answer, title, description, actual) {
  if (answer) return /^yes$/i.test(answer);
  const crashSummary = /^(?:crash(?:es|ed|ing)?|force[- ]close)(?:\s+(?:on|when|after|during|while|at|in)\b|$)/i;
  const crashEvent = /^(?:the )?(?:app|application|nuvio|player|it)\s+(?:keeps? |always |randomly )?(?:crashes|crashed|crashing|force[- ]close[sd]|closes unexpectedly)\b(?!\s+(?:are|were|have)\b)/i;
  return [title, description, actual].some(text =>
    text.split(/[.!?,;\n]|\b(?:but|however|then)\b/i).map(part => part.trim())
      .some(part => crashSummary.test(part) || crashEvent.test(part) || /^fatal exception:/i.test(part))
  );
}

function useful(value, minimum) {
  const text = value.replace(/^```[^\n]*\n?|```$/g, "").trim().replace(/\s+/g, " ");
  return text.length >= minimum && /[\p{L}\p{N}]/u.test(text) &&
    !/^(_?no response_?|n\/a|na|none|no|not available|same|same issue|same as above|see above|me too|not working|doesn'?t work|does not work|nothing happens|broken|bug|issue|problem|error|failed|failure|help|please fix|crash|crashes|it crashes|see video|see screenshot|as title)$/i.test(text);
}

function assess(issue) {
  const title = issue.title.trim();
  const { field, introduction } = sections(issue.body || "");
  const labels = issue.labels.map(label => label.name.toLowerCase());
  const description = field("bug description", "describe the bug", "detailed description");
  const steps = field("steps to reproduce");
  const expected = field("expected behavior", "expected behaviour", "expected");
  const actual = field("actual behavior", "actual behaviour", "actual");
  const bug = /^\[bug(?: report)?\]/i.test(title) || description || (expected && actual) ||
    (field("problem") && field("proposed fix"));
  const feature = /^\[(?:feature(?: request)?|enhancement)\]/i.test(title) || field("feature request") ||
    (field("problem statement", "problem") && field("proposed solution", "requested behavior", "requested behaviour"));

  if (labels.some(label => ["enhancement", "feature", "feature request"].includes(label))) return {};
  if (!labels.includes("bug")) {
    if (labels.length || Boolean(bug) === Boolean(feature)) return {};
    if (feature) return { label: "enhancement" };
  }

  const summary = title.replace(/^\[[^\]]+\]:?\s*/i, "");
  const details = description || field("description", "what happened", "problem") || introduction || actual;
  const problems = [];
  if (summary.length < 8 || /^(bug report|question|short summary here|title here|#?\d+)$/i.test(summary)) {
    problems.push("Give the issue a short title describing the problem.");
  }
  if (!useful(details, 20)) problems.push("Describe what went wrong and where it happened.");
  if (!useful(details, 80)) {
    if (!useful(steps, 5)) problems.push("List the steps to reproduce it.");
    if (!useful(expected, 3)) problems.push("Describe what you expected.");
    if (!useful(actual, 3)) problems.push("Describe what happened instead.");
  }

  const answer = field("did the app crash or close unexpectedly?");
  const logs = field("logs (required for crash reports)", "logs (optional but helpful)", "logs");
  if (reportsCrash(answer, summary, details, actual) && !useful(logs, 20)) {
    problems.push("Share a crash log or stack trace from the time the app closed. Remove private details first. See [how to capture logs](https://github.com/NuvioMedia/NuvioMobile/blob/cmp-rewrite/CONTRIBUTING.md#how-to-capture-logs-optional).");
  }
  return { label: labels.includes("bug") ? undefined : "bug", problems };
}

function isRequest(comment) {
  return comment?.user?.login === bot && comment.body?.startsWith(requestMarker);
}

function manuallyTriaged(events) {
  const change = events.findLast(event => event.label?.name === "needs-info");
  return (change && change.actor?.login !== bot) || events.some(event => event.event === "reopened");
}

async function triage(github, repo, issue_number, labelOnly = false) {
  const issues = github.rest.issues;
  const target = { ...repo, issue_number };
  const { data: issue } = await issues.get(target);
  if (issue.state !== "open" || issue.pull_request) return;
  const { label, problems } = assess(issue);
  if (!label && !problems) return;

  const events = await github.paginate(issues.listEvents, { ...target, per_page: 100 });
  if (label) {
    if (events.some(event => event.event === "unlabeled" && event.label?.name === label)) return;
    await issues.addLabels({ ...target, labels: [label] });
  }
  if (labelOnly || !problems || manuallyTriaged(events)) return;

  const needsInfo = issue.labels.some(label => label.name === "needs-info");
  if (!problems.length && !needsInfo) return;
  const comments = await github.paginate(issues.listComments, { ...target, per_page: 100 });
  const previous = comments.findLast(isRequest);
  if (!problems.length) {
    if (previous) await issues.removeLabel({ ...target, name: "needs-info" });
    return;
  }

  if (needsInfo && !previous) return;
  if (!needsInfo) await issues.addLabels({ ...target, labels: ["needs-info"] });
  const body = requestDetails(problems);
  if (previous?.body !== body) await issues.createComment({ ...target, body });
}

function requestDetails(problems) {
  return [
    requestMarker,
    "Thanks for reporting this. Could you add the following details?",
    "",
    ...problems.map(problem => "- " + problem),
    "",
    "Edit the report or reply here. If we don't hear back within 1 day, this issue may close automatically.",
  ].join("\n");
}

async function labelUnclassified(github, repo) {
  const q = `repo:${repo.owner}/${repo.repo} is:issue is:open no:label`;
  const items = await github.paginate(github.rest.search.issuesAndPullRequests, { q, per_page: 100 });
  for (const item of items) await triage(github, repo, item.number, true);
}

async function closeUnanswered(github, repo) {
  const issues = github.rest.issues;
  const q = `repo:${repo.owner}/${repo.repo} is:issue is:open label:bug label:needs-info`;
  const items = await github.paginate(github.rest.search.issuesAndPullRequests, { q, per_page: 100 });
  const cutoff = Date.now() - day;
  for (const item of items) {
    const target = { ...repo, issue_number: item.number };
    const events = await github.paginate(issues.listEvents, { ...target, per_page: 100 });
    if (manuallyTriaged(events)) continue;
    const comments = await github.paginate(issues.listComments, { ...target, per_page: 100 });
    const last = comments.at(-1);
    if (!isRequest(last)) continue;
    const requestedAt = Date.parse(last.created_at);
    if (!Number.isFinite(requestedAt) || requestedAt > cutoff) continue;

    const { data: issue } = await issues.get(target);
    const labels = issue.labels.map(label => label.name);
    if (issue.state !== "open" || !labels.includes("bug") || !labels.includes("needs-info")) continue;
    const { problems } = assess(issue);
    if (!problems?.length || last.body !== requestDetails(problems)) continue;
    if (Date.parse(issue.updated_at) > requestedAt) continue;

    await issues.update({ ...target, state: "closed", state_reason: "not_planned" });
    await issues.createComment({
      ...target,
      body: "Closing this report because we haven’t received the requested details. Reply here with them and we can reopen it.",
    });
  }
}

module.exports = { assess, triage, labelUnclassified, closeUnanswered };
