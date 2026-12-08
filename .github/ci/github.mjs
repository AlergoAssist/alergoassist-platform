import { pathToFileURL } from 'node:url';

export function githubApi(env = process.env) {
  const { GITHUB_API_URL: base, GITHUB_REPOSITORY: repository, GH_TOKEN: token } = env;
  if (!base || !/^[\w.-]+\/[\w.-]+$/.test(repository ?? '') || !token) {
    throw new Error('GitHub API context is unavailable.');
  }
  return async path => {
    const response = await fetch(`${base}/repos/${repository}/${path}`, {
      redirect: 'error',
      headers: {
        Accept: 'application/vnd.github+json',
        Authorization: `Bearer ${token}`,
        'X-GitHub-Api-Version': '2022-11-28',
      },
      signal: AbortSignal.timeout(15_000),
    });
    if (!response.ok) throw new Error(`GitHub API request failed (HTTP ${response.status}).`);
    return response.json();
  };
}

export async function githubPages(api, path) {
  const results = [];
  for (let page = 1; page <= 20; page++) {
    const records = await api(`${path}?per_page=100&page=${page}`);
    if (!Array.isArray(records)) throw new Error('Invalid GitHub list response.');
    results.push(...records);
    if (records.length < 100) return results;
  }
  throw new Error('GitHub list exceeds the audit limit.');
}
export async function requireQaEnvironment(api, name, ref) {
  if (ref !== 'refs/heads/qa' || !['qa-pages', 'qa-shared', 'qa-aws'].includes(name)) {
    throw new Error('Deliver only from the QA branch and its approved environments.');
  }
  const path = `environments/${name}`;
  const [environment, rules] = await Promise.all([api(path), api(`${path}/deployment-branch-policies?per_page=2`)]);
  const policy = environment.deployment_branch_policy;
  if (policy?.custom_branch_policies !== true || policy.protected_branches !== false || rules.total_count !== 1 ||
      rules.branch_policies?.length !== 1 || rules.branch_policies[0].name !== 'qa' || rules.branch_policies[0].type !== 'branch') {
    throw new Error('The deployment environment must allow only the QA branch.');
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    await requireQaEnvironment(githubApi(), process.argv[2], process.env.GITHUB_REF);
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
