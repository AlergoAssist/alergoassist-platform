[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('Inspect', 'Validate')]
    [string]$Mode,

    [Parameter(Mandatory = $true)]
    [ValidateScript({ Test-Path -LiteralPath $_ -PathType Container })]
    [string]$TerraformDirectory,

    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[A-Za-z0-9._-]+$')]
    [string]$AwsProfile,

    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[0-9]{12}$')]
    [string]$ExpectedAccountId,

    [Parameter(Mandatory = $true)]
    [ValidateScript({ Test-Path -LiteralPath $_ -PathType Leaf })]
    [string]$CaCertificatePath,

    [ValidateRange(1, 65535)]
    [int]$Port = 15432,

    [ValidatePattern('^[a-z0-9-]+$')]
    [string]$AwsRegion = 'us-east-1'
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'postgres-operator-common.ps1')

$services = @('identity', 'patient', 'appointment', 'consultation')

function Invoke-AwsJson {
    param([Parameter(Mandatory = $true)][string[]]$Arguments)

    $result = & aws @Arguments 2>$null
    if ($LASTEXITCODE -ne 0) {
        throw 'AWS CLI operation failed. Stop and review credentials, permissions and connectivity.'
    }
    return ($result -join "`n")
}

function Invoke-PsqlQuery {
    param(
        [Parameter(Mandatory = $true)][string]$HostName,
        [Parameter(Mandatory = $true)][int]$LocalPort,
        [Parameter(Mandatory = $true)][string]$Username,
        [Parameter(Mandatory = $true)][string]$Password,
        [Parameter(Mandatory = $true)][string]$Database,
        [Parameter(Mandatory = $true)][string]$Query,
        [switch]$ExpectedPermissionDenied
    )

    $passwordFile = New-PostgresPasswordFile -Username $Username -Password $Password
    $errorFile = Join-Path ([System.IO.Path]::GetTempPath()) ("alergoassist-psql-validation-{0}.err" -f ([guid]::NewGuid()))
    $previousPasswordFile = $env:PGPASSFILE
    $previousPgPassword = $env:PGPASSWORD
    $previousHostAddr = $env:PGHOSTADDR
    $previousSslMode = $env:PGSSLMODE
    $previousSslRootCert = $env:PGSSLROOTCERT

    try {
        $env:PGPASSFILE = $passwordFile
        Remove-Item Env:PGPASSWORD -ErrorAction SilentlyContinue
        $env:PGHOSTADDR = '127.0.0.1'
        $env:PGSSLMODE = 'verify-full'
        $env:PGSSLROOTCERT = $CaCertificatePath

        $output = & psql `
            --host=$HostName `
            --port=$LocalPort `
            --username=$Username `
            --dbname=$Database `
            --no-psqlrc `
            --set=ON_ERROR_STOP=1 `
            --tuples-only `
            --no-align `
            --no-password `
            --command=$Query `
            2> $errorFile
        $exitCode = $LASTEXITCODE

        if ($ExpectedPermissionDenied) {
            $errorText = (Get-Content -LiteralPath $errorFile -Raw -ErrorAction SilentlyContinue).Trim()
            if ($exitCode -eq 0) {
                throw "Cross-service connection unexpectedly succeeded for database '$Database'."
            }
            if ($errorText -notmatch 'permission denied for database') {
                throw "Cross-service connection failed for an unexpected reason for database '$Database'."
            }
            return
        }

        if ($exitCode -ne 0) {
            $errorText = (Get-Content -LiteralPath $errorFile -Raw -ErrorAction SilentlyContinue).Trim()
            $category = if ($errorText -match 'password authentication failed|no password supplied') {
                'authentication'
            } elseif ($errorText -match 'certificate|SSL|TLS|server certificate') {
                'TLS'
            } elseif ($errorText -match 'could not connect|connection refused|timeout|timed out|no route') {
                'transport'
            } elseif ($errorText -match 'permission denied') {
                'authorization'
            } else {
                'postgresql'
            }
            throw "PostgreSQL validation failed for database '$Database' (category: $category)."
        }
        return ($output -join "`n").Trim()
    } finally {
        if ($null -eq $previousPasswordFile) { Remove-Item Env:PGPASSFILE -ErrorAction SilentlyContinue } else { $env:PGPASSFILE = $previousPasswordFile }
        if ($null -eq $previousPgPassword) { Remove-Item Env:PGPASSWORD -ErrorAction SilentlyContinue } else { $env:PGPASSWORD = $previousPgPassword }
        if ($null -eq $previousHostAddr) { Remove-Item Env:PGHOSTADDR -ErrorAction SilentlyContinue } else { $env:PGHOSTADDR = $previousHostAddr }
        if ($null -eq $previousSslMode) { Remove-Item Env:PGSSLMODE -ErrorAction SilentlyContinue } else { $env:PGSSLMODE = $previousSslMode }
        if ($null -eq $previousSslRootCert) { Remove-Item Env:PGSSLROOTCERT -ErrorAction SilentlyContinue } else { $env:PGSSLROOTCERT = $previousSslRootCert }
        Remove-Item -LiteralPath $passwordFile,$errorFile -Force -ErrorAction SilentlyContinue
    }
}

