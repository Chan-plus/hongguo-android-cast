#!/usr/bin/env node
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import crypto from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { pathToFileURL } from 'node:url';

const DEFAULT_REPO = 'Chan-plus/hongguo-android-cast';
const DEFAULT_ASSET_PREFIX = 'CaimiaoHongguo';
const TV_NATIVE_PACKAGE = 'io.github.jackotom.hongguo.android.tvnative';
const MAX_APK_BYTES = 150 * 1024 * 1024;

function extractIdentity(badging) {
  const match = /package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'/.exec(badging);
  if (!match) throw new Error('APK identity missing from aapt badging');
  return { packageName: match[1], versionCode: Number(match[2]), versionName: match[3] };
}

function extractSigners(signature) {
  return [...signature.matchAll(/Signer #\d+ certificate SHA-256 digest: ([a-f\d]{64})/ig)]
    .map(match => match[1].toLowerCase());
}

export function createCaimiaoUpdateManifest({
  badging,
  signature,
  bytes,
  sha256,
  filename,
  notes = '',
  abis = null,
  repo = DEFAULT_REPO,
  assetPrefix = DEFAULT_ASSET_PREFIX,
  expectedSigner = '',
}) {
  if (!/^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(repo)) {
    throw new Error('repo must be OWNER/REPO');
  }
  const identity = extractIdentity(badging);
  if (
    identity.packageName !== TV_NATIVE_PACKAGE ||
    !Number.isSafeInteger(identity.versionCode) ||
    identity.versionCode <= 0 ||
    !/^\d+\.\d+\.\d+$/.test(identity.versionName)
  ) {
    throw new Error('APK identity or version is invalid for tvNative');
  }
  if (/application-debuggable/.test(badging)) {
    throw new Error('debug APK cannot be published as an OTA update');
  }
  const min = Number(/sdkVersion:'(\d+)'/.exec(badging)?.[1]);
  if (min !== 21) {
    throw new Error(`unexpected tvNative minimum SDK: ${min} (expected 21)`);
  }
  const signers = extractSigners(signature);
  if (signers.length !== 1) {
    throw new Error(`expected exactly 1 signing certificate, found ${signers.length}`);
  }
  if (expectedSigner && signers[0] !== expectedSigner.toLowerCase()) {
    throw new Error(`APK signer ${signers[0]} does not match expected signer ${expectedSigner.toLowerCase()}`);
  }
  if (!Number.isSafeInteger(bytes) || bytes <= 0 || bytes > MAX_APK_BYTES || !/^[a-f\d]{64}$/i.test(sha256)) {
    throw new Error('invalid APK size or SHA256');
  }
  const name = identity.versionName;
  const fullPrefix = `${assetPrefix}-${name}-tvNative-release`;
  const canonical = [];
  for (const abi of ['', '-arm64-v8a', '-armeabi-v7a']) {
    for (const quality of ['', '-compatible']) {
      canonical.push(`${fullPrefix}${quality}${abi}.apk`);
    }
  }
  if (!canonical.includes(filename)) {
    throw new Error(`APK filename ${filename} does not match canonical release name under ${fullPrefix}*.apk`);
  }
  if (typeof notes !== 'string' || notes.length > 8000) {
    throw new Error('release notes are too long');
  }
  const manifest = {
    schemaVersion: 1,
    channel: 'android-compatible',
    flavor: 'tvnative',
    packageName: TV_NATIVE_PACKAGE,
    versionCode: identity.versionCode,
    versionName: name,
    minSdk: min,
    apkUrl: `https://github.com/${repo}/releases/download/v${name}/${filename}`,
    size: bytes,
    sha256: sha256.toLowerCase(),
  };
  if (abis && Object.keys(abis).length) manifest.abis = abis;
  manifest.notes = notes;
  manifest.publishedAt = new Date().toISOString();
  return manifest;
}

function findBuildToolsDir() {
  const sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT || path.join(os.homedir(), 'Library/Android/sdk');
  const preferred = path.join(sdk, 'build-tools', '35.0.0');
  if (fs.existsSync(preferred)) return preferred;
  const root = path.join(sdk, 'build-tools');
  if (!fs.existsSync(root)) {
    throw new Error(`Android SDK build-tools not found under ${root}`);
  }
  const versions = fs.readdirSync(root)
    .filter(name => /^\d+\.\d+\.\d+/.test(name) && fs.statSync(path.join(root, name)).isDirectory())
    .sort((a, b) => a.localeCompare(b, undefined, { numeric: true }));
  if (!versions.length) throw new Error(`No Android build-tools versions found under ${root}`);
  return path.join(root, versions[versions.length - 1]);
}

function tool(executable, args) {
  const result = spawnSync(executable, args, { encoding: 'utf8', maxBuffer: 4 * 1024 * 1024 });
  if (result.error || result.status !== 0) {
    throw new Error(`${path.basename(executable)} failed: ${result.error?.message || result.stderr || result.stdout}`);
  }
  return (result.stdout || '') + (result.stderr || '');
}

export function main(args = process.argv.slice(2)) {
  const opts = {};
  const allowed = ['--apk', '--apk-arm64', '--apk-armeabi', '--output', '--notes-file', '--repo', '--expected-signer'];
  for (let i = 0; i < args.length; i++) {
    if (args[i] === '--help') {
      console.log('Usage: node scripts/generate-caimiao-update.mjs --apk PATH --output PATH [--apk-arm64 PATH] [--apk-armeabi PATH] [--notes-file PATH] [--repo OWNER/REPO] [--expected-signer HEX]');
      return;
    }
    if (!allowed.includes(args[i]) || !args[i + 1] || args[i + 1].startsWith('--')) {
      throw new Error('invalid arguments; use --help');
    }
    if (opts[args[i]]) throw new Error(`duplicate argument: ${args[i]}`);
    opts[args[i]] = args[++i];
  }
  if (!opts['--apk'] || !opts['--output']) {
    throw new Error('--apk and --output are required');
  }
  if (opts['--apk-arm64'] && !opts['--apk-armeabi']) {
    throw new Error('--apk-arm64 requires --apk-armeabi');
  }
  const repo = opts['--repo'] || DEFAULT_REPO;
  const expectedSigner = (opts['--expected-signer'] || '').trim().toLowerCase();
  const apk = path.resolve(opts['--apk']);
  const output = path.resolve(opts['--output']);
  if (apk === output || fs.lstatSync(apk).isSymbolicLink() || !fs.statSync(apk).isFile()) {
    throw new Error('APK must be a regular file and output must be separate');
  }

  const tools = findBuildToolsDir();
  const aaptBin = path.join(tools, process.platform === 'win32' ? 'aapt.exe' : 'aapt');
  const apksignerBin = path.join(tools, process.platform === 'win32' ? 'apksigner.bat' : 'apksigner');
  const inspect = file => {
    const before = fs.statSync(file);
    const badging = tool(aaptBin, ['dump', 'badging', file]);
    const signature = tool(apksignerBin, ['verify', '--verbose', '--print-certs', file]);
    const data = fs.readFileSync(file);
    const after = fs.statSync(file);
    if (before.size !== after.size || before.mtimeMs !== after.mtimeMs || data.length !== after.size) {
      throw new Error('APK changed during verification');
    }
    const signers = extractSigners(signature);
    if (signers.length !== 1) throw new Error(`APK ${path.basename(file)} must have exactly 1 signer`);
    return {
      badging,
      signature,
      signer: signers[0],
      identity: extractIdentity(badging),
      bytes: data.length,
      sha256: crypto.createHash('sha256').update(data).digest('hex'),
      filename: path.basename(file),
    };
  };

  const primary = inspect(apk);
  const pinnedSigner = expectedSigner || primary.signer;
  const idKey = id => `${id.packageName}/${id.versionCode}/${id.versionName}`;

  let abis = null;
  if (opts['--apk-armeabi']) {
    const arm64 = opts['--apk-arm64'] ? inspect(path.resolve(opts['--apk-arm64'])) : primary;
    if (!arm64.filename.endsWith('-arm64-v8a.apk')) {
      throw new Error('multi-ABI manifests require --apk or --apk-arm64 to end with -arm64-v8a.apk');
    }
    const armeabi = inspect(path.resolve(opts['--apk-armeabi']));
    if (!armeabi.filename.endsWith('-armeabi-v7a.apk')) {
      throw new Error('--apk-armeabi must end with -armeabi-v7a.apk');
    }
    if (idKey(primary.identity) !== idKey(arm64.identity) || idKey(primary.identity) !== idKey(armeabi.identity)) {
      throw new Error('ABI APKs do not share one package identity/version');
    }
    if (arm64.signer !== pinnedSigner || armeabi.signer !== pinnedSigner) {
      throw new Error('ABI APKs do not share one signing certificate');
    }
    const arm64Manifest = createCaimiaoUpdateManifest({
      badging: arm64.badging, signature: arm64.signature, bytes: arm64.bytes,
      sha256: arm64.sha256, filename: arm64.filename, repo, expectedSigner: pinnedSigner,
    });
    const armeabiManifest = createCaimiaoUpdateManifest({
      badging: armeabi.badging, signature: armeabi.signature, bytes: armeabi.bytes,
      sha256: armeabi.sha256, filename: armeabi.filename, repo, expectedSigner: pinnedSigner,
    });
    abis = {
      'arm64-v8a': { apkUrl: arm64Manifest.apkUrl, size: arm64Manifest.size, sha256: arm64Manifest.sha256 },
      'armeabi-v7a': { apkUrl: armeabiManifest.apkUrl, size: armeabiManifest.size, sha256: armeabiManifest.sha256 },
    };
  }

  const manifest = createCaimiaoUpdateManifest({
    badging: primary.badging,
    signature: primary.signature,
    bytes: primary.bytes,
    sha256: primary.sha256,
    filename: primary.filename,
    notes: opts['--notes-file'] ? fs.readFileSync(opts['--notes-file'], 'utf8') : '',
    abis,
    repo,
    expectedSigner: pinnedSigner,
  });

  fs.mkdirSync(path.dirname(output), { recursive: true });
  fs.writeFileSync(output + '.tmp', JSON.stringify(manifest, null, 2) + '\n', { flag: 'w' });
  fs.renameSync(output + '.tmp', output);
  const reopened = JSON.parse(fs.readFileSync(output, 'utf8'));
  if (reopened.sha256 !== manifest.sha256) throw new Error('update manifest verification failed');
  console.log(`CAIMIAO_UPDATE_MANIFEST_OK version=${manifest.versionName} code=${manifest.versionCode} signer=${pinnedSigner} output=${output}`);
}

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) {
  try {
    main();
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
