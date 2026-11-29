
[CmdletBinding()]
param([string]$JarPath)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$repository = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
if (-not $JarPath) {
    $jars = @(Get-ChildItem -LiteralPath (Join-Path $repository 'backend/services/identity-service/target') -Filter 'identity-service-*.jar' -File)
    if ($jars.Count -ne 1) { throw 'Expected one packaged Identity Service JAR.' }
    $JarPath = $jars[0].FullName
}
$jar = (Resolve-Path -LiteralPath $JarPath).Path
$java = (Get-Command java -CommandType Application | Select-Object -First 1).Source

$id = [guid]::NewGuid().ToString('N')
$tempRoot = (Resolve-Path -LiteralPath ([IO.Path]::GetTempPath())).Path
$container = "alergoassist-identity-ci-$id"
$reportDirectory = Join-Path $repository "test-results/identity-ci/$id"
$scratchPath = Join-Path $tempRoot $container
$scratch = (New-Item -ItemType Directory -Path $scratchPath).FullName
$adminPassword = [guid]::NewGuid().ToString('N')
$dbPassword = [guid]::NewGuid().ToString('N')
$bootstrapFile = Join-Path $scratch 'bootstrap-password.txt'
$log = Join-Path $scratch 'service.log'
$service = $null
$containerStarted = $false
$previous = @{}

function Set-FixtureEnvironment([hashtable]$values) {
    foreach ($key in $values.Keys) {
        if (-not $previous.ContainsKey($key)) {
            $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
        }
        [Environment]::SetEnvironmentVariable($key, $values[$key], 'Process')
    }
}

