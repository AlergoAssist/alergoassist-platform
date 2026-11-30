'use strict';

const patients = '/api/v1/patients';
const patient = patients + '/{{patientId}}';
const assignment = patient + '/assignment';
const history = patient + '/assignments';
const basic = ['id', 'firstName', 'lastName', 'birthDate', 'sex', 'status', 'doctorId'];
const clinical = [...basic, 'documentType', 'documentNumber', 'email', 'phone',
    'emergencyContactName', 'emergencyContactPhone', 'guardianName', 'guardianPhone'];
const administrative = [...clinical, 'address', 'version', 'createdAt', 'updatedAt', 'createdBy', 'updatedBy'];
const adult = {
    documentType: 'PASSPORT', documentNumber: 'SYNTHETIC-ALPHA', firstName: 'Fixture', lastName: 'Alpha',
    birthDate: '1988-06-12', sex: 'UNKNOWN', email: 'patient-alpha@example.test', phone: '+15550101001',
    address: '1 Synthetic Street', emergencyContactName: 'Fixture Contact', emergencyContactPhone: '+15550101002',
    guardianName: 'Fixture Guardian', guardianPhone: '+15550101003'
};
const updated = { ...adult, email: 'patient-alpha-updated@example.test', lastName: 'Alpine' };
const assignmentBody = (doctorId, version = '{{version}}', reason = null) => ({
    doctorId: '{{' + doctorId + '}}', version, reason
});
const statusBody = (status, reason, version = '{{version}}') => ({ status, reason, version });
const check = (label, expression) => [label, expression];
const projection = (fields, target = 'data') => check('Exact role projection',
    'hasKeys(' + target + ', ' + JSON.stringify(fields) + ')');
const stale = 'Patient version is stale.';
const ineligible = 'Doctor is not eligible for assignment.';
const duplicate = 'A patient already uses this document.';
const hidden = 'Patient not found.';

