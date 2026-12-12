
'use strict';

const fs = require('node:fs/promises');
const path = require('node:path');
const { randomUUID } = require('node:crypto');

const localFolders = ['Health and readiness', 'Local authentication', 'User management and RBAC',
    'Session lifecycle', 'Observability'];
const liveFolders = ['Health and readiness', 'Local authentication', 'Active Directory authentication',
    'Observability'];

function loopbackUrl(value) {
    if (typeof value !== 'string' ||
        !/^https?:\/\/(?:localhost|127\.0\.0\.1|\[::1\])(?::[0-9]+)?$/.test(value)) {
        throw new Error('Target must be a loopback HTTP or HTTPS origin.');
    }
    return new URL(value);
}

async function preflight(baseUrl) {
    try {
        const response = await fetch(new URL('/actuator/health', loopbackUrl(baseUrl)),
            { redirect: 'error', signal: AbortSignal.timeout(5000) });
        return response.status === 200 && (await response.json()).status === 'UP';
    } catch {
        return false;
    }
}

function assertionNames(events) {
    return events.filter(event => event.listen === 'test')
        .flatMap(event => Array.from(event.script.exec.join('\n').matchAll(/pm\.test\("([^"]+)"/g),
            match => match[1]));
}

function sanitizedResults(summary, expected) {
    return (summary.run?.executions ?? []).flatMap(execution => {
        const name = execution.item?.name;
        if (!expected.has(name)) {
            return [];
        }
        const labels = expected.get(name);
        const httpStatus = execution.response?.code;
        return [{
            request: name,
            status: Number.isInteger(httpStatus) ? httpStatus : null,
            assertions: (execution.assertions ?? []).map(assertion => ({
                name: labels.includes(assertion.assertion) ? assertion.assertion : 'Unrecognized assertion',
                passed: !assertion.error && !assertion.skipped
            }))
        }];
    });
}

async function execute(newman, config) {
    const { mode, baseUrl, adminUsername, adAppUsername, adDirectoryAccount, confirmDisposable, reportDirectory } =
        config;
    if (confirmDisposable !== true || !['Local', 'LiveAD'].includes(mode)) {
        throw new Error('Disposable target confirmation is required.');
    }
    loopbackUrl(baseUrl);
    if (typeof config.adminPassword !== 'string' || !config.adminPassword.trim() ||
        (mode === 'LiveAD' && (typeof config.adPassword !== 'string' || !config.adPassword.trim()))) {
        throw new Error('The selected mode requires credentials.');
    }

    const collection = require('./collections/identity.postman_collection.json');
    const environment = require('./environments/disposable.postman_environment.json');
    if (mode === 'Local' && process.env.IDENTITY_PR_EVIDENCE === 'true') {
        const session = collection.item.find(group => group.name === 'Session lifecycle');
        const refresh = session?.item.findIndex(item => item.name === 'Rotate the refresh token');
        if (refresh === undefined || refresh < 0) {
            throw new Error('The Identity refresh scenario is missing.');
        }
        const renewedJwt = require('./collections/identity-pr-renewed-jwt.postman_item.json');
        session.item.splice(refresh + 1, 0, renewedJwt);
    }
    const folder = mode === 'LiveAD' ? liveFolders : localFolders;
    const selected = collection.item.filter(item => folder.includes(item.name));
    if (selected.length !== folder.length) {
        throw new Error('A selected folder is missing.');
    }
    const shared = assertionNames(collection.event);
    const expected = new Map(selected.flatMap(group => group.item.map(item => [
        item.name, [...shared, ...assertionNames(item.event)]
    ])));
    const expectedAssertions = Array.from(expected.values()).reduce((count, names) => count + names.length, 0);
    const overrides = {
        baseUrl, adminUsername, adAppUsername, adDirectoryAccount, allowDisposableWrites: 'true',
        runMode: mode, adminPassword: config.adminPassword, adPassword: config.adPassword
    };
    environment.values = environment.values.map(variable => ({
        ...variable, value: overrides[variable.key] ?? variable.value
    }));
    delete config.adminPassword;
    delete config.adPassword;
    delete overrides.adminPassword;
    delete overrides.adPassword;

    const invocation = await new Promise(resolve => {
        newman.run({
            collection,
            environment,
            folder,
            iterationCount: 1,
            reporters: [],
            silent: true,
            bail: true,
            ignoreRedirects: true,
            timeoutRequest: 30000,
            timeoutScript: 5000,
            timeout: 180000
        }, (error, summary) => resolve({ error, summary }));
    });
    environment.values.filter(variable => variable.type === 'secret').forEach(variable => {
        variable.value = '';
    });
    const summary = invocation.summary ?? {};
    const requests = sanitizedResults(summary, expected);
    const stats = summary.run?.stats ?? {};
    const assertions = requests.flatMap(request => request.assertions);
    const failures = summary.run?.failures?.length ?? 0;
    const complete = requests.length === expected.size && new Set(requests.map(request => request.request)).size === expected.size &&
        requests.every(request => request.status !== null &&
            request.assertions.length === expected.get(request.request).length &&
            expected.get(request.request).every(label => request.assertions.some(assertion => assertion.name === label))) &&
        stats.assertions?.total === expectedAssertions;
    const passed = !invocation.error && complete && failures === 0 && assertions.every(assertion => assertion.passed);
    const report = {
        mode, passed, executedRequests: requests.length, expectedRequests: expected.size,
        executedAssertions: assertions.length, expectedAssertions,
        passedAssertions: assertions.filter(assertion => assertion.passed).length,
        failures, runnerError: Boolean(invocation.error), requests
    };
    await fs.mkdir(reportDirectory, { recursive: true });
    const filename = path.join(reportDirectory, 'identity-' + mode.toLowerCase() + '-' + randomUUID() + '.json');
    await fs.writeFile(filename, JSON.stringify(report, null, 2) + '\n', { flag: 'wx' });
    console.log(mode + ': ' + report.passedAssertions + '/' + expectedAssertions + ' assertions passed across ' +
        report.executedRequests + '/' + expected.size + ' requests.');
    console.log('Sanitized report: ' + filename);
    return passed ? 0 : 1;
}

async function main() {
    if (Number(process.versions.node.split('.')[0]) < 22) {
        console.error('Node.js 22 or later is required.');
        return 1;
    }
    // The runner only contacts a loopback origin. Avoid forwarding credentials through ambient proxies.
    for (const key of Object.keys(process.env)) {
        if (/^(?:http|https|all|no)_proxy$/i.test(key)) {
            delete process.env[key];
        }
    }
    let newman;
    try {
        newman = require('newman');
    } catch {
        console.error('Install the repository-local dependency with npm ci --prefix tests/functional/identity.');
        return 1;
    }
    if (process.argv[2] === '--check') {
        if (!await preflight(process.argv[3])) {
            console.error('Identity Service is unavailable or unhealthy at the loopback URL.');
            return 1;
        }
        return 0;
    }

    let input = '';
    process.stdin.setEncoding('utf8');
    for await (const part of process.stdin) {
        input += part;
    }
    const config = JSON.parse(input);
    input = '';
    if (!await preflight(config.baseUrl)) {
        console.error('Identity Service is unavailable or unhealthy at the loopback URL.');
        return 1;
    }
    return execute(newman, config);
}

main().then(code => { process.exitCode = code; }).catch(() => {
    console.error('Identity functional test runner failed. Check the target, local dependencies, and report directory.');
    process.exitCode = 1;
});
