'use strict';

const fs = require('node:fs/promises');
const path = require('node:path');
const { randomUUID } = require('node:crypto');
const buildCollection = require('./patient-collection.cjs');

async function main() {
    if (Number(process.versions.node.split('.')[0]) < 22) {
        console.error('Node.js 22 or later is required.');
        return 1;
    }
    let newman;
    try {
        newman = require('../identity/node_modules/newman');
    } catch {
        console.error('Install Newman with npm ci --prefix tests/functional/identity --ignore-scripts.');
        return 1;
    }
    for (const key of Object.keys(process.env)) {
        if (/^(?:http|https|all|no)_proxy$/i.test(key)) delete process.env[key];
    }

    process.stdin.setEncoding('utf8');
    let stdin = '';
    for await (const chunk of process.stdin) stdin += chunk;
    const config = JSON.parse(stdin);
    const { identityUrl, patientUrl, adminPassword } = config;
    const localOrigin = /^http:\/\/127\.0\.0\.1:\d+$/;
    if (!localOrigin.test(identityUrl) || !localOrigin.test(patientUrl) || identityUrl === patientUrl ||
        typeof adminPassword !== 'string' || !/^[a-f0-9]{32}$/.test(adminPassword)) {
        console.error('Run the Patient suite through the disposable PowerShell fixture.');
        return 1;
    }

    const { collection, expected } = buildCollection();
    const values = {
        identityUrl, patientUrl, adminPassword, userPassword: randomUUID().replaceAll('-', ''),
        correlationId: randomUUID(), missingId: randomUUID()
    };
    const environment = {
        name: 'Disposable Patient functional fixture',
        values: Object.entries(values).map(([key, value]) => ({
            key, value, type: key.endsWith('Password') ? 'secret' : 'default', enabled: true
        }))
    };
    const invocation = await new Promise(resolve => {
        newman.run({
            collection, environment, iterationCount: 1, reporters: [], silent: true, bail: true,
            ignoreRedirects: true, timeoutRequest: 15000, timeoutScript: 5000, timeout: 180000
        }, (error, summary) => resolve({ error, summary }));
    });

    // Project only checked-in labels and status codes out of Newman's credential-bearing summary.
    const run = invocation.summary?.run;
    const requests = (run?.executions ?? []).map(execution => {
        const name = execution.item?.name;
        const labels = expected.get(name);
        return {
            request: labels ? name : 'Unrecognized request',
            status: Number.isInteger(execution.response?.code) ? execution.response.code : null,
            assertions: (execution.assertions ?? []).map(assertion => ({
                name: labels?.includes(assertion.assertion) ? assertion.assertion : 'Unrecognized assertion',
                passed: !assertion.error && !assertion.skipped
            }))
        };
    });
    const entries = [...expected];
    const expectedAssertions = entries.reduce((total, [, labels]) => total + labels.length, 0);
    const assertions = requests.flatMap(request => request.assertions);
    const failures = run?.failures?.length ?? 0;
    const runnerError = Boolean(invocation.error);
    const complete = requests.length === expected.size && run?.stats?.requests?.total === expected.size &&
        run?.stats?.assertions?.total === expectedAssertions &&
        requests.every((request, index) => {
            const [name, labels] = entries[index];
            return request.request === name && request.status !== null && request.assertions.length === labels.length &&
                request.assertions.every((assertion, assertionIndex) => assertion.name === labels[assertionIndex]);
        });
    const passedAssertions = assertions.filter(assertion => assertion.passed).length;
    const passed = complete && !runnerError && failures === 0 && passedAssertions === expectedAssertions;
    const report = {
        passed, expectedRequests: expected.size, executedRequests: requests.length,
        expectedAssertions, executedAssertions: assertions.length, passedAssertions, failures, runnerError, requests
    };
    const directory = path.resolve(__dirname, '../../../test-results/patient');
    await fs.mkdir(directory, { recursive: true });
    const file = path.join(directory, 'patient-' + randomUUID() + '.json');
    await fs.writeFile(file, JSON.stringify(report, null, 2) + '\n', { flag: 'wx' });
    console.log('Patient Newman: ' + passedAssertions + '/' + expectedAssertions + ' assertions passed across ' +
        requests.length + '/' + expected.size + ' requests. Failures: ' + failures + '.');
    console.log('Sanitized report: ' + file);
    return passed ? 0 : 1;
}

main().then(exitCode => {
    process.exitCode = exitCode;
}).catch(() => {
    console.error('Patient functional test execution failed before a sanitized report could be written.');
    process.exitCode = 1;
});