function Get-Handoff {
    $handoffJson = & terraform "-chdir=$TerraformDirectory" output -json handoff 2>$null
    if ($LASTEXITCODE -ne 0) {
        throw 'Unable to read Terraform handoff.'
    }
    return ($handoffJson -join "`n") | ConvertFrom-Json
}

function Get-SecretPassword {
    param([Parameter(Mandatory = $true)][string]$SecretArn)

    $secretJson = Invoke-AwsJson -Arguments @(
        'secretsmanager', 'get-secret-value', '--secret-id', $SecretArn,
        '--query', 'SecretString', '--output', 'text', '--no-cli-pager'
    )
    $secret = $secretJson | ConvertFrom-Json
    $password = [string]$secret.db_password
    if ([string]::IsNullOrWhiteSpace($password)) {
        throw 'The runtime secret does not contain db_password.'
    }
    return $password
}

function Get-AdminSecret {
    param([Parameter(Mandatory = $true)][string]$SecretArn)

    $secretJson = Invoke-AwsJson -Arguments @(
        'secretsmanager', 'get-secret-value', '--secret-id', $SecretArn,
        '--query', 'SecretString', '--output', 'text', '--no-cli-pager'
    )
    $secret = $secretJson | ConvertFrom-Json
    if ([string]::IsNullOrWhiteSpace([string]$secret.username) -or [string]::IsNullOrWhiteSpace([string]$secret.password)) {
        throw 'The administrator secret does not contain username and password.'
    }
    return $secret
}

if (-not (Get-Command aws -ErrorAction SilentlyContinue) -or -not (Get-Command terraform -ErrorAction SilentlyContinue) -or -not (Get-Command psql -ErrorAction SilentlyContinue)) {
    throw 'AWS CLI, Terraform and psql are required.'
}

$previousProfile = $env:AWS_PROFILE
$previousRegion = $env:AWS_REGION
$env:AWS_PROFILE = $AwsProfile
$env:AWS_REGION = $AwsRegion

