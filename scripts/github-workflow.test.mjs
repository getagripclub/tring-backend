import assert from 'node:assert/strict';
import test from 'node:test';
import { chooseLabel, chooseMilestone, issueNumber, section, statusContext, triage, validate, verify } from './github-workflow.mjs';

const repo = { full_name: 'team/tring' };
const base = { ref: 'main', repo };
const issue = {
  state: 'open',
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
  assert.equal(issueNumber(body), 42);
});

test('normal PR requires exactly one same-repository issue reference', () => {
  for (const invalid of ['<!-- Closes #42 -->', 'Closes other/repo#42', 'Closes #42\nCloses #43', 'See #42']) {
    assert.ok(validate(request({ body: body.replace('Closes #42', invalid) }), issue));
  }
  for (const invalid of [undefined, { ...issue, state: 'closed' }, { ...issue, pull_request: {} }]) {
    assert.ok(validate(request(), invalid));
  }
});

test('CP text and ordering must match, with all checked and meaningful evidence per CP', () => {
  assert.equal(validate(request(), issue), null);
  for (const changed of [
    body.replace('데이터가 유지된다.', '문구 변경'),
    body.replace('- [X] CP-2', '- [ ] CP-2'),
    body.replace('gradlew test 성공 확인.', 'TODO'),
    body.replace('gradlew test 성공 확인.', '<결과를 적으세요>'),
    body.replace('- CP-2: gradlew test 성공 확인.', '<!-- - CP-2: 실제 여부 알 수 없음 -->'),
    body.replace('- [x] CP-1: 데이터가 유지된다.\n- [X] CP-2: 테스트 통과', '- [x] CP-2: 테스트 통과\n- [x] CP-1: 데이터가 유지된다.'),
  ]) assert.ok(validate(request({ body: changed }), issue));
  assert.ok(validate(request(), { ...issue, body: issue.body.replace('CP-2:', 'CP-1:') }));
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

test('publish PR policy on the actual head SHA, not the base commit', async () => {
  const writes = [];
  const fake = async (path, method = 'GET', data) => {
    if (path === '/pulls/17') return request();
    if (path === '/issues/42') return issue;
    if (method === 'POST') writes.push([path, data.state, data.context]);
    return {};
  };
  await verify(fake, { pull_request: {}, number: 17 }, {
    GITHUB_SERVER_URL: 'https://github.com', GITHUB_REPOSITORY: 'team/tring', GITHUB_RUN_ID: '1',
  });
  assert.deepEqual(writes, [
    ['/statuses/test-sha', 'pending', statusContext],
    ['/statuses/test-sha', 'success', statusContext],
  ]);
});

test('recheck the linked PR when the issue closes and publish failure', async () => {
  const writes = [];
  const fake = async (path, method = 'GET', data) => {
    if (path.startsWith('/pulls?')) return [request(), request({ number: 18, body: body.replace('Closes #42', 'Closes #43') })];
    if (path === '/pulls/17') return request();
    if (path === '/issues/42') return { ...issue, state: 'closed' };
    if (path.startsWith('/statuses/') && method === 'POST') { writes.push(data.state); return {}; }
    assert.fail(`Unexpected request: ${path}`);
  };
  assert.equal(await verify(fake, { issue: { number: 42 } }, {
    GITHUB_SERVER_URL: 'https://github.com', GITHUB_REPOSITORY: 'team/tring', GITHUB_RUN_ID: '1',
  }), false);
  assert.deepEqual(writes, ['pending', 'failure']);
});

test('ordinary PR checks use GET only and return native job success or failure', async () => {
  for (const [pr, linkedIssue, expected] of [
    [request(), issue, true],
    [request({ body: body.replace('Closes #42', 'See #42') }), undefined, false],
    [request(), { ...issue, state: 'closed' }, false],
    [request({ draft: true }), undefined, true],
  ]) {
    const calls = [];
    const fake = async (path, method = 'GET') => {
      calls.push([path, method]);
      assert.equal(method, 'GET');
      if (path === '/pulls/17') return pr;
      if (path === '/issues/42') return linkedIssue;
      assert.fail(`Unexpected request: ${path}`);
    };
    assert.equal(await verify(fake, { pull_request: {}, number: 17 }, {}, { publishStatus: false }), expected);
    assert.ok(calls.length >= 1);
    assert.ok(calls.every(([, method]) => method === 'GET'));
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
