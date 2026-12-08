import { createHash } from 'node:crypto';
import { lstatSync, mkdtempSync, readFileSync, readdirSync, rmdirSync, unlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { extname, join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { aws, isSha, qa } from './aws.mjs';

const bucket = `alergoassist-qa-web-${qa}`;
const assetName = /^[A-Za-z0-9_-]+\.[A-Za-z0-9]+$/;
const mediaTypes = {
  '.css': 'text/css', '.js': 'text/javascript', '.svg': 'image/svg+xml',
  '.png': 'image/png', '.webp': 'image/webp', '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg', '.woff2': 'font/woff2', '.woff': 'font/woff',
};

function checksum(contents) {
  return createHash('sha256').update(contents).digest('base64');
}

function regularFile(path) {
  if (!lstatSync(path).isFile()) throw new Error('The release may contain only regular files.');
  return readFileSync(path);
}

export function readWebBundle(sha, directory, apiOrigin) {
  if (!isSha(sha)) throw new Error('Use the full approved Git SHA.');
  const origin = new URL(apiOrigin);
  if (origin.protocol !== 'https:' || origin.origin !== apiOrigin) {
    throw new Error('Use the approved canonical HTTPS API origin.');
  }

  const prefix = `releases/${sha}`;
  const index = join(directory, 'index.html');
  const assets = join(directory, 'assets');
  if (!lstatSync(directory).isDirectory() || !lstatSync(assets).isDirectory() ||
      readdirSync(directory).sort().join(',') !== 'assets,index.html') {
    throw new Error('The Web build must contain only index.html and the assets directory.');
  }

  const files = [];
  let containsApiOrigin = false;
  for (const name of readdirSync(assets).sort()) {
    const path = join(assets, name);
    const extension = extname(name);
    if (!assetName.test(name) || !Object.hasOwn(mediaTypes, extension)) {
      throw new Error('The build contains an unsupported asset.');
    }
    const contents = regularFile(path);
    if (extension === '.js' && contents.includes(Buffer.from(apiOrigin))) containsApiOrigin = true;
    files.push({
      path, key: `${prefix}/assets/${name}`, checksum: checksum(contents),
      contentType: mediaTypes[extension], cacheControl: 'public, max-age=31536000, immutable',
    });
  }

  const html = regularFile(index);
  const references = [...html.toString('utf8').matchAll(/\b(?:src|href)="([^"]+)"/g)].map(match => match[1]);
  const assetPaths = new Set(files.map(file => `/${file.key}`));
  if (!references.length || references.some(path => !assetPaths.has(path)) || !containsApiOrigin) {
    throw new Error('Build with the release base path and the approved Web API origin.');
  }
  files.push({
    path: index, key: `${prefix}/index.html`, checksum: checksum(html),
    contentType: 'text/html; charset=utf-8', cacheControl: 'no-store',
  });
  return { prefix, files };
}

function requirePrivateQaBucket() {
  if (aws('sts', 'get-caller-identity').Account !== qa) throw new Error('This publisher is limited to the QA account.');
  const args = ['--bucket', bucket, '--expected-bucket-owner', qa];
  const { PublicAccessBlockConfiguration: block } = aws('s3api', 'get-public-access-block', ...args);
  if (!['BlockPublicAcls', 'IgnorePublicAcls', 'BlockPublicPolicy', 'RestrictPublicBuckets'].every(key => block?.[key] === true) ||
      aws('s3api', 'get-bucket-policy-status', ...args).PolicyStatus?.IsPublic !== false ||
      aws('s3api', 'get-bucket-versioning', ...args).Status !== 'Enabled' ||
      aws('s3api', 'get-bucket-ownership-controls', ...args).OwnershipControls?.Rules?.[0]?.ObjectOwnership !== 'BucketOwnerEnforced') {
    throw new Error('The dedicated Web bucket must have its private, versioned Terraform controls applied.');
  }
}

function putOnce(file) {
  const object = ['--bucket', bucket, '--expected-bucket-owner', qa, '--key', file.key];
  try {
    aws('s3api', 'put-object', ...object, '--body', file.path, '--content-type', file.contentType,
      '--cache-control', file.cacheControl, '--server-side-encryption', 'AES256',
      '--checksum-sha256', file.checksum, '--if-none-match', '*');
  } catch {
    // A retry or concurrent upload is valid only if the existing object is identical.
  }
  const current = aws('s3api', 'head-object', ...object, '--checksum-mode', 'ENABLED');
  if (current.ChecksumSHA256 !== file.checksum || current.ServerSideEncryption !== 'AES256' ||
      current.ContentType !== file.contentType || current.CacheControl !== file.cacheControl ||
      !current.VersionId || current.VersionId === 'null') {
    throw new Error(`Published object is different or unversioned: ${file.key}`);
  }
}

function publish(sha, apiOrigin, bundle) {
  requirePrivateQaBucket();
  const scratch = mkdtempSync(join(tmpdir(), 'alergoassist-web-publication-'));
  const metadataPaths = [];
  function metadata(name, value) {
    const path = join(scratch, name);
    const contents = JSON.stringify(value);
    writeFileSync(path, contents, { mode: 0o600, flag: 'wx' });
    metadataPaths.push(path);
    return {
      path, key: `${bundle.prefix}/${name}`, checksum: checksum(contents),
      contentType: 'application/json', cacheControl: 'no-store',
    };
  }

  try {
    // Reserve the SHA before writing any objects, so distinct builds cannot mix at one prefix.
    const manifest = metadata('manifest.json', {
      sha, apiOrigin, objects: bundle.files.map(({ path, ...object }) => object),
    });
    putOnce(manifest);
    for (const file of bundle.files) putOnce(file);
    putOnce(metadata('ready.json', { sha, manifestChecksum: manifest.checksum, objects: bundle.files.length }));
    console.log(`QA Web release ready: ${sha}, ${bundle.files.length} verified objects.`);
  } finally {
    for (const path of metadataPaths) unlinkSync(path);
    rmdirSync(scratch);
  }
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  try {
    const [mode, sha, directory, apiOrigin, ...extra] = process.argv.slice(2);
    if (!['validate', 'publish'].includes(mode) || !directory || !apiOrigin || extra.length) {
      throw new Error('Usage: publish-web.mjs <validate|publish> <sha> <dist> <https-api-origin>');
    }
    const bundle = readWebBundle(sha, directory, apiOrigin);
    if (mode === 'publish') publish(sha, apiOrigin, bundle);
    else console.log(`QA Web bundle valid for ${sha}: ${bundle.files.length} objects.`);
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
