import assert from 'node:assert/strict';
import test from 'node:test';
import { chooseLabel, chooseMilestone, issueReference, readOfficialLinks, section, statusContext, triage, validate, verify } from './github-workflow.mjs';

const repo = { full_name: 'team/tring', url: 'https://api.github.test/repos/team/tring' };
const base = { ref: 'main', repo };
const linked = { number: 42, state: 'OPEN', repository: { nameWithOwner: repo.full_name } };
const official = [linked];
const issue = {
  state: 'open', number: 42, repository_url: repo.url,
  body: '### 요구사항 체크포인트\n\n- [ ] CP-1: 데이터가 유지된다.\n- [ ] CP-2: 테스트 통과',
};
const body = [
  '## 연결 이슈', 'Closes #42',
  '## 작업 히스토리', '기존 흐름을 정리했다.',
  '## 최종 결정 사항', '동작은 유지한다.',
  '## 요구사항 체크포인트', '- [x] CP-1: 데이터가 유지된다.', '- [X] CP-2: 테스트 통과',
  '## 검증 근거', '- CP-1: 마이그레이션 뒤 기존 행이 남아 있음을 조회.', '- CP-2: gradlew test 성공 확인.',
].join('\n');
const request = (overrides = {}) => ({
  number: 17, state: 'open', draft: false, labels: [], base,
  head: { ref: 'feature/test', repo, sha: 'test-sha' },
  body, ...overrides,
});

test('reads GitHub issue form headings, Windows newlines and the final section', () => {
  assert.equal(section('### 요구사항 체크포인트\r\nhello\r\n### other\r\nnext', '요구사항 체크포인트'), 'hello');
  assert.equal(section(body, '검증 근거').split('\n').length, 2);
  assert.deepEqual(issueReference(body), { number: 42, nonClosing: false });
});

test('normal PR requires exactly one actual same-repository issue or an explicit non-closing reference', () => {
  for (const keyword of ['Closes', 'Fixes', 'Resolves', 'Close:', 'Fixed', 'Ref', 'Refs', 'rEfS']) {
    const pr = request({ body: body.replace('Closes #42', `${keyword} #42`) });
    const nonClosing = /^refs?$/i.test(keyword);
    const links = nonClosing ? [] : official;
    assert.deepEqual(issueReference(pr.body), { number: 42, nonClosing });
    assert.equal(validate(pr, issue, links), null);
    assert.ok(validate(pr, issue, nonClosing ? official : []));
    for (const invalid of [
      undefined, { ...issue, state: 'closed' }, { ...issue, pull_request: {} },
      { ...issue, number: 43 }, { ...issue, repository_url: 'https://api.github.test/repos/other/repo' },
    ]) {
      assert.ok(validate(pr, invalid, links));
    }
  }
  const manual = request({ body: body.replace('## 연결 이슈\nCloses #42\n', '') });
  assert.equal(validate(manual, issue, official), null);
  assert.ok(validate(manual, issue, []));
  for (const links of [
    [{ ...linked, state: 'CLOSED' }], [{ ...linked, repository: { nameWithOwner: 'other/repo' } }],
    [linked, { ...linked, number: 43 }], [{ ...linked, number: 43 }],
  ]) assert.ok(validate(request(), issue, links));
  for (const invalid of [
    '<!-- Closes #42 -->', '<!-- Ref #42 -->', 'Closes other/repo#42', 'Ref other/repo#42',
    'Closes #42\nCloses #43', 'Closes #42\nRef #43', 'Ref #42\nRefs #42',
    'Ref #42\nCloses other/repo#43', 'Ref #42 #43', 'Ref\n#42', 'See #42',
    'Ref #0', 'Refs #042', 'Ref #9007199254740992',
  ]) {
    const pr = request({ body: body.replace('Closes #42', invalid) });
    assert.equal(issueReference(pr.body), null);
    assert.ok(validate(pr, issue, []));
    if (!invalid.startsWith('<!--')) assert.ok(validate(pr, issue, official));
  }
  assert.ok(validate(request({ body: manual.body + '\n\nMention Ref #42 elsewhere.' }), issue, []));
  assert.ok(validate(request({ body: manual.body + '\n<!--\n## 연결 이슈\nRef #42\n## other\n-->' }), issue, []));
  assert.ok(validate(request({ body: body.replace('Closes #42', 'Ref #42\n## 연결 이슈\nRefs #43') }), issue, []));
  assert.ok(validate(request({ body: body.replace('Closes #42', 'Closes #42\n## 연결 이슈\nRefs #43') }), issue, official));
});

