import { readFile } from 'node:fs/promises';
import { pathToFileURL } from 'node:url';

export const statusContext = 'Tring / PR policy';
const categories = ['bug', 'documentation', 'enhancement'];

export function section(body = '', heading) {
  const lines = body.split(/\r?\n/);
  const start = lines.findIndex((line) => line.trim().replace(/^#{2,6}\s+/, '') === heading &&
    /^#{2,6}\s/.test(line.trim()));
  if (start < 0) return '';
  const level = /^\s*(#+)/.exec(lines[start])[1].length;
  const end = lines.findIndex((line, i) =>
    i > start && new RegExp(`^\\s*#{1,${level}}\\s+`).test(line));
  return lines.slice(start + 1, end < 0 ? undefined : end)
    .join('\n').replace(/<!--[\s\S]*?-->/g, '').trim();
}

function issueDeclaration(body) {
  const visible = (body ?? '').replace(/<!--[\s\S]*?(?:-->|$)/g, '');
  const headings = visible.split(/\r?\n/).filter((line) => /^\s*#{2,6}\s+연결 이슈\s*$/.test(line));
  return { text: section(visible, '연결 이슈'), ambiguous: headings.length > 1 };
}

export function issueReference(body) {
  const { text, ambiguous } = issueDeclaration(body);
  if (ambiguous) return null;
  const reference = /^(close[sd]?|fix(?:es|ed)?|resolve[sd]?|refs?):?[ \t]+#([1-9]\d*)$/i.exec(text);
  if (!reference) return null;
  const number = Number(reference[2]);
  return Number.isSafeInteger(number) ? { number, nonClosing: /^refs?$/i.test(reference[1]) } : null;
}

function resolveIssue(pr, links) {
  const declared = issueReference(pr.body);
  const declaration = issueDeclaration(pr.body);
  if (declaration.ambiguous) return { error: '연결 이슈 영역은 하나만 작성하세요.' };
  if (links.length > 1) return { error: 'GitHub에 연결된 이슈가 두 개 이상입니다. 이슈 하나만 연결하세요.' };
  if (links.length === 1) {
    const linked = links[0];
    if (linked.repository.nameWithOwner !== pr.base.repo.full_name || linked.state !== 'OPEN') {
      return { error: '같은 저장소의 열린 이슈를 연결하세요.' };
    }
    if (declaration.text &&
        (!declared || declared.nonClosing || declared.number !== linked.number)) {
      return { error: '연결 이슈의 선언과 GitHub 실제 연결이 일치하지 않습니다.' };
    }
    return { number: linked.number };
  }
  if (declared?.nonClosing) return { number: declared.number };
  return { error: 'GitHub Development에서 이슈를 연결하거나 연결 이슈에 Ref/Refs #번호 한 줄을 적으세요.' };
}

function isDependabot(pr) {
  return pr.user?.id === 49699333 && pr.user.login === 'dependabot[bot]' && pr.user.type === 'Bot' &&
    pr.head.repo?.full_name === pr.base.repo.full_name && pr.head.ref.startsWith('dependabot/');
}

function isHotfix(pr) {
  return pr.head.repo?.full_name === pr.base.repo.full_name &&
    pr.head.ref.startsWith('hotfix/') && pr.labels.some(({ name }) => name === 'hotfix');
}

function checklist(body) {
  const rows = section(body ?? '', '요구사항 체크포인트').split('\n').filter((line) => line.trim());
  const entries = rows.map((line) => /^\s*- \[([ xX])\]\s+(CP-[1-9]\d*):\s+(\S.*)\s*$/.exec(line));
  if (rows.length === 0 || entries.some((entry) => !entry)) return null;
  const result = entries.map(([, checked, id, text]) => ({ checked: checked !== ' ', id, text: text.trim() }));
  return new Set(result.map(({ id }) => id)).size === result.length ? result : null;
}

export function validate(pr, issue, links = []) {
  if (pr.draft) return 'Draft PR: ready 상태로 바꾼 후 검증하세요.';
  // GitHub API identity, not a user-supplied label, title, or branch name alone.
  // The exception is only for the bot's template; the required build is unchanged.
  if (isDependabot(pr)) return null;
  if (isHotfix(pr)) {
    return section(pr.body ?? '', '긴급 수정 사유') ? null : '긴급 수정 사유와 검증 결과를 남기세요.';
  }
  const reference = resolveIssue(pr, links);
  if (reference.error) return reference.error;
  if (!issue || issue.pull_request || issue.state !== 'open' ||
      issue.number !== reference.number || issue.repository_url !== pr.base.repo.url) {
    return '같은 저장소의 열린 이슈를 연결하세요.';
  }
  const expected = checklist(issue.body);
  const actual = checklist(pr.body);
  if (!expected) return '이슈에 중복 없는 CP 번호와 요구사항 체크포인트를 작성하세요.';
  if (!actual || actual.length !== expected.length ||
      actual.some(({ id, text }, i) => id !== expected[i].id || text !== expected[i].text)) {
    return '이슈의 체크포인트 번호, 문구, 순서를 PR에 그대로 복사하세요.';
  }
  if (actual.some(({ checked }) => !checked)) return '미확인 체크포인트가 있어요. 검증하거나 이슈에서 범위를 다시 합의하세요.';
  const entries = [...section(pr.body ?? '', '검증 근거').matchAll(/^\s*-\s+(CP-[1-9]\d*):\s+(\S.*)$/gm)];
  if (actual.some(({ id }) => !entries.some(([, key, value]) =>
    key === id && !/^[-.?…]+$|^<.*>$|^(TODO|TBD|N\/A)$/i.test(value.trim())))) {
    return '체크한 항목마다 실제 확인 방법과 결과를 검증 근거에 남기세요.';
  }
  return null;
}

export function chooseLabel(issue) {
  const title = issue.title ?? '';
  if ((issue.labels ?? []).some(({ name }) => categories.includes(name))) return null;
  if (/^\[(?:bug|fix)\]/i.test(title)) return 'bug';
  if (/^\[(?:docs?|documentation)\]/i.test(title)) return 'documentation';
  return 'enhancement';
}

export function chooseMilestone(milestones, now = Date.now()) {
  const open = milestones.filter(({ state }) => state === 'open');
  const upcoming = open.filter(({ due_on }) => due_on && Date.parse(due_on) >= now)
    .sort((a, b) => Date.parse(a.due_on) - Date.parse(b.due_on) || a.number - b.number);
  return upcoming[0] ?? open.filter(({ due_on, title }) => !due_on && title !== 'Backlog')
    .sort((a, b) => a.number - b.number)[0] ?? open.find(({ title }) => title === 'Backlog') ?? null;
}

function client(env) {
  const root = `${env.GITHUB_API_URL}/repos/${env.GITHUB_REPOSITORY}`;
  return async function request(path, method = 'GET', payload) {
    const response = await fetch(root + path, {
      method,
      headers: { Authorization: `Bearer ${env.GITHUB_TOKEN}`, Accept: 'application/vnd.github+json',
        'X-GitHub-Api-Version': '2022-11-28', 'User-Agent': 'tring-workflow', 'Content-Type': 'application/json' },
      body: payload === undefined ? undefined : JSON.stringify(payload),
    });
    if (!response.ok) {
      const error = new Error(`GitHub ${method} ${path}: HTTP ${response.status}`);
      error.status = response.status;
      throw error;
    }
    return response.json();
  };
}

export async function readOfficialLinks(env, number, fetcher = fetch) {
  const [owner, repo] = env.GITHUB_REPOSITORY.split('/');
  const query = `query($owner: String!, $repo: String!, $number: Int!, $after: String) {
    repository(owner: $owner, name: $repo) {
      pullRequest(number: $number) {
        closingIssuesReferences(first: 100, after: $after) {
          totalCount pageInfo { hasNextPage endCursor }
          nodes { number state repository { nameWithOwner } }
        }
      }
    }
  }`;
  const links = [];
  const cursors = new Set();
  let after = null;
  let total;
  for (;;) {
    // GraphQL uses POST even for a read-only query; no mutations or write credentials.
    const response = await fetcher(env.GITHUB_GRAPHQL_URL, {
      method: 'POST',
      headers: { Authorization: `Bearer ${env.GITHUB_TOKEN}`, 'Content-Type': 'application/json' },
      body: JSON.stringify({ query, variables: { owner, repo, number, after } }),
    });
    if (!response.ok) throw new Error(`GitHub GraphQL HTTP ${response.status}`);
    const result = await response.json();
    const page = result.data?.repository?.pullRequest?.closingIssuesReferences;
    if ((result.errors !== undefined && (!Array.isArray(result.errors) || result.errors.length > 0)) || !page || !Number.isSafeInteger(page.totalCount) || page.totalCount < 0 ||
        (total !== undefined && total !== page.totalCount) || !Array.isArray(page.nodes) ||
        typeof page.pageInfo?.hasNextPage !== 'boolean') throw new Error('GitHub GraphQL response incomplete');
    total = page.totalCount;
    if (page.nodes.some((item) => !Number.isSafeInteger(item?.number) || item.number <= 0 ||
        !['OPEN', 'CLOSED'].includes(item.state) || typeof item.repository?.nameWithOwner !== 'string')) {
      throw new Error('GitHub GraphQL issue identity incomplete');
    }
    links.push(...page.nodes);
    if (!page.pageInfo.hasNextPage) break;
    after = page.pageInfo.endCursor;
    if (typeof after !== 'string' || !after || cursors.has(after) || links.length >= total) {
      throw new Error('GitHub GraphQL pagination invalid');
    }
    cursors.add(after);
  }
  if (links.length !== total || new Set(links.map(({ repository, number }) =>
    `${repository.nameWithOwner}#${number}`)).size !== total) throw new Error('GitHub GraphQL issue count changed');
  return links;
}

async function all(request, path) {
  const results = [];
  for (let page = 1; ; page++) {
    const items = await request(`${path}${path.includes('?') ? '&' : '?'}per_page=100&page=${page}`);
    results.push(...items);
    if (items.length < 100) return results;
  }
}

async function setupLabels(request) {
  for (const [name, color, description] of [
    ['bug', 'd73a4a', 'Bug report'], ['documentation', '0075ca', 'Documentation'],
    ['enhancement', 'a2eeef', 'Feature or improvement'], ['hotfix', 'b60205', 'Emergency PR exception'],
  ]) {
    try { await request(`/labels/${encodeURIComponent(name)}`); }
    catch (error) {
      if (error.status !== 404) throw error;
      try { await request('/labels', 'POST', { name, color, description }); }
      catch (race) {
        if (race.status !== 422) throw race;
        await request(`/labels/${encodeURIComponent(name)}`);
      }
    }
  }
}

export async function triage(request, event) {
  await setupLabels(request);
  if (!event.issue) return;
  const number = event.issue.number;
  const issue = await request(`/issues/${number}`);
  const label = chooseLabel(issue);
  if (label) await request(`/issues/${number}/labels`, 'POST', { labels: [label] });
  if (issue.milestone || issue.state !== 'open') return;
  let milestone;
  for (let attempt = 0; attempt < 3 && !milestone; attempt++) {
    const milestones = await all(request, '/milestones?state=all');
    milestone = chooseMilestone(milestones);
    if (milestone) break;
    const titles = new Set(milestones.map(({ title }) => title));
    let title = 'Backlog';
    for (let suffix = 2; titles.has(title); suffix++) title = `Backlog ${suffix}`;
    try { milestone = await request('/milestones', 'POST', { title }); }
    catch (error) { if (error.status !== 422) throw error; }
  }
  if (!milestone) throw new Error('No available milestone and could not create one.');
  const current = await request(`/issues/${number}`);
  if (!current.milestone && current.state === 'open') {
    await request(`/issues/${number}`, 'PATCH', { milestone: milestone.number });
  }
}

export async function verify(request, event, env, { publishStatus = true, readLinks = (number) => readOfficialLinks(env, number) } = {}) {
  if (!publishStatus && (!event.pull_request || !Number.isSafeInteger(event.number) || event.number <= 0)) {
    throw new Error('Read-only validation requires a pull request event.');
  }
  const input = event.inputs?.pr_number ?? '';
  if (input && (!publishStatus || event.pull_request || event.issue || !/^[1-9]\d*$/.test(input) ||
      !Number.isSafeInteger(Number(input)))) throw new Error('Invalid PR number for manual recheck.');
  const prs = event.pull_request ? [event.number] : input ? [Number(input)] :
    (await all(request, '/pulls?state=open&base=main')).map(({ number }) => number);
  let failed = false;
  for (const number of prs) {
    const pr = await request(`/pulls/${number}`);
    if (pr.state !== 'open' || pr.base.ref !== 'main' || pr.draft) {
      if (input) {
        console.error(`PR #${number}: Manual recheck requires an open, non-draft PR targeting main.`);
        failed = true;
      }
      continue;
    }
    const exempt = isDependabot(pr) || isHotfix(pr);
    let links = [];
    let linkError = false;
    if (!exempt) {
      try { links = await readLinks(number); }
      catch { linkError = true; }
    }
    // An issue event must also find PRs linked through the Development sidebar.
    // If lookup fails, fail closed rather than leaving potentially stale success.
    if (event.issue && (exempt || (!linkError &&
        !links.some((linked) => linked.repository.nameWithOwner === pr.base.repo.full_name &&
          linked.number === event.issue.number) && issueReference(pr.body)?.number !== event.issue.number))) continue;
    const postStatus = (state, description) => request(`/statuses/${pr.head.sha}`, 'POST', {
      state, context: statusContext, description: [...description].slice(0, 130).join(''),
      target_url: `${env.GITHUB_SERVER_URL}/${env.GITHUB_REPOSITORY}/actions/runs/${env.GITHUB_RUN_ID}`,
    });
    if (publishStatus) await postStatus('pending', 'Checking issue, checkpoints and verification evidence.');
    let issue;
    const linked = !exempt && !linkError ? resolveIssue(pr, links).number : undefined;
    let issueError = false;
    if (linked) {
      try { issue = await request(`/issues/${linked}`); }
      catch (error) { if (error.status !== 404) issueError = true; }
    }
    const error = linkError || issueError ? 'GitHub issue/link lookup failed. Recheck before merging.' : validate(pr, issue, links);
    if (publishStatus) await postStatus(error ? 'failure' : 'success', error ?? 'PR policy passed.');
    if (error) {
      console.error(`PR #${number}: ${error}`);
      failed = true;
    }
  }
  return !failed;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const env = process.env;
  const event = JSON.parse(await readFile(env.GITHUB_EVENT_PATH, 'utf8'));
  const request = client(env);
  if (process.argv[2] === 'triage') await triage(request, event);
  else if (process.argv[2] === 'verify' || process.argv[2] === 'verify-readonly') {
    const publishStatus = process.argv[2] === 'verify';
    if (!(await verify(request, event, env, { publishStatus }))) process.exitCode = 1;
  }
  else throw new Error('Expected triage, verify or verify-readonly mode');
}
