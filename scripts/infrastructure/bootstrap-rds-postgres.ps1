[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('qa', 'prod')]
    [string]$Environment,

    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[A-Za-z0-9.-]+$')]
    [string]$RdsEndpoint,

    [Parameter(Mandatory = $true)]
    [ValidatePattern('^arn:aws:secretsmanager:[^:]+:[0-9]{12}:secret:.+$')]
    [string]$AdminSecretArn,

    [Parameter(Mandatory = $true)]
    [ValidateScript({ Test-Path -LiteralPath $_ -PathType Leaf })]
    [string]$ServiceSecretMapPath,

    [Parameter(Mandatory = $true)]
    [ValidateScript({ Test-Path -LiteralPath $_ -PathType Leaf })]
    [string]$CaCertificatePath,

    [ValidateRange(1, 65535)]
    [int]$Port = 5432,

    [string]$AdminDatabase = 'postgres',

    [switch]$Diagnostic
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'postgres-operator-common.ps1')

function Invoke-SecretValue {
    param([Parameter(Mandatory = $true)][string]$SecretArn)

    $secretJson = & aws secretsmanager get-secret-value `
        --secret-id $SecretArn `
        --query SecretString `
        --output text `
        --no-cli-pager 2>$null

    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace(($secretJson -join ''))) {
        throw 'Unable to read the requested Secrets Manager value.'
    }

    try {
        return ($secretJson -join "`n") | ConvertFrom-Json
    } catch {
        throw 'The Secrets Manager value is not valid JSON.'
    }
}

function Assert-SafeIdentifier {
    param([Parameter(Mandatory = $true)][string]$Value, [Parameter(Mandatory = $true)][string]$Field)

    if ($Value -notmatch '^[a-z][a-z0-9_]{0,62}$') {
        throw "$Field must be a lower-case PostgreSQL identifier."
    }
}