test('CP text and ordering must match, with all checked and meaningful evidence per CP', () => {
  assert.equal(validate(request(), issue, official), null);
  for (const changed of [
    body.replace('데이터가 유지된다.', '문구 변경'),
    body.replace('- [X] CP-2', '- [ ] CP-2'),
    body.replace('gradlew test 성공 확인.', 'TODO'),
    body.replace('gradlew test 성공 확인.', '<결과를 적으세요>'),
    body.replace('- CP-2: gradlew test 성공 확인.', '<!-- - CP-2: 실제 여부 알 수 없음 -->'),
    body.replace('- [x] CP-1: 데이터가 유지된다.\n- [X] CP-2: 테스트 통과', '- [x] CP-2: 테스트 통과\n- [x] CP-1: 데이터가 유지된다.'),
  ]) {
    for (const keyword of ['Closes', 'Ref', 'Refs']) {
      assert.ok(validate(request({ body: changed.replace('Closes #42', `${keyword} #42`) }), issue, keyword === 'Closes' ? official : []));
    }
  }
  assert.ok(validate(request(), { ...issue, body: issue.body.replace('CP-2:', 'CP-1:') }, official));
});

test('hotfix exception requires branch, same repository, team label and a reason', () => {
  const hotfix = request({
    body: '## 긴급 수정 사유\n장애 대응. 복구 후 응답 확인.',
    labels: [{ name: 'hotfix' }], head: { ref: 'hotfix/outage', repo },
  });
  assert.equal(validate(hotfix, undefined), null);
  assert.ok(validate({ ...hotfix, labels: [] }, undefined));
  assert.ok(validate({ ...hotfix, head: { ...hotfix.head, repo: { full_name: 'external/tring' } } }, undefined));
  assert.ok(validate({ ...hotfix, head: { ...hotfix.head, ref: 'feature/outage' } }, undefined));
  assert.ok(validate({ ...hotfix, body: '## 긴급 수정 사유\n<!-- 작성하세요 -->' }, undefined));
  assert.ok(validate({ ...hotfix, draft: true }, undefined));
});

test('issue categories preserve existing type labels and classify issue form prefixes', () => {
  assert.equal(chooseLabel({ title: '[bug] failed' }), 'bug');
  assert.equal(chooseLabel({ title: '[docs] note' }), 'documentation');
  assert.equal(chooseLabel({ title: 'New work' }), 'enhancement');
  assert.equal(chooseLabel({ title: '[docs] note', labels: [{ name: 'bug' }] }), null);
});

test('choose the next dated milestone, then active undated work, then backlog', () => {
  const now = Date.parse('2030-01-01T00:00:00Z');
  const row = (number, title, date, state = 'open') => ({ number, title, due_on: date, state });
  const backlog = row(1, 'Backlog', null);
  const undated = row(2, 'Beta', null);
  const closed = row(3, 'Closed', '2030-01-02', 'closed');
  const earlier = row(4, 'Earlier', '2030-02-02');
  const later = row(5, 'Later', '2030-02-03');
  assert.equal(chooseMilestone([closed, later, backlog, earlier, undated], now), earlier);
  assert.equal(chooseMilestone([closed, backlog, undated], now), undated);
  assert.equal(chooseMilestone([closed, backlog], now), backlog);
  assert.equal(chooseMilestone([closed], now), null);
});

test('triage creates a fallback milestone and does not replace pre-assigned fields', async () => {
  const calls = [];
  let current = { title: '[bug] outage', state: 'open', labels: [] };
  const fake = async (path, method = 'GET', data) => {
    calls.push({ path, method, data });
    if (path === '/issues/42' && method === 'GET') return current;
    if (path.startsWith('/milestones?')) return [];
    if (path === '/milestones') return { number: 1, title: 'Backlog' };
    return {};
  };
  await triage(fake, { issue: { number: 42 } });
  assert.ok(calls.some(({ method, data }) => method === 'POST' && data.labels?.[0] === 'bug'));
  assert.ok(calls.some(({ method, data }) => method === 'PATCH' && data.milestone === 1));
  calls.length = 0;
  current = { ...current, labels: [{ name: 'bug' }], milestone: { number: 999 } };
  await triage(fake, { issue: { number: 42 } });
  assert.ok(calls.every(({ method }) => method === 'GET'));
});

const env = { GITHUB_SERVER_URL: 'https://github.com', GITHUB_REPOSITORY: 'team/tring', GITHUB_RUN_ID: '1' };

