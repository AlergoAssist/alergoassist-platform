import { createHash } from 'node:crypto';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { services } from './changes.mjs';
import { aws, isBucket, isDigest, isSha, qa, releaseKey, repository, run, sharedRegistry } from './aws.mjs';

function publishImage(sha, service, directory) {
  process.env.DOCKER_CONFIG = join(process.env.RUNNER_TEMP, 'release-docker');
  const repo = repository(service);
  const source = `${repo}:${sha}`;
  const destination = `${sharedRegistry}/${source}`;
  const { repositories } = aws('ecr', 'describe-repositories', '--repository-names', repo);
  if (repositories?.[0]?.imageTagMutability !== 'IMMUTABLE') throw new Error('The release repository must use immutable tags.');

  const archive = join(directory, 'image.tar');
  const manifest = JSON.parse(run('tar', ['-xOf', archive, 'manifest.json']));
  const configPath = manifest.find(image => image.RepoTags?.includes(source))?.Config;
  if (manifest.length !== 1 || !/^(blobs\/sha256\/[a-f0-9]{64}|[a-f0-9]{64}\.json)$/.test(configPath)) {
    throw new Error('Expected an archive with one tagged release image.');
  }
  const config = run('tar', ['-xOf', archive, configPath]);
  const configDigest = `sha256:${createHash('sha256').update(config).digest('hex')}`;
  const image = JSON.parse(config);
  if (image.config.Labels?.['org.opencontainers.image.revision'] !== sha || image.os !== 'linux' || image.architecture !== 'amd64') {
    throw new Error('The staged image does not match the release revision or platform.');
  }
  run('docker', ['load', '--input', archive]);
  const lookup = () => aws('ecr', 'batch-get-image', '--repository-name', repo, '--image-ids', `imageTag=${sha}`,
    '--accepted-media-types', 'application/vnd.docker.distribution.manifest.v2+json', 'application/vnd.oci.image.manifest.v1+json');
  let published = lookup();
  if (!published.images?.length) {
    if (published.failures?.length !== 1 || published.failures[0].failureCode !== 'ImageNotFound') {
      throw new Error('Unable to establish whether the release image exists.');
    }
    mkdirSync(process.env.DOCKER_CONFIG, { recursive: true, mode: 0o700 });
    const password = run('aws', ['ecr', 'get-login-password', '--region', 'us-east-1', '--no-cli-pager']);
    run('docker', ['login', '--username', 'AWS', '--password-stdin', sharedRegistry], { input: password });
    try {
      run('docker', ['tag', source, destination]);
      try {
        run('docker', ['push', destination], { label: 'Push the release image' });
      } catch (error) {
        // A concurrent publisher may have won the immutable tag. Verify its content below.
        if (!lookup().images?.length) throw error;
      }
    } finally {
      run('docker', ['logout', sharedRegistry]);
    }
    published = lookup();
  }
  const [remote] = published.images ?? [];
  const digest = remote?.imageId?.imageDigest;
  if (!isDigest(digest) || JSON.parse(remote.imageManifest).config?.digest !== configDigest) {
    throw new Error('The immutable tag belongs to a different image.');
  }
  writeFileSync(join(directory, 'image-digest'), digest, { mode: 0o600 });
  console.log(`${repo}@${digest}`);
}

function publishJar(sha, service, directory) {
  const bucket = process.env.QA_ARTIFACT_BUCKET;
  if (!isBucket(bucket)) throw new Error('Set the approved QA artifact bucket.');
  const bucketArgs = ['--bucket', bucket, '--expected-bucket-owner', qa];
  const { PublicAccessBlockConfiguration: block } = aws('s3api', 'get-public-access-block', ...bucketArgs);
  if (!['BlockPublicAcls', 'IgnorePublicAcls', 'BlockPublicPolicy', 'RestrictPublicBuckets'].every(key => block?.[key] === true)) {
    throw new Error('The artifact bucket must block all public access.');
  }
  const { PolicyStatus } = aws('s3api', 'get-bucket-policy-status', ...bucketArgs);
  if (PolicyStatus?.IsPublic !== false) throw new Error('The artifact bucket requires an approved private policy.');

  const prefix = releaseKey(sha, service.name);
  function putOnce(path, key, mediaType) {
    const checksum = createHash('sha256').update(readFileSync(path)).digest('base64');
    const object = [...bucketArgs, '--key', key];
    try {
      aws('s3api', 'put-object', ...object, '--body', path, '--content-type', mediaType,
        '--server-side-encryption', 'AES256', '--checksum-sha256', checksum, '--if-none-match', '*');
    } catch (error) {
      const existing = aws('s3api', 'head-object', ...object, '--checksum-mode', 'ENABLED');
      if (existing.ChecksumSHA256 !== checksum || existing.ServerSideEncryption !== 'AES256') throw error;
    }
    return checksum;
  }

  const digest = readFileSync(join(directory, 'image-digest'), 'utf8');
  if (!isDigest(digest)) throw new Error('Expected the validated ECR digest.');
  const jarKey = `${prefix}/service.jar`;
  const jarSha256 = putOnce(join(directory, 'service.jar'), jarKey, 'application/java-archive');
  const record = join(directory, 'release.json');
  writeFileSync(record, JSON.stringify({ sha, service: service.name, image: `${sharedRegistry}/${repository(service)}@${digest}`, jarKey, jarSha256 }), { mode: 0o600 });
  putOnce(record, `${prefix}/release.json`, 'application/json');
  console.log(`Published the release record for ${service.name} at ${sha}.`);
}

try {
  const sha = process.env.GITHUB_SHA;
  const service = services.find(entry => entry.name === process.env.SERVICE);
  const directory = join(process.env.RUNNER_TEMP, 'release');
  if (!isSha(sha) || !service) throw new Error('Invalid release revision or service.');
  if (process.argv[2] === 'image') publishImage(sha, service, directory);
  else if (process.argv[2] === 'jar') publishJar(sha, service, directory);
  else throw new Error('Select the image or JAR publication stage.');
} catch (error) {
  console.error(error.message);
  process.exitCode = 1;
}