function ConvertTo-PsqlSetCommand {
    param([Parameter(Mandatory = $true)][string]$Name, [Parameter(Mandatory = $true)][string]$Value)

    if ($Value.IndexOf([char]0) -ge 0 -or $Value -match '[\r\n]') {
        throw "$Name contains unsupported control characters."
    }

    $escapedValue = $Value.Replace('\', '\\').Replace("'", "''")
    return "\set $Name '$escapedValue'"
}

function Get-SafePsqlFailureCategory {
    param([AllowNull()][string]$ErrorText)

    if ($ErrorText -match 'password authentication failed|no password supplied|PGPASSFILE') {
        return 'authentication'
    }
    if ($ErrorText -match 'certificate|SSL|TLS|server certificate') {
        return 'tls'
    }
    if ($ErrorText -match 'could not translate host|name or service not known|could not connect|connection refused|timeout|timed out|no route') {
        return 'connection'
    }
    if ($ErrorText -match '(?m)^(ERROR|FATAL|PANIC):') {
        return 'sql_execution'
    }
    return 'psql_process_no_diagnostic'
}

function Invoke-PostgresScript {
    param(
        [Parameter(Mandatory = $true)][string]$Password,
        [Parameter(Mandatory = $true)][string]$Username,
        [Parameter(Mandatory = $true)][string]$Database,
        [Parameter(Mandatory = $true)][string]$Sql,
        [Parameter(Mandatory = $true)][string]$Operation,
        [switch]$Diagnostic
    )

    $passwordFile = $null
    $errorFile = Join-Path ([System.IO.Path]::GetTempPath()) ("alergoassist-psql-error-{0}.tmp" -f ([guid]::NewGuid()))
    try {
        # El archivo temporal evita exponer la credencial en argumentos o variables Terraform.
        $passwordFile = New-PostgresPasswordFile -Username $Username -Password $Password
        $previousPasswordFile = $env:PGPASSFILE
        $previousPgPassword = $env:PGPASSWORD
        $previousSslMode = $env:PGSSLMODE
        $previousSslRootCert = $env:PGSSLROOTCERT
        $env:PGPASSFILE = $passwordFile
        Remove-Item Env:PGPASSWORD -ErrorAction SilentlyContinue
        $env:PGSSLMODE = 'verify-full'
        $env:PGSSLROOTCERT = $CaCertificatePath
        $effectiveSql = if ($Diagnostic) { "\set VERBOSITY sqlstate`n$Sql" } else { $Sql }
        $processInvocationFailed = $false
        try {
            $null = $effectiveSql | & psql `
                --host=$RdsEndpoint `
                --port=$Port `
                --username=$Username `
                --dbname=$Database `
                --set=ON_ERROR_STOP=1 `
                --no-psqlrc `
                --no-password `
                --quiet 2> $errorFile
            $exitCode = $LASTEXITCODE
        } catch {
            $processInvocationFailed = $true
            $exitCode = -1
        }

        if ($processInvocationFailed -or $exitCode -ne 0) {
            if ($Diagnostic) {
                $errorText = Get-Content -LiteralPath $errorFile -Raw -ErrorAction SilentlyContinue
                $sqlStateMatch = [regex]::Match($errorText, '(?m)^(?:ERROR|FATAL|PANIC):\s*([0-9A-Z]{5})(?::|\s|$)')
                $sqlState = if ($sqlStateMatch.Success) { $sqlStateMatch.Groups[1].Value } else { 'unknown' }
                $category = if ($processInvocationFailed) { 'process_invocation' } else { Get-SafePsqlFailureCategory -ErrorText $errorText }
                throw "PostgreSQL bootstrap failed during '$Operation' on database '$Database' (category $category, SQLSTATE $sqlState, exit_code $exitCode)."
            }
            throw "PostgreSQL bootstrap failed for database '$Database'."
        }
    } finally {
        if ($null -eq $previousPasswordFile) {
            Remove-Item Env:PGPASSFILE -ErrorAction SilentlyContinue
        } else {
            $env:PGPASSFILE = $previousPasswordFile
        }
        if ($null -eq $previousPgPassword) {
            Remove-Item Env:PGPASSWORD -ErrorAction SilentlyContinue
        } else {
            $env:PGPASSWORD = $previousPgPassword
        }
        if ($null -eq $previousSslMode) {
            Remove-Item Env:PGSSLMODE -ErrorAction SilentlyContinue
        } else {
            $env:PGSSLMODE = $previousSslMode
        }
        if ($null -eq $previousSslRootCert) {
            Remove-Item Env:PGSSLROOTCERT -ErrorAction SilentlyContinue
        } else {
            $env:PGSSLROOTCERT = $previousSslRootCert
        }
        if ($null -ne $passwordFile) {
            Remove-Item -LiteralPath $passwordFile -Force -ErrorAction SilentlyContinue
        }
        Remove-Item -LiteralPath $errorFile -Force -ErrorAction SilentlyContinue
    }
}

if (-not (Get-Command aws -ErrorAction SilentlyContinue)) {
    throw 'AWS CLI is required on the approved private operator host.'
}
if (-not (Get-Command psql -ErrorAction SilentlyContinue)) {
    throw 'psql is required on the approved private operator host.'
}

$adminSecret = Invoke-SecretValue -SecretArn $AdminSecretArn
$adminUsername = [string]$adminSecret.username
$adminPassword = [string]$adminSecret.password
if ([string]::IsNullOrWhiteSpace($adminUsername) -or [string]::IsNullOrWhiteSpace($adminPassword)) {
    throw 'The RDS administrator secret must contain username and password fields.'
}
if ($adminUsername -ne 'alergo_admin') {
    throw 'The RDS administrator secret username does not match the approved bootstrap contract.'
}

$serviceDefinitions = Get-Content -LiteralPath $ServiceSecretMapPath -Raw | ConvertFrom-Json
if ($serviceDefinitions -isnot [System.Collections.IEnumerable] -or $serviceDefinitions -is [string]) {
    throw 'The service secret map must be a JSON array.'
}

$services = @($serviceDefinitions)
if ($services.Count -eq 0) {
    throw 'The service secret map must contain at least one service.'
}

$seenServices = @{}
$bootstrapItems = @()
foreach ($service in $services) {
    $serviceName = [string]$service.service
    $databaseName = [string]$service.database
    $roleName = [string]$service.role
    $secretArn = [string]$service.secret_arn

    if ($serviceName -eq 'consultation' -and $Environment -ne 'qa') {
        throw 'Consultation bootstrap is supported only for the QA environment.'
    }

    Assert-SafeIdentifier -Value $serviceName -Field 'service'
    Assert-SafeIdentifier -Value $databaseName -Field 'database'
    Assert-SafeIdentifier -Value $roleName -Field 'role'
    if ($seenServices.ContainsKey($serviceName) -or $secretArn -notmatch '^arn:aws:secretsmanager:[^:]+:[0-9]{12}:secret:.+$') {
        throw 'The service secret map contains a duplicate service or invalid secret ARN.'
    }
    $seenServices[$serviceName] = $true

    $serviceSecret = Invoke-SecretValue -SecretArn $secretArn
    $servicePassword = [string]$serviceSecret.db_password
    if ([string]::IsNullOrWhiteSpace($servicePassword)) {
        throw "The runtime secret for '$serviceName' must contain db_password."
    }

    $bootstrapItems += [pscustomobject]@{
        Service  = $serviceName
        Database = $databaseName
        Role     = $roleName
        Password = $servicePassword
    }
}

$roleCommands = @(
    '\set ON_ERROR_STOP on'
)
foreach ($item in $bootstrapItems) {
    $roleCommands += ConvertTo-PsqlSetCommand -Name 'role_name' -Value $item.Role
    $roleCommands += ConvertTo-PsqlSetCommand -Name 'role_password' -Value $item.Password
    $roleCommands += @"
SELECT format('CREATE ROLE %I LOGIN NOCREATEDB NOCREATEROLE', :'role_name')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'role_name') \gexec
ALTER ROLE :"role_name" LOGIN NOCREATEDB NOCREATEROLE NOINHERIT;
ALTER ROLE :"role_name" PASSWORD :'role_password';
"@
    $roleCommands += @"
DO `$security_check`$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM pg_roles
        WHERE rolname = '$($item.Role)'
          AND (rolsuper OR rolreplication)
    ) THEN
        RAISE EXCEPTION 'Role security attributes are not restricted';
    END IF;