try {
    $accountId = Invoke-AwsJson -Arguments @('sts', 'get-caller-identity', '--query', 'Account', '--output', 'text', '--no-cli-pager')
    if ($accountId.Trim() -ne $ExpectedAccountId) {
        throw "AWS account mismatch. Expected $ExpectedAccountId."
    }

    $handoff = Get-Handoff
    $hostName = [string]$handoff.databases.identity.host
    $adminArn = [string]$handoff.database_admin_arns.shared
    if ([string]::IsNullOrWhiteSpace($hostName) -or [string]::IsNullOrWhiteSpace($adminArn)) {
        throw 'The handoff does not contain the RDS host and administrator secret ARN.'
    }

    $adminSecret = Get-AdminSecret -SecretArn $adminArn
    $serviceContracts = @{}
    foreach ($service in $services) {
        $contract = $handoff.logical_database_contract.PSObject.Properties[$service].Value
        $secretArn = [string]$handoff.runtime_secret_arns.PSObject.Properties[$service].Value
        if ($null -eq $contract -or [string]::IsNullOrWhiteSpace($secretArn)) {
            throw "The handoff is incomplete for $service."
        }
        $serviceContracts[$service] = [pscustomobject]@{
            Database  = [string]$contract.database
            Role      = [string]$contract.role
            SecretArn = $secretArn
        }
    }

    $inspectQuery = @'
SELECT 'roles' AS section, rolname, rolcanlogin::text, rolsuper::text, rolcreatedb::text, rolcreaterole::text, rolinherit::text
FROM pg_roles
WHERE rolname IN ('identity_app','patient_app','appointment_app','consultation_app')
UNION ALL
SELECT 'databases', datname, pg_get_userbyid(datdba), '', '', '', ''
FROM pg_database
WHERE datname IN ('identity_db','patient_db','appointment_db','consultation_db')
ORDER BY section, rolname;

SELECT CASE
         WHEN member.rolname = 'alergo_admin'
          AND parent.rolname IN ('identity_app','patient_app','appointment_app','consultation_app')
          AND m.admin_option
          AND m.set_option
          AND NOT m.inherit_option
         THEN 'administrative'
         WHEN member.rolname IN ('identity_app','patient_app','appointment_app','consultation_app')
          AND parent.rolname IN ('identity_app','patient_app','appointment_app','consultation_app')
         THEN 'unauthorized_cross_service'
         ELSE 'other'
       END AS membership_type,
       member.rolname AS member,
       parent.rolname AS granted_role,
       m.admin_option,
       m.inherit_option,
       m.set_option
FROM pg_auth_members m
JOIN pg_roles parent ON parent.oid = m.roleid
JOIN pg_roles member ON member.oid = m.member
WHERE member.rolname IN ('alergo_admin','identity_app','patient_app','appointment_app','consultation_app');

SELECT r.rolname, d.datname, has_database_privilege(r.rolname, d.datname, 'CONNECT') AS can_connect
FROM pg_roles r
CROSS JOIN pg_database d
WHERE r.rolname IN ('identity_app','patient_app','appointment_app','consultation_app')
  AND d.datname IN ('identity_db','patient_db','appointment_db','consultation_db')
ORDER BY r.rolname, d.datname;
'@

    $inspectResult = Invoke-PsqlQuery -HostName $hostName -LocalPort $Port -Username ([string]$adminSecret.username) -Password ([string]$adminSecret.password) -Database 'postgres' -Query $inspectQuery
    Write-Output $inspectResult

    if ($Mode -eq 'Inspect') {
        Write-Output 'Inspect completed without modifying PostgreSQL.'
        return
    }

    $passwords = @{}
    foreach ($service in $services) {
        $passwords[$service] = Get-SecretPassword -SecretArn $serviceContracts[$service].SecretArn
    }

    foreach ($service in $services) {
        $contract = $serviceContracts[$service]
        $ownResult = Invoke-PsqlQuery -HostName $hostName -LocalPort $Port -Username $contract.Role -Password $passwords[$service] -Database $contract.Database -Query "SELECT current_user, current_database(), (SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid());"
        if ($ownResult -notmatch "^$([regex]::Escape($contract.Role))\|$([regex]::Escape($contract.Database))\|t$") {
            throw "Own connection validation failed for $service."
        }
        Write-Output "$service own connection: PASS"
    }

    foreach ($source in $services) {
        foreach ($target in $services) {
            if ($source -eq $target) { continue }
            Invoke-PsqlQuery -HostName $hostName -LocalPort $Port -Username $serviceContracts[$source].Role -Password $passwords[$source] -Database $serviceContracts[$target].Database -Query 'SELECT 1;' -ExpectedPermissionDenied
            Write-Output "$source -> $target CONNECT denied: PASS"
        }
    }
} finally {
    if ($null -eq $previousProfile) { Remove-Item Env:AWS_PROFILE -ErrorAction SilentlyContinue } else { $env:AWS_PROFILE = $previousProfile }
    if ($null -eq $previousRegion) { Remove-Item Env:AWS_REGION -ErrorAction SilentlyContinue } else { $env:AWS_REGION = $previousRegion }
}
