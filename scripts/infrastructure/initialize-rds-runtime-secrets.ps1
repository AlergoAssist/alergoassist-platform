[CmdletBinding()]
param(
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
    [ValidateScript({
        $parent = Split-Path -Parent $_
        if ([string]::IsNullOrWhiteSpace($parent)) { return $true }
        return Test-Path -LiteralPath $parent -PathType Container
    })]
    [string]$ServiceMapPath,

    [ValidatePattern('^[a-z0-9-]+$')]
    [string]$AwsRegion = 'us-east-1'
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Protect-SecretFile {
    param([Parameter(Mandatory = $true)][string]$Path)

    if ($IsWindows) {
        $acl = Get-Acl -LiteralPath $Path
        $acl.SetAccessRuleProtection($true, $false)
        $identity = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
        $rule = New-Object System.Security.AccessControl.FileSystemAccessRule(
            $identity,
            [System.Security.AccessControl.FileSystemRights]::FullControl,
            [System.Security.AccessControl.AccessControlType]::Allow
        )
        $acl.SetAccessRule($rule)
        Set-Acl -LiteralPath $Path -AclObject $acl
    } else {
        & chmod 600 -- $Path
        if ($LASTEXITCODE -ne 0) {
            throw 'Unable to restrict permissions on the temporary secret file.'
        }
    }
}

function Invoke-AwsJson {
    param([Parameter(Mandatory = $true)][string[]]$Arguments)

    $result = & aws @Arguments 2>$null
    if ($LASTEXITCODE -ne 0) {
        throw 'AWS CLI operation failed. Stop and review credentials, permissions and connectivity.'
    }
    return ($result -join "`n")
}

function Get-SecretDocument {
    param([Parameter(Mandatory = $true)][string]$SecretArn)

    $versionJson = Invoke-AwsJson -Arguments @(
        'secretsmanager', 'describe-secret', '--secret-id', $SecretArn,
        '--query', 'VersionIdsToStages', '--output', 'json', '--no-cli-pager'
    )

    if ([string]::IsNullOrWhiteSpace($versionJson) -or $versionJson.Trim() -eq 'null') {
        return [pscustomobject]@{ HasCurrent = $false; Document = [pscustomobject]@{} }
    }

    $versions = $versionJson | ConvertFrom-Json
    if ($null -eq $versions) {
        return [pscustomobject]@{ HasCurrent = $false; Document = [pscustomobject]@{} }
    }

    $versionProperties = @($versions.PSObject.Properties)

    if ($versionProperties.Count -eq 0) {
        return [pscustomobject]@{ HasCurrent = $false; Document = [pscustomobject]@{} }
    }

    $hasCurrent = $false
    foreach ($version in $versionProperties) {
        if (@($version.Value) -contains 'AWSCURRENT') {
            $hasCurrent = $true
            break
        }
    }
    if (-not $hasCurrent) {
        throw "Secret '$SecretArn' has versions but no AWSCURRENT version. Stop for manual review."
    }

    $secretJson = Invoke-AwsJson -Arguments @(
        'secretsmanager', 'get-secret-value', '--secret-id', $SecretArn,
        '--query', 'SecretString', '--output', 'text', '--no-cli-pager'
    )
    if ([string]::IsNullOrWhiteSpace($secretJson)) {
        throw "Secret '$SecretArn' has an empty AWSCURRENT value. Stop for manual review."
    }

    return [pscustomobject]@{
        HasCurrent = $true
        Document   = $secretJson | ConvertFrom-Json
    }
}

function New-DatabasePassword {
    $bytes = New-Object byte[] 32
    $generator = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $generator.GetBytes($bytes)
        return [Convert]::ToBase64String($bytes)
    } finally {
        $generator.Dispose()
    }
}

if (-not (Get-Command aws -ErrorAction SilentlyContinue)) {
    throw 'AWS CLI is required.'
}
if (-not (Get-Command terraform -ErrorAction SilentlyContinue)) {
    throw 'Terraform is required to read the handoff output.'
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

    $handoffJson = & terraform "-chdir=$TerraformDirectory" output -json handoff 2>$null
    if ($LASTEXITCODE -ne 0) {
        throw 'Unable to read Terraform handoff. No secret operation was attempted.'
    }
    $handoff = ($handoffJson -join "`n") | ConvertFrom-Json

    $services = @('identity', 'patient', 'appointment', 'consultation')
    $serviceMap = foreach ($service in $services) {
        $contract = $handoff.logical_database_contract.PSObject.Properties[$service].Value
        $secretArn = [string]$handoff.runtime_secret_arns.PSObject.Properties[$service].Value
        if ($null -eq $contract -or $secretArn -notmatch '^arn:aws:secretsmanager:[^:]+:[0-9]{12}:secret:.+$') {
            throw "Incomplete handoff contract for $service. No secret operation was attempted."
        }

        [pscustomobject]@{
            service    = $service
            database   = [string]$contract.database
            role       = [string]$contract.role
            secret_arn = $secretArn
        }
    }

    $serviceMap | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $ServiceMapPath -Encoding utf8

    $secretStates = foreach ($entry in $serviceMap) {
        [pscustomobject]@{
            Entry = $entry
            State = Get-SecretDocument -SecretArn $entry.secret_arn
        }
    }

    foreach ($secretStateEntry in $secretStates) {
        $entry = $secretStateEntry.Entry
        $secretState = $secretStateEntry.State
        $existingPassword = $secretState.Document.PSObject.Properties['db_password']
        if ($null -ne $existingPassword -and -not [string]::IsNullOrWhiteSpace([string]$existingPassword.Value)) {
            Write-Output "$($entry.service): existing db_password preserved."
            continue
        }

        $secretState.Document | Add-Member -MemberType NoteProperty -Name db_password -Value (New-DatabasePassword) -Force
        $temporarySecret = [IO.Path]::GetTempFileName()
        try {
            $secretJson = $secretState.Document | ConvertTo-Json -Depth 20 -Compress
            [IO.File]::WriteAllText($temporarySecret, $secretJson, [Text.UTF8Encoding]::new($false))
            Protect-SecretFile -Path $temporarySecret

            $null = Invoke-AwsJson -Arguments @(
                'secretsmanager', 'put-secret-value', '--secret-id', $entry.secret_arn,
                '--secret-string', "file://$temporarySecret", '--query', 'ARN',
                '--output', 'text', '--no-cli-pager'
            )
            Write-Output "$($entry.service): db_password initialized."
        } finally {
            Remove-Item -LiteralPath $temporarySecret -Force -ErrorAction SilentlyContinue
        }
    }
} finally {
    if ($null -eq $previousProfile) { Remove-Item Env:AWS_PROFILE -ErrorAction SilentlyContinue } else { $env:AWS_PROFILE = $previousProfile }
    if ($null -eq $previousRegion) { Remove-Item Env:AWS_REGION -ErrorAction SilentlyContinue } else { $env:AWS_REGION = $previousRegion }
}