module.exports = function buildCollection() {
    const groups = [];
    const expected = new Map();
    let items;
    function group(name) {
        items = [];
        groups.push({ name, item: items });
    }

    function request(name, method, route, status, options = {}) {
        const { service = 'patient', token = 'assistantToken', body, correlation, checks = [], save = {} } = options;
        const header = [];
        if (token) header.push({ key: 'Authorization', value: 'Bearer {{' + token + '}}' });
        if (body) header.push({ key: 'Content-Type', value: 'application/json' });
        if (service === 'identity' && route.endsWith('/login')) {
            header.push({ key: 'X-Identity-Client', value: 'native' });
        }
        if (correlation) header.push({ key: 'X-Correlation-ID', value: correlation });

        const assertions = [check('HTTP ' + status, 'pm.response.code === ' + status)];
        if (service === 'patient') {
            assertions.push(check('Response correlation ID is a UUID', 'uuid.test(cid)'));
            if (status >= 400) {
                assertions.push(check('Problem Details media type', 'mediaType === "application/problem+json"'),
                    check('Problem Details fields match the response',
                        'data.status === pm.response.code && data.type === "about:blank" && ' +
                        'typeof data.title === "string" && data.title.length > 0 && ' +
                        'typeof data.detail === "string" && data.detail.length > 0 && ' +
                        'data.correlationId === cid && data.instance === "urn:uuid:" + cid'));
            } else {
                assertions.push(check('JSON media type', 'mediaType === "application/json"'));
            }
        }
        assertions.push(...checks);
        if (expected.has(name)) throw new Error('Duplicate request name.');
        expected.set(name, assertions.map(([label]) => label));
        const exec = [
            'const data = pm.response.json();',
            'const get = (key) => pm.variables.get(key);',
            'const cid = pm.response.headers.get("X-Correlation-ID");',
            'const mediaType = (pm.response.headers.get("Content-Type") || "").split(";")[0];',
            'const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;',
            'const hasKeys = (value, keys) => JSON.stringify(Object.keys(value).sort()) === JSON.stringify(keys.slice().sort());',
            ...assertions.map(([label, expression]) =>
                'pm.test(' + JSON.stringify(label) + ', () => pm.expect(Boolean(' + expression + ')).to.equal(true));'),
            ...Object.entries(save).map(([key, expression]) =>
                'pm.variables.set(' + JSON.stringify(key) + ', ' + expression + ');')
        ];
        const url = '{{' + service + 'Url}}' + route;
        items.push({
            name,
            request: { method, header, url, ...(body && {
                body: { mode: 'raw', raw: JSON.stringify(body).replace(/"({{(?:initialVersion|version)}})"/g, '$1') }
            }) },
            event: [{
                listen: 'test',
                script: { type: 'text/javascript', exec: ['(() => {', ...exec.map(line => '    ' + line), '})();'] }
            }]
        });
    }

    function reject(name, method, route, status, options = {}) {
        const { detail, checks = [], ...rest } = options;
        request(name, method, route, status, {
            ...rest, checks: [...checks, ...(detail ? [
                check('Expected rejection detail', 'data.detail === ' + JSON.stringify(detail))
            ] : [])]
        });
    }

    function login(account) {
        request('Sign in as ' + account, 'POST', '/api/v1/auth/login', 200, {
            service: 'identity', token: null,
            body: {
                username: account === 'admin' ? 'validation-admin' : 'patient-ft-' + account,
                password: account === 'admin' ? '{{adminPassword}}' : '{{userPassword}}'
            },
            checks: [check('Identity returned an access JWT', '/^[\\w-]+(?:\\.[\\w-]+){2}$/.test(data.accessToken)')],
            save: { [account + 'Token']: 'data.accessToken' }
        });
    }

    group('Identity fixtures');
    login('admin');
    for (const [account, role] of [
        ['assistant', 'ASSISTANT'], ['doctor1', 'DOCTOR'], ['doctor2', 'DOCTOR'],
        ['nurse', 'NURSE'], ['inactive', 'DOCTOR']
    ]) {
        request('Provision ' + account, 'POST', '/api/v1/users', 201, {
            service: 'identity', token: 'adminToken',
            body: {
                firstName: 'Fixture', lastName: account, username: 'patient-ft-' + account,
                email: 'patient-ft-' + account + '@example.test', password: '{{userPassword}}', roles: [role]
            },
            checks: [check('Expected active local user and role',
                'uuid.test(data.id) && data.status === "ACTIVE" && data.authProvider === "LOCAL" && ' +
                'data.roles.length === 1 && data.roles[0] === ' + JSON.stringify(role))],
            save: { [account + 'Id']: 'data.id' }
        });
        if (account !== 'inactive') login(account);
    }
    request('Deactivate the ineligible doctor fixture', 'PATCH', '/api/v1/users/{{inactiveId}}/status', 200, {
        service: 'identity', token: 'adminToken', body: { status: 'INACTIVE' },
        checks: [check('Fixture is an inactive doctor',
            'data.id === get("inactiveId") && data.status === "INACTIVE" && data.roles.includes("DOCTOR")')]
    });

    group('Registration, search and update');
    request('Register an adult patient', 'POST', patients, 201, {
        body: adult, correlation: '{{correlationId}}',
        checks: [projection(administrative),
            check('New patient is active and unassigned',
                'uuid.test(data.id) && data.status === "ACTIVE" && data.doctorId === null && ' +
                'data.documentNumber === "' + adult.documentNumber + '" && data.createdBy === get("assistantId") && ' +
                'Number.isInteger(data.version) && data.version >= 0'),
            check('Location identifies the created patient',
                'pm.response.headers.get("Location") === "' + patients + '/" + data.id'),
            check('Valid correlation ID is preserved', 'cid === get("correlationId")')],
        save: { patientId: 'data.id', initialVersion: 'data.version', version: 'data.version' }
    });
    const minor = {
        ...adult, documentNumber: 'SYNTHETIC-BETA', lastName: 'Beta',
        birthDate: (new Date().getUTCFullYear() - 10) + '-01-01'
    };
    request('Register a minor with guardian details', 'POST', patients, 201, {
        body: minor, checks: [check('Guardian details are persisted',
            'data.guardianName === "Fixture Guardian" && data.guardianPhone === "+15550101003"')],
        save: { secondId: 'data.id' }
    });
    reject('Reject a minor without guardian details', 'POST', patients, 400, {
        body: { ...minor, documentNumber: 'SYNTHETIC-GAMMA', guardianName: null, guardianPhone: null }
    });
    reject('Reject an unknown request field', 'POST', patients, 400, {
        body: { ...adult, unexpected: true }, detail: 'Request body is invalid.'
    });
    reject('Reject a duplicate registration', 'POST', patients, 409, { body: adult, detail: duplicate });
    request('Search by name and page as an assistant', 'GET', patients + '?search=fixture&status=ACTIVE&size=1&sort=lastName,desc', 200, {
        checks: [check('Counts and sort match both registered patients',
            'data.page === 0 && data.size === 1 && data.totalElements === 2 && data.totalPages === 2 && ' +
            'data.content.length === 1 && data.content[0].id === get("secondId")'),
            projection(administrative, 'data.content[0]')]
    });
    request('Read the second search page', 'GET', patients + '?search=fixture&status=ACTIVE&size=1&page=1&sort=lastName,desc', 200, {
        checks: [check('Second page returns the adult patient',
            'data.page === 1 && data.totalElements === 2 && data.content.length === 1 && data.content[0].id === get("patientId")')]
    });
    request('Find only the patient whose name matches', 'GET', patients + '?search=alp', 200, {
        checks: [check('Only the adult patient is counted',
            'data.totalElements === 1 && data.content.length === 1 && data.content[0].id === get("patientId")')]
    });
    reject('Reject an oversized page', 'GET', patients + '?size=101', 400, {
        correlation: 'invalid-correlation-id',
        checks: [check('Malformed correlation ID is replaced', 'cid !== "invalid-correlation-id"')]
    });
    request('Retrieve demographics as an assistant', 'GET', patient, 200, {
        checks: [projection(administrative), check('Stored document and address are visible',
            'data.id === get("patientId") && data.documentNumber === "SYNTHETIC-ALPHA" && data.address === "1 Synthetic Street"')]
    });
    request('Replace patient demographics', 'PUT', patient, 200, {
        body: { ...updated, version: '{{version}}' },
        checks: [projection(administrative), check('Demographics and optimistic version change',
            'data.id === get("patientId") && data.version === Number(get("version")) + 1 && ' +
            'data.email === "patient-alpha-updated@example.test" && data.lastName === "Alpine"')],
        save: { version: 'data.version' }
    });
    reject('Reject a stale demographic update', 'PUT', patient, 409, {
        body: { ...adult, version: '{{initialVersion}}' }, detail: stale
    });
    reject('Reject a demographic update with a duplicate document', 'PUT', patient, 409, {
        body: { ...updated, documentNumber: minor.documentNumber, version: '{{version}}' }, detail: duplicate
    });

    group('Authorization and privacy');
    reject('Require an access token', 'GET', patient, 401, {
        token: null, correlation: '{{correlationId}}',
        checks: [check('Bearer challenge and supplied correlation survive authentication failure',
            'pm.response.headers.get("WWW-Authenticate").startsWith("Bearer") && cid === get("correlationId")')]
    });
    reject('Deny administrator listing', 'GET', patients, 403, { token: 'adminToken' });
    reject('Deny administrator registration', 'POST', patients, 403, { token: 'adminToken', body: adult });
    reject('Deny physician update', 'PUT', patient, 403, {
        token: 'doctor1Token', body: { ...updated, version: '{{version}}' }
    });
    reject('Deny nurse status change', 'PATCH', patient + '/status', 403, {
        token: 'nurseToken', body: statusBody('INACTIVE', 'Fixture deactivation')
    });
    reject('Deny nurse assignment', 'PUT', assignment, 403, {
        token: 'nurseToken', body: assignmentBody('doctor1Id')
    });
    reject('Deny nurse assignment history', 'GET', history, 403, { token: 'nurseToken' });
    reject('Deny physician use of the administrative doctor filter', 'GET', patients + '?doctorId={{doctor1Id}}', 403, {
        token: 'doctor1Token'
    });
    reject('Hide an unassigned patient from a doctor', 'GET', patient, 404, { token: 'doctor1Token', detail: hidden });
    request('Retrieve a privacy-limited patient as a nurse', 'GET', patient, 200, {
        token: 'nurseToken', checks: [projection(basic), check('Basic patient identity matches the fixture',
            'data.id === get("patientId") && data.lastName === "Alpine" && data.doctorId === null')]
    });
    request('List privacy-limited patients as a nurse', 'GET', patients, 200, {
        token: 'nurseToken', checks: [check('Every item uses the basic projection',
            'data.totalElements === 2 && data.content.length === 2 && data.content.every(row => hasKeys(row, ' +
            JSON.stringify(basic) + '))')]
    });

    group('Assignment and doctor scope');
    for (const [name, id] of [
        ['Reject an inactive doctor', 'inactiveId'], ['Reject an active non-doctor', 'nurseId'],
        ['Reject a doctor missing from Identity verification', 'missingId']
    ]) {
        reject(name, 'PUT', assignment, 422, { body: assignmentBody(id), detail: ineligible });
    }
    request('Confirm rejected assignments leave no history', 'GET', history, 200, {
        checks: [check('Assignment history is empty', 'data.totalElements === 0 && data.content.length === 0')]
    });
    request('Assign the first doctor', 'PUT', assignment, 200, {
        body: assignmentBody('doctor1Id'),
        checks: [check('Active assignment is attributed to the assistant and increments version',
            'uuid.test(data.assignment.id) && data.assignment.doctorId === get("doctor1Id") && ' +
            'data.assignment.assignedBy === get("assistantId") && data.assignment.active === true && ' +
            'data.assignment.endedAt === null && data.version === Number(get("version")) + 1')],
        save: { firstAssignment: 'JSON.stringify(data.assignment)', version: 'data.version' }
    });
    request('Repeat the same doctor assignment with a stale version', 'PUT', assignment, 200, {
        body: assignmentBody('doctor1Id', '{{initialVersion}}'),
        checks: [check('Assignment and version are unchanged',
            'JSON.stringify(data.assignment) === get("firstAssignment") && data.version === Number(get("version"))')]
    });
    request('Confirm the same-doctor retry adds no history', 'GET', history, 200, {
        checks: [check('Only the original assignment exists',
            'data.totalElements === 1 && data.content.length === 1 && JSON.stringify(data.content[0]) === get("firstAssignment")')]
    });
    request('Read an assigned patient as their doctor', 'GET', patient, 200, {
        token: 'doctor1Token', checks: [projection(clinical), check('Clinical details are visible for the assigned patient',
            'data.id === get("patientId") && data.doctorId === get("doctor1Id") && ' +
            'data.email === "patient-alpha-updated@example.test" && data.documentNumber === "SYNTHETIC-ALPHA"')]
    });
    request('List assigned patients with doctor-scoped counts', 'GET', patients, 200, {
        token: 'doctor1Token', checks: [check('Only the assigned patient contributes to the list and counts',
            'data.totalElements === 1 && data.totalPages === 1 && data.content.length === 1 && data.content[0].id === get("patientId")'),
            projection(clinical, 'data.content[0]')]
    });
    reject('Hide an assigned patient from the other doctor', 'GET', patient, 404, {
        token: 'doctor2Token', detail: hidden
    });
    request('Return empty results and counts to a doctor without assignments', 'GET', patients, 200, {
        token: 'doctor2Token', checks: [check('Other doctor sees no patients or pagination totals',
            'data.totalElements === 0 && data.totalPages === 0 && data.content.length === 0')]
    });
    reject('Require a current version for a genuine reassignment', 'PUT', assignment, 409, {
        body: assignmentBody('doctor2Id', '{{initialVersion}}', 'Fixture coverage'), detail: stale
    });
    reject('Require a reason for reassignment', 'PUT', assignment, 400, {
        body: assignmentBody('doctor2Id'), detail: 'A reason is required for reassignment.'
    });
    request('Reassign to the second doctor', 'PUT', assignment, 200, {
        body: assignmentBody('doctor2Id', '{{version}}', 'Fixture coverage'),
        checks: [check('Reassignment creates a new active row and increments version',
            'uuid.test(data.assignment.id) && data.assignment.id !== JSON.parse(get("firstAssignment")).id && ' +
            'data.assignment.active === true && data.assignment.doctorId === get("doctor2Id") && ' +
            'data.assignment.assignmentReason === "Fixture coverage" && data.version === Number(get("version")) + 1')],
        save: { secondAssignmentId: 'data.assignment.id', version: 'data.version' }
    });
    reject('Remove former doctor access after reassignment', 'GET', patient, 404, {
        token: 'doctor1Token', detail: hidden
    });
    request('Grant the new doctor access after reassignment', 'GET', patient, 200, {
        token: 'doctor2Token', checks: [projection(clinical),
            check('New assignment is visible', 'data.id === get("patientId") && data.doctorId === get("doctor2Id")')]
    });
    request('Filter patients by assigned doctor as an assistant', 'GET', patients + '?doctorId={{doctor2Id}}', 200, {
        checks: [check('Only the reassigned patient matches',
            'data.totalElements === 1 && data.content.length === 1 && data.content[0].id === get("patientId")')]
    });
    request('Read the latest assignment history page', 'GET', history + '?size=1', 200, {
        checks: [check('Newest active assignment appears first with correct page counts',
            'data.page === 0 && data.size === 1 && data.totalElements === 2 && data.totalPages === 2 && ' +
            'data.content.length === 1 && data.content[0].id === get("secondAssignmentId") && data.content[0].active === true')]
    });
    request('Read the closed assignment history page', 'GET', history + '?page=1&size=1', 200, {
        checks: [check('Original assignment records the assistant, closure time and reason',
            'data.page === 1 && data.totalElements === 2 && data.content.length === 1 && ' +
            'data.content[0].id === JSON.parse(get("firstAssignment")).id && data.content[0].active === false && ' +
            'data.content[0].endedBy === get("assistantId") && data.content[0].endReason === "Fixture coverage" && ' +
            'Number.isFinite(Date.parse(data.content[0].endedAt))')]
    });

    group('Patient status and assignment closure');
    reject('Reject a stale status update', 'PATCH', patient + '/status', 409, {
        body: statusBody('INACTIVE', 'Fixture deactivation', '{{initialVersion}}'), detail: stale
    });
    request('Deactivate the patient', 'PATCH', patient + '/status', 200, {
        body: statusBody('INACTIVE', 'Fixture deactivation'),
        checks: [check('Deactivation increments the version and removes the current doctor',
            'data.status === "INACTIVE" && data.doctorId === null && data.version === Number(get("version")) + 1')],
        save: { version: 'data.version', deactivatedAt: 'data.updatedAt' }
    });
    request('Verify deactivation closed the assignment', 'GET', history, 200, {
        checks: [check('Both rows are closed and the last closure matches the status change',
            'data.totalElements === 2 && data.content.length === 2 && data.content.every(row => row.active === false) && ' +
            'data.content[0].id === get("secondAssignmentId") && data.content[0].endedBy === get("assistantId") && ' +
            'data.content[0].endedAt === get("deactivatedAt") && data.content[0].endReason === "Fixture deactivation"')]
    });
    reject('Reject assignment while the patient is inactive', 'PUT', assignment, 409, {
        body: assignmentBody('doctor1Id'), detail: 'Patient must be active for assignment.'
    });
    request('Find the deactivated patient by status', 'GET', patients + '?status=INACTIVE', 200, {
        checks: [check('Only the deactivated patient is returned',
            'data.totalElements === 1 && data.content.length === 1 && data.content[0].id === get("patientId")')]
    });
    request('Reactivate the patient without restoring old assignments', 'PATCH', patient + '/status', 200, {
        body: statusBody('ACTIVE', 'Fixture reactivation'),
        checks: [check('Patient is active, unassigned and at a new version',
            'data.status === "ACTIVE" && data.doctorId === null && data.version === Number(get("version")) + 1')]
    });

    return {
        expected,
        collection: {
            info: {
                name: 'AlergoAssist Patient Service functional tests',
                schema: 'https://schema.getpostman.com/json/collection/v2.1.0/collection.json'
            },
            item: groups
        }
    };
};