test('publish PR policy on the actual head SHA, not the base commit', async () => {
  const writes = [];
  const fake = async (path, method = 'GET', data) => {
    if (path === '/pulls/17') return request();
    if (path === '/issues/42') return issue;
    if (method === 'POST') writes.push([path, data.state, data.context]);
    return {};
  };
  await verify(fake, { pull_request: {}, number: 17 }, env, { readLinks: async () => official });
  assert.deepEqual(writes, [
    ['/statuses/test-sha', 'pending', statusContext],
    ['/statuses/test-sha', 'success', statusContext],
  ]);
});

test('recheck official (including sidebar) and non-closing references on issue changes', async () => {
  for (const keyword of ['Closes', 'Ref', 'Refs', '']) {
    const pr = request({ body: body.replace('Closes #42', keyword ? `${keyword} #42` : '') });
    const unrelated = request({ number: 18, body: body.replace('Closes #42', 'Refs #43') });
    for (const [action, linkedIssue, expected] of [
      ['closed', { ...issue, state: 'closed' }, false],
      ['reopened', issue, true],
      ['edited', { ...issue, body: issue.body.replace('테스트 통과', '다른 테스트') }, false],
    ]) {
      const writes = [];
      const fake = async (path, method = 'GET', data) => {
        if (path.startsWith('/pulls?')) return [pr, unrelated];
        if (path === '/pulls/17') return pr;
        if (path === '/pulls/18') return unrelated;
        if (path === '/issues/42') return linkedIssue;
        if (path.startsWith('/statuses/') && method === 'POST') { writes.push(data.state); return {}; }
        assert.fail(`Unexpected request: ${path}`);
      };
      const readLinks = async (number) => number === 18 || /^refs?$/i.test(keyword) ? [] :
        [{ ...linked, state: action === 'closed' ? 'CLOSED' : 'OPEN' }];
      assert.equal(await verify(fake, { action, issue: { number: 42 } }, env, { readLinks }), expected);
      assert.deepEqual(writes, ['pending', expected ? 'success' : 'failure']);
    }
  }
});

test('ordinary PR REST checks are read-only; official relationship is a GraphQL query, not a mutation', async () => {
  for (const [pr, links, linkedIssue, expected] of [
    [request(), official, issue, true],
    [request({ body: body.replace('Closes #42', 'Ref #42') }), [], issue, true],
    [request({ body: body.replace('Closes #42', 'Refs #42') }), [], issue, true],
    [request({ body: body.replace('Closes #42', 'Ref #42') }), [], { ...issue, state: 'closed' }, false],
    [request({ body: body.replace('Closes #42', 'Ref #42') }), official, issue, false],
    [request({ body: body.replace('Closes #42', 'See #42') }), [], undefined, false],
    [request(), [], issue, false],
    [request(), official, { ...issue, state: 'closed' }, false],
    [request({ draft: true }), [], undefined, true],
  ]) {
    const calls = [];
    const fake = async (path, method = 'GET') => {
      calls.push([path, method]);
      assert.equal(method, 'GET');
      if (path === '/pulls/17') return pr;
      if (path === '/issues/42') return linkedIssue;
      assert.fail(`Unexpected request: ${path}`);
    };
    assert.equal(await verify(fake, { pull_request: {}, number: 17 }, env, {
      publishStatus: false, readLinks: async () => { assert.ok(!pr.draft); return links; },
    }), expected);
    assert.ok(calls.length >= 1);
    assert.ok(calls.every(([, method]) => method === 'GET'));
  }
});

