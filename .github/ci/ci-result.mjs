import { pathToFileURL } from 'node:url';

export function ciFailures({ governance, changes, scan, service, terraform, hasServices, runTerraform }) {
  const expected = [
    ['Branch policy and production approval', governance, 'success'],
    ['Change detection', changes, 'success'],
    ['Secret scan', scan, 'success'],
    ['Service validation', service, hasServices === 'true' ? 'success' : 'skipped'],
    ['Terraform validation', terraform, runTerraform === 'true' ? 'success' : 'skipped'],
  ];
  const failures = expected.filter(([, actual, required]) => actual !== required)
    .map(([check, actual, required]) => `${check}: expected ${required}, got ${actual || 'no result'}.`);
  if (![hasServices, runTerraform].every(flag => flag === 'true' || flag === 'false')) {
    failures.push('Change detection did not report which validations were required.');
  }
  return failures;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const env = process.env;
  const failures = ciFailures({
    governance: env.GOVERNANCE_RESULT, changes: env.CHANGE_RESULT, scan: env.SCAN_RESULT,
    service: env.SERVICE_RESULT, terraform: env.TERRAFORM_RESULT,
    hasServices: env.HAS_SERVICES, runTerraform: env.RUN_TERRAFORM,
  });
  if (failures.length) {
    console.error(failures.join('\n'));
    process.exitCode = 1;
  }
}