END
`$security_check`$;
"@
}
Invoke-PostgresScript -Password $adminPassword -Username $adminUsername -Database $AdminDatabase -Sql ($roleCommands -join "`n") -Operation 'role reconciliation' -Diagnostic:$Diagnostic

$allRoles = @($bootstrapItems | ForEach-Object { $_.Role })
$adminMembershipCommands = @('\set ON_ERROR_STOP on')
foreach ($role in $allRoles) {
    $adminMembershipCommands += "GRANT `"$role`" TO `"$adminUsername`" WITH ADMIN TRUE, SET TRUE, INHERIT FALSE;"
}
Invoke-PostgresScript -Password $adminPassword -Username $adminUsername -Database $AdminDatabase -Sql ($adminMembershipCommands -join "`n") -Operation 'administrative role membership reconciliation' -Diagnostic:$Diagnostic

foreach ($item in $bootstrapItems) {
    $databaseCommands = @(
        '\set ON_ERROR_STOP on',
        (ConvertTo-PsqlSetCommand -Name 'database_name' -Value $item.Database),
        (ConvertTo-PsqlSetCommand -Name 'role_name' -Value $item.Role),
        "SELECT format('CREATE DATABASE %I OWNER %I TEMPLATE template0', :'database_name', :'role_name') WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = :'database_name') \gexec",
        'ALTER DATABASE :"database_name" OWNER TO :"role_name";',
        'REVOKE ALL ON DATABASE :"database_name" FROM PUBLIC;',
        'GRANT CONNECT ON DATABASE :"database_name" TO :"role_name";'
    )
    foreach ($otherRole in $allRoles) {
        if ($otherRole -ne $item.Role) {
            $databaseCommands += "REVOKE CONNECT ON DATABASE `"$($item.Database)`" FROM `"$otherRole`";"
        }
    }
    Invoke-PostgresScript -Password $adminPassword -Username $adminUsername -Database $AdminDatabase -Sql ($databaseCommands -join "`n") -Operation "database reconciliation for $($item.Service)" -Diagnostic:$Diagnostic

    $schemaCommands = @(
        '\set ON_ERROR_STOP on',
        (ConvertTo-PsqlSetCommand -Name 'role_name' -Value $item.Role),
        'REVOKE ALL ON SCHEMA public FROM PUBLIC;',
        'GRANT USAGE, CREATE ON SCHEMA public TO :"role_name";',
        'REVOKE ALL ON ALL TABLES IN SCHEMA public FROM PUBLIC;',
        'REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM PUBLIC;',
        'REVOKE ALL ON ALL FUNCTIONS IN SCHEMA public FROM PUBLIC;'
    )
    foreach ($otherRole in $allRoles) {
        if ($otherRole -ne $item.Role) {
            $schemaCommands += "REVOKE ALL ON SCHEMA public FROM `"$otherRole`";"
            $schemaCommands += "REVOKE ALL ON ALL TABLES IN SCHEMA public FROM `"$otherRole`";"
            $schemaCommands += "REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM `"$otherRole`";"
            $schemaCommands += "REVOKE ALL ON ALL FUNCTIONS IN SCHEMA public FROM `"$otherRole`";"
        }
    }
    Invoke-PostgresScript -Password $adminPassword -Username $adminUsername -Database $item.Database -Sql ($schemaCommands -join "`n") -Operation "schema reconciliation for $($item.Service)" -Diagnostic:$Diagnostic
}

