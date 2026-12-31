import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { execFileSync, spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import { detectComponents, validateCatalog, validationMatrix } from './qa-service-catalog.mjs'

const catalog = validateCatalog(JSON.parse(readFileSync('.github/qa-services.json', 'utf8')))
const catalogPath = fileURLToPath(new URL('../../.github/qa-services.json', import.meta.url))
const detectorPath = fileURLToPath(new URL('./qa-service-catalog.mjs', import.meta.url))

test('service source changes deploy only the affected backend service', () => {
  assert.deepEqual(detectComponents(['backend/services/identity-service/src/main/App.java'], catalog), {
    services: ['identity'], runtimeServices: [], frontend: false, infrastructure: false,
  })
})

test('shared Maven configuration rebuilds every backend service', () => {
  assert.deepEqual(detectComponents(['backend/pom.xml'], catalog).services, ['appointment', 'consultation', 'identity', 'notification', 'patient'])
})

test('shared workspace configuration rebuilds every service and frontend', () => {
  assert.deepEqual(detectComponents(['package-lock.json'], catalog), {
    services: ['appointment', 'consultation', 'identity', 'notification', 'patient'], runtimeServices: [], frontend: true, infrastructure: false,
  })
})

test('Appointment is selected for CI and QA deployment', () => {
  assert.deepEqual(validationMatrix(catalog).find((service) => service.service === 'appointment'), {
    service: 'appointment', module: 'appointment-service',
    dockerfile: 'backend/services/appointment-service/Dockerfile',
    functionalSuite: 'none', functionalPrerequisites: ['identity-service', 'patient-service'],
  })
  assert.deepEqual(detectComponents(['backend/services/appointment-service/src/main/App.java'], catalog).services, ['appointment'])
  assert.deepEqual(catalog.services.map((service) => service.key), ['identity', 'patient', 'appointment', 'consultation', 'notification'])
})

test('Consultation is selected for CI and is deployable when explicitly selected', () => {
  const consultation = catalog.services.find((service) => service.key === 'consultation')
  assert.equal(consultation.deployable, true)
  assert.deepEqual(detectComponents(['backend/services/consultation-service/src/main/App.java'], catalog).services, ['consultation'])
})

test('catalog rejects a non-boolean deployment flag', () => {
  const invalid = {
    ...catalog,
    services: catalog.services.map((service) => service.key === 'consultation'
      ? { ...service, deployable: 'false' }
      : service),
  }
  assert.throws(() => validateCatalog(invalid), /deployable flag/)
})

test('catalog rejects a missing functional prerequisites array', () => {
  const invalid = {
    ...catalog,
    services: catalog.services.map((service) => service.key === 'consultation'
      ? { ...service, functionalPrerequisites: null }
      : service),
  }
  assert.throws(() => validateCatalog(invalid), /functional prerequisites/)
})

test('catalog rejects an unknown functional prerequisite', () => {
  const invalid = {
    ...catalog,
    services: catalog.services.map((service) => service.key === 'consultation'
      ? { ...service, functionalPrerequisites: ['unknown-service'] }
      : service),
  }
  assert.throws(() => validateCatalog(invalid), /Unknown functional prerequisite/)
})

test('frontend and Terraform changes are detected independently', () => {
  assert.deepEqual(detectComponents(['frontend/src/main.tsx', 'infrastructure/terraform/environments/qa/main.tf'], catalog), {
    services: [], runtimeServices: ['appointment', 'consultation', 'identity', 'notification', 'patient'], frontend: true, infrastructure: true,
  })
})

test('runtime Terraform changes deploy every active service while preserving the smaller image build set', () => {
  const detected = detectComponents([
    'infrastructure/terraform/modules/environment/main.tf',
    'backend/services/appointment-service/src/main/App.java',
    'backend/services/identity-service/src/main/App.java',
  ], catalog)
  const deployServices = [...new Set([...detected.services, ...detected.runtimeServices])].sort()
  const buildServices = detected.services.filter((service) =>
    catalog.services.some((entry) => entry.key === service && entry.deployable !== false))
  assert.deepEqual(buildServices, ['appointment', 'identity'])
  assert.deepEqual(deployServices, ['appointment', 'consultation', 'identity', 'notification', 'patient'])
})

test('documentation changes do not select an application', () => {
  assert.deepEqual(detectComponents(['README.md', 'docs/design.md'], catalog), {
    services: [], runtimeServices: [], frontend: false, infrastructure: false,
  })
})

test('git range detection includes consecutive and squash-merge changes since the release baseline', () => {
  const directory = mkdtempSync(join(tmpdir(), 'qa-change-range-'))
  const runGit = (...args) => execFileSync('git', args, { cwd: directory, stdio: 'ignore' })
  try {
    runGit('init', '--quiet')
    runGit('config', 'user.name', 'QA workflow test')
    runGit('config', 'user.email', 'qa-workflow-test@example.invalid')
    writeFileSync(join(directory, 'README.md'), 'baseline\n')
    runGit('add', 'README.md')
    runGit('commit', '--quiet', '-m', 'baseline')
    const baseline = execFileSync('git', ['rev-parse', 'HEAD'], { cwd: directory, encoding: 'utf8' }).trim()

    mkdirSync(join(directory, 'backend/services/identity-service/src'), { recursive: true })
    writeFileSync(join(directory, 'backend/services/identity-service/src/Identity.java'), 'identity\n')
    runGit('add', '-A')
    runGit('commit', '--quiet', '-m', 'identity change')
    mkdirSync(join(directory, 'frontend/src'), { recursive: true })
    writeFileSync(join(directory, 'frontend/src/main.tsx'), 'frontend\n')
    runGit('add', '-A')
    runGit('commit', '--quiet', '-m', 'frontend change')
    const head = execFileSync('git', ['rev-parse', 'HEAD'], { cwd: directory, encoding: 'utf8' }).trim()

    const result = spawnSync(process.execPath, [detectorPath, catalogPath, '--detect', baseline, head], {
      cwd: directory,
      encoding: 'utf8',
    })
    assert.equal(result.status, 0, result.stderr)
    assert.deepEqual(JSON.parse(result.stdout), { services: ['identity'], runtimeServices: [], frontend: true, infrastructure: false })
  } finally {
    rmSync(directory, { recursive: true, force: true })
  }
})

test('git tree comparison detects all components in a squash-style integration commit', () => {
  const directory = mkdtempSync(join(tmpdir(), 'qa-squash-range-'))
  const runGit = (...args) => execFileSync('git', args, { cwd: directory, stdio: 'ignore' })
  try {
    runGit('init', '--quiet')
    runGit('config', 'user.name', 'QA workflow test')
    runGit('config', 'user.email', 'qa-workflow-test@example.invalid')
    writeFileSync(join(directory, 'README.md'), 'baseline\n')
    runGit('add', 'README.md')
    runGit('commit', '--quiet', '-m', 'baseline')
    const baseline = execFileSync('git', ['rev-parse', 'HEAD'], { cwd: directory, encoding: 'utf8' }).trim()

    mkdirSync(join(directory, 'backend/services/patient-service/src'), { recursive: true })
    mkdirSync(join(directory, 'frontend/functions'), { recursive: true })
    writeFileSync(join(directory, 'backend/services/patient-service/src/Patient.java'), 'patient\n')
    writeFileSync(join(directory, 'frontend/functions/handler.ts'), 'handler\n')
    runGit('add', '-A')
    runGit('commit', '--quiet', '-m', 'squash-merged application work')
    const head = execFileSync('git', ['rev-parse', 'HEAD'], { cwd: directory, encoding: 'utf8' }).trim()
    const result = spawnSync(process.execPath, [detectorPath, catalogPath, '--detect', baseline, head], {
      cwd: directory,
      encoding: 'utf8',
    })
    assert.equal(result.status, 0, result.stderr)
    assert.deepEqual(JSON.parse(result.stdout), { services: ['patient'], runtimeServices: [], frontend: true, infrastructure: false })
  } finally {
    rmSync(directory, { recursive: true, force: true })
  }
})
