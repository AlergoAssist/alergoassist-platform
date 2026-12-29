import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

const catalogPath = process.argv[2] ?? '.github/qa-services.json'

export function validateCatalog(catalog) {
  if (catalog.version !== 1 || !Array.isArray(catalog.services) || catalog.services.length === 0) {
    throw new Error('QA service catalog requires version 1 and at least one service.')
  }

  const keys = new Set()
  const modules = new Set()
  const repositories = new Set()
  const isSafeRepositoryPath = (value) => typeof value === 'string'
    && /^[a-zA-Z0-9._/-]+$/.test(value)
    && !value.split('/').includes('..')

  if (!isSafeRepositoryPath(catalog.catalogPath)
    || !Array.isArray(catalog.sharedBackendPaths)
    || !Array.isArray(catalog.sharedWorkspacePaths)
    || !Array.isArray(catalog.frontendPaths)
    || !Array.isArray(catalog.infrastructurePaths)
    || !Array.isArray(catalog.runtimeConfigurationPaths)
    || !catalog.runtimeConfigurationPaths.every(isSafeRepositoryPath)) {
    throw new Error('QA service catalog contains invalid path metadata.')
  }

  const validationServices = catalog.validationServices ?? []
  if (!Array.isArray(validationServices)) {
    throw new Error('CI-only services must be an array.')
  }

  for (const service of catalog.services) {
    if (!/^[a-z][a-z0-9-]*$/.test(service.key) || keys.has(service.key)) {
      throw new Error(`Invalid or duplicate service key: ${service.key}`)
    }
    if (!/^[a-z][a-z0-9-]*$/.test(service.module) || modules.has(service.module)) {
      throw new Error(`Invalid or duplicate Maven module: ${service.module}`)
    }
    if (!/^[a-z0-9]+(?:[._/-][a-z0-9]+)*$/.test(service.repository) || repositories.has(service.repository)) {
      throw new Error(`Invalid or duplicate ECR repository: ${service.repository}`)
    }
    if (!Array.isArray(service.sourcePaths) || service.sourcePaths.length === 0) {
      throw new Error(`Service ${service.key} requires sourcePaths.`)
    }
    if (!service.sourcePaths.every(isSafeRepositoryPath)
      || !isSafeRepositoryPath(service.dockerfile)
      || !service.dockerfile.startsWith('backend/services/')) {
      throw new Error(`Invalid source or Dockerfile path for ${service.key}.`)
    }
    if (!Array.isArray(service.functionalPrerequisites)
      || !service.functionalPrerequisites.every((module) => /^[a-z][a-z0-9-]*$/.test(module))) {
      throw new Error(`Invalid functional prerequisites for ${service.key}.`)
    }
    if (service.deployable !== undefined && typeof service.deployable !== 'boolean') {
      throw new Error(`Invalid deployable flag for ${service.key}.`)
    }
    if (!/^(none|identity|patient)$/.test(service.functionalSuite)) {
      throw new Error(`Unsupported functional suite for ${service.key}.`)
    }
    if (!Number.isInteger(service.port) || service.port < 1 || service.port > 65535) {
      throw new Error(`Invalid port for ${service.key}.`)
    }
    keys.add(service.key)
    modules.add(service.module)
    repositories.add(service.repository)
  }
  for (const service of validationServices) {
    if (!/^[a-z][a-z0-9-]*$/.test(service.key) || keys.has(service.key)
      || !/^[a-z][a-z0-9-]*$/.test(service.module) || modules.has(service.module)
      || service.dockerfile !== `backend/services/${service.module}/Dockerfile`) {
      throw new Error('Invalid or duplicate CI-only service.')
    }
    keys.add(service.key)
    modules.add(service.module)
  }
  for (const service of catalog.services) {
    if (service.functionalPrerequisites.some((module) => !modules.has(module))) {
      throw new Error(`Unknown functional prerequisite for ${service.key}.`)
    }
  }
  return catalog
}

export function validationMatrix(catalog) {
  validateCatalog(catalog)
  return [...catalog.services, ...(catalog.validationServices ?? [])].map(
    ({ key, module, dockerfile, functionalSuite = 'none', functionalPrerequisites = [] }) => ({
      service: key,
      module,
      dockerfile,
      functionalSuite,
      functionalPrerequisites,
    }),
  )
}

export function detectComponents(changedPaths, catalog) {
  validateCatalog(catalog)
  const services = new Set()
  const runtimeServices = new Set()
  const matches = (path, root) => path === root || path.startsWith(`${root.replace(/\/$/, '')}/`)

  for (const path of changedPaths) {
    if (path === catalog.catalogPath) {
      for (const service of catalog.services) services.add(service.key)
    }
    if (catalog.sharedBackendPaths.some((root) => matches(path, root))) {
      for (const service of catalog.services) services.add(service.key)
    }
    if (catalog.sharedWorkspacePaths.some((root) => matches(path, root))) {
      for (const service of catalog.services) services.add(service.key)
    }
    for (const service of catalog.services) {
      if (service.sourcePaths.some((root) => matches(path, root))) services.add(service.key)
    }
    if (catalog.runtimeConfigurationPaths.some((root) => matches(path, root))) {
      for (const service of catalog.services) {
        if (service.deployable !== false) runtimeServices.add(service.key)
      }
    }
  }

  return {
    services: [...services].sort(),
    runtimeServices: [...runtimeServices].sort(),
    frontend: changedPaths.some((path) => catalog.frontendPaths.some((root) => matches(path, root))
      || catalog.sharedWorkspacePaths.some((root) => matches(path, root))),
    infrastructure: changedPaths.some((path) => catalog.infrastructurePaths.some((root) => matches(path, root))),
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  const catalog = validateCatalog(JSON.parse(readFileSync(catalogPath, 'utf8')))
  if (process.argv[3] === '--matrix') {
    process.stdout.write(`${JSON.stringify(validationMatrix(catalog))}\n`)
  } else if (process.argv[3] === '--detect') {
    const { execFileSync } = await import('node:child_process')
    const base = process.argv[4]
    const head = process.argv[5]
    if (!base || !head || !/^[a-f0-9]{40}$/.test(base) || !/^[a-f0-9]{40}$/.test(head)) {
      throw new Error('Usage: qa-service-catalog.mjs [catalog] --detect <base-sha> <head-sha>')
    }
    const changedPaths = execFileSync('git', ['diff', '--name-only', base, head], { encoding: 'utf8' })
      .split(/\r?\n/).filter(Boolean)
    process.stdout.write(`${JSON.stringify(detectComponents(changedPaths, catalog))}\n`)
  } else {
    throw new Error('Expected --matrix or --detect.')
  }
}
