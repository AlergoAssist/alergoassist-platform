
[CmdletBinding()]
param([string]$JarPath, [string]$PatientJarPath)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$repository = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
if (-not $JarPath) {
    $jars = @(Get-ChildItem -LiteralPath (Join-Path $repository 'backend/services/identity-service/target') -Filter 'identity-service-*.jar' -File)
    if ($jars.Count -ne 1) { throw 'Expected one packaged Identity Service JAR.' }
    $JarPath = $jars[0].FullName
}
$jar = (Resolve-Path -LiteralPath $JarPath).Path
$patientJar = if ($PatientJarPath) { (Resolve-Path -LiteralPath $PatientJarPath).Path }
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
$services = @()
$containers = @()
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

function Start-FixtureDatabase([string]$name, [string]$database, [string]$password) {
    Set-FixtureEnvironment @{ POSTGRES_PASSWORD = $password }
    $pull = if ($patientJar) { 'never' } else { 'missing' }
    try {
        $containerId = docker create "--pull=$pull" --name $name --publish '127.0.0.1::5432' --tmpfs /var/lib/postgresql/data --env "POSTGRES_DB=$database" --env "POSTGRES_USER=$database" --env POSTGRES_PASSWORD postgres:16.16
        if ($LASTEXITCODE -ne 0 -or $containerId -cnotmatch '^[0-9a-f]{64}$') {
            throw 'Could not create disposable PostgreSQL.'
        }
        $script:containers += $containerId
    } finally {
        Restore-FixtureEnvironment
    }
    docker start $containerId | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not start disposable PostgreSQL.' }
    $mapping = docker port $containerId '5432/tcp'
    if ($LASTEXITCODE -ne 0 -or $mapping -notmatch '^127\.0\.0\.1:(\d+)$') {
        throw 'Disposable PostgreSQL did not publish a loopback port.'
    }
    $datasource = "jdbc:postgresql://127.0.0.1:$($Matches[1])/$database"

    $deadline = [Diagnostics.Stopwatch]::StartNew()
    do {
        docker exec $containerId pg_isready -q -h 127.0.0.1 -U $database -d $database
        if ($LASTEXITCODE -eq 0) { break }
        Start-Sleep -Seconds 1
    } while ($deadline.Elapsed.TotalSeconds -lt 45)
    if ($LASTEXITCODE -ne 0) { throw 'Disposable PostgreSQL readiness timed out.' }
    return $datasource
}

