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