$membershipCommands = @('\set ON_ERROR_STOP on')
foreach ($grantee in $allRoles) {
    foreach ($role in $allRoles) {
        if ($grantee -ne $role) {
            $membershipCommands += "REVOKE `"$role`" FROM `"$grantee`";"
        }
    }
}
$roleListSql = ($allRoles | ForEach-Object { "'$($_.Replace("'", "''"))'" }) -join ', '
$membershipCommands += @"
DO `$membership_check`$
BEGIN
    IF (
        SELECT count(*)
        FROM pg_auth_members m
        JOIN pg_roles member ON member.oid = m.member
        JOIN pg_roles granted_role ON granted_role.oid = m.roleid
        WHERE member.rolname = '$adminUsername'
          AND granted_role.rolname IN ($roleListSql)
          AND m.admin_option
          AND m.set_option
          AND NOT m.inherit_option
    ) <> $($allRoles.Count) THEN
        RAISE EXCEPTION 'Administrative role membership options are not reconciled';
    END IF;

    IF EXISTS (
        SELECT 1
        FROM pg_auth_members m
        JOIN pg_roles member ON member.oid = m.member
        JOIN pg_roles granted_role ON granted_role.oid = m.roleid
        WHERE member.rolname IN ($roleListSql)
          AND granted_role.rolname IN ($roleListSql)
          AND member.rolname <> granted_role.rolname
    ) THEN
        RAISE EXCEPTION 'Cross-service role membership remains';
    END IF;
END
`$membership_check`$;
"@
Invoke-PostgresScript -Password $adminPassword -Username $adminUsername -Database $AdminDatabase -Sql ($membershipCommands -join "`n") -Operation 'role membership reconciliation' -Diagnostic:$Diagnostic

Write-Output "RDS PostgreSQL bootstrap completed for $($bootstrapItems.Count) service database contract(s) in $Environment."