function Restore-FixtureEnvironment {
    foreach ($key in $previous.Keys) {
        [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process')
    }
    $previous.Clear()
}

try {
    if ($env:OS -ne 'Windows_NT') {
        chmod 700 $scratch
        if ($LASTEXITCODE -ne 0) { throw 'Could not restrict permissions on the fixture directory.' }
    }
    [IO.File]::WriteAllText($bootstrapFile, $adminPassword)
    @'
const { writeFileSync } = require('node:fs');
const { join } = require('node:path');
const { generateKeyPairSync } = require('node:crypto');
const { privateKey, publicKey } = generateKeyPairSync('rsa', {
    modulusLength: 2048,
    privateKeyEncoding: { format: 'pem', type: 'pkcs8' },
    publicKeyEncoding: { format: 'pem', type: 'spki' }
});
writeFileSync(join(process.argv[2], 'jwt-private.pem'), privateKey, { mode: 0o600 });
writeFileSync(join(process.argv[2], 'jwt-public.pem'), publicKey, { mode: 0o600 });
'@ | node --input-type=commonjs - $scratch
    if ($LASTEXITCODE -ne 0) { throw 'Could not generate fixture signing keys.' }

    Set-FixtureEnvironment @{ POSTGRES_PASSWORD = $dbPassword }
    try {
        docker run -d --name $container --publish '127.0.0.1::5432' --tmpfs /var/lib/postgresql/data --env POSTGRES_DB=identity_ci --env POSTGRES_USER=identity_ci --env POSTGRES_PASSWORD postgres:16.16 | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Could not start disposable PostgreSQL.' }
        $containerStarted = $true
    } finally {
        [Environment]::SetEnvironmentVariable('POSTGRES_PASSWORD', $previous['POSTGRES_PASSWORD'], 'Process')
    }
    $mapping = docker port $container '5432/tcp'
    if ($LASTEXITCODE -ne 0 -or $mapping -notmatch '^127\.0\.0\.1:(\d+)$') {
        throw 'Disposable PostgreSQL did not publish a loopback port.'
    }
    $datasource = "jdbc:postgresql://127.0.0.1:$($Matches[1])/identity_ci"

    $deadline = [Diagnostics.Stopwatch]::StartNew()
    do {
        docker exec $container pg_isready -q -h 127.0.0.1 -U identity_ci -d identity_ci
        if ($LASTEXITCODE -eq 0) { break }
        Start-Sleep -Seconds 1
    } while ($deadline.Elapsed.TotalSeconds -lt 45)
    if ($LASTEXITCODE -ne 0) { throw 'Disposable PostgreSQL readiness timed out.' }

    Set-FixtureEnvironment @{
        SPRING_APPLICATION_JSON = '{}'
        SPRING_CONFIG_LOCATION = 'classpath:/'
        SPRING_CONFIG_ADDITIONAL_LOCATION = $null
        SPRING_PROFILES_ACTIVE = 'local'
        SPRING_DATASOURCE_URL = $datasource
        SPRING_DATASOURCE_USERNAME = 'identity_ci'
        SPRING_DATASOURCE_PASSWORD = $dbPassword
        SPRING_FLYWAY_URL = $datasource
        SPRING_FLYWAY_USER = 'identity_ci'
        SPRING_FLYWAY_PASSWORD = $dbPassword
        SERVER_PORT = '0'
        SERVER_ADDRESS = '127.0.0.1'
        MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED = 'true'
        IDENTITY_AD_ENABLED = 'false'
        IDENTITY_ALLOW_INSECURE_LOCAL_HTTP = 'true'
        IDENTITY_BOOTSTRAP_ENABLED = 'true'
        IDENTITY_BOOTSTRAP_FIRST_NAME = 'CI'
        IDENTITY_BOOTSTRAP_LAST_NAME = 'Administrator'
        IDENTITY_BOOTSTRAP_USERNAME = 'validation-admin'
        IDENTITY_BOOTSTRAP_EMAIL = 'validation-admin@example.test'
        IDENTITY_BOOTSTRAP_PASSWORD_FILE = $bootstrapFile
        IDENTITY_JWT_PRIVATE_KEY_PATH = (Join-Path $scratch 'jwt-private.pem')
        IDENTITY_JWT_PUBLIC_KEY_PATH = (Join-Path $scratch 'jwt-public.pem')
    }
    $start = @{
        FilePath = $java
        ArgumentList = @('-jar', ('"' + $jar + '"'))
        WorkingDirectory = $scratch
        RedirectStandardOutput = $log
        RedirectStandardError = (Join-Path $scratch 'service-error.log')
        PassThru = $true
    }
    if ($env:OS -eq 'Windows_NT') { $start.WindowStyle = 'Hidden' }
    $service = Start-Process @start
    Restore-FixtureEnvironment
    $dbPassword = $null

    $origin = $null
    $ready = $false
    $deadline.Restart()
    do {
        if ($service.HasExited) { throw 'Identity Service exited before becoming ready.' }
        if (-not $origin) {
            $line = Select-String -LiteralPath $log -Pattern 'Tomcat started on port (\d+) \(http\)' | Select-Object -First 1
            if ($line) { $origin = 'http://127.0.0.1:' + $line.Matches[0].Groups[1].Value }
        }
        if ($origin) {
            try {
                $probe = Invoke-RestMethod -Uri "$origin/actuator/health/readiness" -TimeoutSec 2
                if ($probe.status -eq 'UP') { $ready = $true; break }
            } catch {
                # Startup can return an unavailable status before readiness is established.
            }
        }
        Start-Sleep -Seconds 1
    } while ($deadline.Elapsed.TotalSeconds -lt 90)
    if (-not $ready) { throw 'Identity Service readiness timed out.' }
    Remove-Item -LiteralPath $bootstrapFile

    Set-FixtureEnvironment @{ IDENTITY_TEST_ADMIN_PASSWORD = $adminPassword }
    & (Join-Path $PSScriptRoot 'run-identity-functional-tests.ps1') -Mode Local -BaseUrl $origin -ConfirmDisposable -NonInteractive -ReportDirectory $reportDirectory
    if ($LASTEXITCODE -ne 0) { throw "Local Newman suite failed with exit code $LASTEXITCODE." }

    $reports = @(Get-ChildItem -LiteralPath $reportDirectory -Filter 'identity-local-*.json' -File)
    if ($reports.Count -ne 1) { throw 'Expected one sanitized Local Newman report.' }
    $report = Get-Content -Raw -LiteralPath $reports[0].FullName | ConvertFrom-Json
    if (-not $report.passed -or $report.mode -ne 'Local' -or
        $report.expectedRequests -ne 48 -or $report.executedRequests -ne 48 -or
        $report.expectedAssertions -ne 236 -or $report.executedAssertions -ne 236 -or $report.passedAssertions -ne 236) {
        throw 'Local Newman coverage must complete all 48 requests and 236 assertions.'
    }
} finally {
    Restore-FixtureEnvironment
    $adminPassword = $null
    $dbPassword = $null
    if ($service) {
        if (-not $service.HasExited) { Stop-Process -Id $service.Id -ErrorAction SilentlyContinue }
        if (-not $service.WaitForExit(5000)) { Write-Warning 'The fixture service did not exit within the cleanup timeout.' }
        $service.Dispose()
    }
    if ($containerStarted) {
        docker rm -f $container | Out-Null
        if ($LASTEXITCODE -ne 0) { Write-Warning 'The disposable PostgreSQL container could not be removed.' }
    }
    $resolved = (Resolve-Path -LiteralPath $scratch).Path
    if ($resolved -ne [IO.Path]::GetFullPath($scratchPath)) {
        throw 'The fixture directory resolved outside its expected path.'
    }
    Remove-Item -LiteralPath $resolved -Recurse -Force
}