test('GraphQL paginates, checks exact count and rejects errors or partial data', async () => {
  const graphqlEnv = { ...env, GITHUB_GRAPHQL_URL: 'https://api.github.test/graphql', GITHUB_TOKEN: 'fake-test' };
  const page = (nodes, totalCount, hasNextPage = false, endCursor = null) => ({
    data: { repository: { pullRequest: { closingIssuesReferences: { nodes, totalCount, pageInfo: { hasNextPage, endCursor } } } } },
  });
  const calls = [];
  const fetcher = async (url, options) => {
    assert.equal(url, graphqlEnv.GITHUB_GRAPHQL_URL);
    assert.equal(options.method, 'POST');
    const { query, variables } = JSON.parse(options.body);
    assert.match(query, /^query\(/);
    assert.match(query, /closingIssuesReferences/);
    assert.equal(variables.number, 17);
    calls.push(variables.after);
    return { ok: true, json: async () => variables.after === null ?
      page(official, 2, true, 'cursor') : page([{ ...linked, number: 43 }], 2) };
  };
  assert.deepEqual(await readOfficialLinks(graphqlEnv, 17, fetcher), [linked, { ...linked, number: 43 }]);
  assert.deepEqual(calls, [null, 'cursor']);
  for (const result of [
    { errors: [{ message: 'forbidden' }], ...page([], 0) },
    { errors: {}, ...page([], 0) },
    { data: { repository: null } },
    page(official, 2),
    page([null], 1),
    page(official, 1, true, 'cursor'),
    page([linked, linked], 2),
  ]) await assert.rejects(readOfficialLinks(graphqlEnv, 17, async () => ({ ok: true, json: async () => result })));
  await assert.rejects(readOfficialLinks(graphqlEnv, 17, async () => ({ ok: false, status: 403 })));
});

test('GraphQL or REST API failures never accept a Ref fallback or publish success', async () => {
  const pr = request({ body: body.replace('Closes #42', 'Ref #42') });
  for (const failGraph of [true, false]) {
    const writes = [];
    const fake = async (path, method, data) => {
      if (path === '/pulls/17') return pr;
      if (path === '/issues/42') throw new Error('REST unavailable');
      if (path === '/statuses/test-sha' && method === 'POST') { writes.push(data.state); return {}; }
      assert.fail(path);
    };
    const readLinks = async () => { if (failGraph) throw new Error('GraphQL unavailable'); return []; };
    assert.equal(await verify(fake, { inputs: { pr_number: '17' } }, env, { readLinks }), false);
    assert.deepEqual(writes, ['pending', 'failure']);
  }
});

test('manual recheck targets one PR, with global behavior retained for empty input', async () => {
  const calls = [];
  const fake = async (path, method = 'GET') => {
    calls.push(path);
    if (path.startsWith('/pulls?')) return [request()];
    if (path === '/pulls/17') return request();
    if (path === '/issues/42') return issue;
    if (path === '/statuses/test-sha' && method === 'POST') return {};
    assert.fail(path);
  };
  const readLinks = async () => official;
  assert.equal(await verify(fake, { inputs: { pr_number: '17' } }, env, { readLinks }), true);
  assert.ok(calls.every((path) => !path.startsWith('/pulls?')));
  calls.length = 0;
  assert.equal(await verify(fake, { inputs: { pr_number: '' } }, env, { readLinks }), true);
  assert.ok(calls.some((path) => path.startsWith('/pulls?')));
  for (const unavailable of [
    request({ draft: true }), request({ state: 'closed' }), request({ base: { ...base, ref: 'feature' } }),
  ]) {
    const getPr = async (path) => { assert.equal(path, '/pulls/17'); return unavailable; };
    assert.equal(await verify(getPr, { inputs: { pr_number: '17' } }, env, {
      readLinks: () => assert.fail('Ineligible PR must not be checked'),
    }), false);
  }
  for (const pr_number of ['-17', '0', '17/../18', '9007199254740992']) {
    await assert.rejects(verify(() => assert.fail('No API calls expected'), { inputs: { pr_number } }, env), /Invalid PR number/);
  }
});

test('read-only validation cannot scan unrelated PRs or be invoked for an issue event', async () => {
  for (const event of [{}, { issue: { number: 42 } }, { pull_request: {}, number: '17' }, { pull_request: {}, number: -1 }]) {
    await assert.rejects(verify(() => assert.fail('No API calls expected'), event, {}, { publishStatus: false }),
      /requires a pull request event/);
  }
});

test('trusted manual and issue rechecks skip drafts without writing a failed status', async () => {
  const fake = async (path, method = 'GET') => {
    assert.equal(method, 'GET');
    if (path.startsWith('/pulls?')) return [request({ draft: true })];
    if (path === '/pulls/17') return request({ draft: true });
    assert.fail(`Unexpected request: ${path}`);
  };
  assert.equal(await verify(fake, { issue: { number: 42 } }, {}), true);
});

test('only the verified Dependabot identity in the same repository is exempt from the human template', () => {
  const bot = request({
    user: { id: 49699333, login: 'dependabot[bot]', type: 'Bot' },
    body: 'Bumps a dependency',
    head: { ref: 'dependabot/gradle/example-1.2.3', repo, sha: 'test-sha' },
  });
  assert.equal(validate(bot, undefined), null);
  for (const invalid of [
    { ...bot, user: { ...bot.user, id: 42 } },
    { ...bot, user: { ...bot.user, type: 'User' } },
    { ...bot, user: { ...bot.user, login: 'other[bot]' } },
    { ...bot, head: { ...bot.head, repo: { full_name: 'external/tring' } } },
    { ...bot, head: { ...bot.head, ref: 'feature/dependabot' } },
    { ...bot, draft: true },
  ]) assert.ok(validate(invalid, undefined));
});