function Start-FixtureService(
    [string]$name, [string]$jar, [string]$database, [string]$datasource, [string]$password, [hashtable]$settings
) {
    Set-FixtureEnvironment (@{
        SPRING_APPLICATION_JSON = '{}'
        SPRING_CONFIG_LOCATION = 'classpath:/'
        SPRING_CONFIG_ADDITIONAL_LOCATION = $null
        SPRING_PROFILES_ACTIVE = 'local'
        SPRING_DATASOURCE_URL = $datasource
        SPRING_DATASOURCE_USERNAME = $database
        SPRING_DATASOURCE_PASSWORD = $password
        SPRING_FLYWAY_URL = $datasource
        SPRING_FLYWAY_USER = $database
        SPRING_FLYWAY_PASSWORD = $password
        SERVER_PORT = '0'
        SERVER_ADDRESS = '127.0.0.1'
        MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED = 'true'
    } + $settings)
    $log = Join-Path $scratch "$name.log"
    $start = @{
        FilePath = $java
        ArgumentList = @('-jar', ('"' + $jar + '"'))
        WorkingDirectory = $scratch
        RedirectStandardOutput = $log
        RedirectStandardError = (Join-Path $scratch "$name-error.log")
        PassThru = $true
    }
    if ($env:OS -eq 'Windows_NT') { $start.WindowStyle = 'Hidden' }
    try {
        $service = Start-Process @start
        $script:services += $service
    } finally {
        Restore-FixtureEnvironment
    }

    $origin = $null
    $ready = $false
    $deadline = [Diagnostics.Stopwatch]::StartNew()
    do {
        if ($service.HasExited) { throw "$name exited before becoming ready." }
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
    if (-not $ready) { throw "$name readiness timed out." }
    return $origin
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

    $datasource = Start-FixtureDatabase $container 'identity_ci' $dbPassword
    $origin = Start-FixtureService 'Identity Service' $jar 'identity_ci' $datasource $dbPassword @{
        IDENTITY_AD_ENABLED = 'false'
        IDENTITY_ALLOW_INSECURE_LOCAL_HTTP = 'true'
        IDENTITY_JWT_ISSUER = 'urn:alergoassist:identity'
        IDENTITY_JWT_AUDIENCE = 'alergoassist-api'
        IDENTITY_BOOTSTRAP_ENABLED = 'true'
        IDENTITY_BOOTSTRAP_FIRST_NAME = 'CI'
        IDENTITY_BOOTSTRAP_LAST_NAME = 'Administrator'
        IDENTITY_BOOTSTRAP_USERNAME = 'validation-admin'
        IDENTITY_BOOTSTRAP_EMAIL = 'validation-admin@example.test'
        IDENTITY_BOOTSTRAP_PASSWORD_FILE = $bootstrapFile
        IDENTITY_JWT_PRIVATE_KEY_PATH = (Join-Path $scratch 'jwt-private.pem')
        IDENTITY_JWT_PUBLIC_KEY_PATH = (Join-Path $scratch 'jwt-public.pem')
    }
    Remove-Item -LiteralPath $bootstrapFile
    $dbPassword = $null

    if ($patientJar) {
        $patientDbPassword = [guid]::NewGuid().ToString('N')
        $patientDb = Start-FixtureDatabase "alergoassist-patient-functional-$id" 'patient_functional' $patientDbPassword
        $patientOrigin = Start-FixtureService 'Patient Service' $patientJar 'patient_functional' $patientDb $patientDbPassword @{
            PATIENT_JWT_PUBLIC_KEY_PATH = (Join-Path $scratch 'jwt-public.pem')
            PATIENT_JWT_ISSUER = 'urn:alergoassist:identity'
            PATIENT_JWT_AUDIENCE = 'alergoassist-api'
            PATIENT_IDENTITY_BASE_URL = $origin
            PATIENT_IDENTITY_ALLOW_LOCAL_HTTP = 'true'
            PATIENT_OUTBOX_ENABLED = 'false'
            PATIENT_N8N_WEBHOOK_URL = $null
            PATIENT_N8N_WEBHOOK_SECRET = $null
        }
        $patientDbPassword = $null
        $entry = Join-Path $repository 'tests/functional/patient/run-newman.cjs'
        @{
            identityUrl = $origin
            patientUrl = $patientOrigin
            adminPassword = $adminPassword
        } | ConvertTo-Json -Compress | node $entry
        if ($LASTEXITCODE -ne 0) { throw "Patient Newman suite failed with exit code $LASTEXITCODE." }
        return
    }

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
    foreach ($service in $services) {
        if (-not $service.HasExited) { Stop-Process -Id $service.Id -ErrorAction SilentlyContinue }
        if (-not $service.WaitForExit(5000)) { Write-Warning 'The fixture service did not exit within the cleanup timeout.' }
        $service.Dispose()
    }
    foreach ($containerId in $containers) {
        docker rm -f $containerId | Out-Null
        if ($LASTEXITCODE -ne 0) { Write-Warning 'The disposable PostgreSQL container could not be removed.' }
    }
    $resolved = (Resolve-Path -LiteralPath $scratch).Path
    if ($resolved -ne [IO.Path]::GetFullPath($scratchPath)) {
        throw 'The fixture directory resolved outside its expected path.'
    }
    Remove-Item -LiteralPath $resolved -Recurse -Force
}
