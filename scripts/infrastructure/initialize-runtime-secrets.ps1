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
    [ValidateScript({ Test-Path -LiteralPath $_ -PathType Container })]
    [string]$MaterialDirectory,

    [switch]$PatientIdentityPrivateCa,

    [ValidateScript({ Test-Path -LiteralPath $_ -PathType Leaf })]
    [string]$IdentityBootstrapPasswordFile,

    [switch]$RemoveIdentityBootstrapPassword,

    [ValidatePattern('^[a-z0-9-]+$')]
    [string]$AwsRegion = 'us-east-1',

    [ValidateSet('identity', 'patient', 'appointment', 'consultation')]
    [string[]]$Services = @('identity', 'patient', 'appointment', 'consultation')
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Invoke-AwsJson {
    param([Parameter(Mandatory = $true)][string[]]$Arguments)

    $result = & aws @Arguments 2>$null
    if ($LASTEXITCODE -ne 0) {
        throw 'AWS CLI operation failed. Stop and review credentials, permissions and connectivity.'
    }
    return ($result -join "`n")
}

function Protect-SecretFile {
    param([Parameter(Mandatory = $true)][string]$Path)

    if ($IsWindows) {
        $acl = New-Object System.Security.AccessControl.FileSecurity
        $acl.SetAccessRuleProtection($true, $false)
        $identity = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
        $rule = New-Object System.Security.AccessControl.FileSystemAccessRule(
            $identity,
            [System.Security.AccessControl.FileSystemRights]::FullControl,
            [System.Security.AccessControl.AccessControlType]::Allow
        )
        $acl.AddAccessRule($rule)
        [System.IO.FileSystemAclExtensions]::SetAccessControl([System.IO.FileInfo]::new($Path), $acl)
    } else {
        & chmod 600 -- $Path
        if ($LASTEXITCODE -ne 0) {
            throw 'Unable to restrict permissions on the temporary secret file.'
        }
    }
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
    if ([string]::IsNullOrWhiteSpace($secretJson) -or $secretJson.Trim() -eq 'None') {
        throw "Secret '$SecretArn' has an empty AWSCURRENT value. Stop for manual review."
    }

    try {
        $document = ($secretJson -join "`n") | ConvertFrom-Json
    } catch {
        throw "Secret '$SecretArn' does not contain a valid JSON object."
    }
    if ($null -eq $document -or $document -isnot [pscustomobject]) {
        throw "Secret '$SecretArn' does not contain a valid JSON object."
    }

    return [pscustomobject]@{ HasCurrent = $true; Document = $document }
}

function Get-SecretField {
    param(
        [Parameter(Mandatory = $true)][pscustomobject]$Document,
        [Parameter(Mandatory = $true)][string]$Field
    )

    return $Document.PSObject.Properties[$Field]
}

function Assert-FieldValue {
    param(
        [Parameter(Mandatory = $true)][string]$Service,
        [Parameter(Mandatory = $true)][string]$Field,
        [Parameter(Mandatory = $true)][string]$Value
    )

    if ([string]::IsNullOrWhiteSpace($Value)) {
        throw "$Service secret field '$Field' is empty."
    }

    switch ($Field) {
        'jwt_private_pem' {
            $privateKeyMarker = '-----BEGIN ' + 'PRIVATE KEY-----'
            if ($Value -notmatch [regex]::Escape($privateKeyMarker)) { throw "$Service secret field '$Field' is not PKCS#8 PEM." }
        }
        'jwt_public_pem' {
            if ($Value -notmatch '-----BEGIN PUBLIC KEY-----') { throw "$Service secret field '$Field' is not X.509 public-key PEM." }
        }
        'rds_ca_pem' {
            if ($Value -notmatch '-----BEGIN CERTIFICATE-----') { throw "$Service secret field '$Field' is not a CA PEM bundle." }
        }
        'server_keystore_b64' {
            try { $null = [Convert]::FromBase64String($Value) } catch { throw "$Service secret field '$Field' is not valid base64." }
        }
        default { }
    }
}

function Get-MaterialValue {
    param(
        [Parameter(Mandatory = $true)][string]$Service,
        [Parameter(Mandatory = $true)][string]$Field
    )

    $candidates = @(
        (Join-Path (Join-Path $MaterialDirectory 'shared') $Field),
        (Join-Path (Join-Path $MaterialDirectory $Service) $Field)
    )
    $path = $candidates | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
    if ($null -eq $path) {
        throw "Missing operator-provided material for $Service/$Field. No secret was written."
    }

    $value = [IO.File]::ReadAllText($path)
    if ($Field -eq 'server_keystore_b64') {
        $value = $value -replace '\s', ''
    } else {
        $value = $value.TrimEnd("`r", "`n")
    }
    Assert-FieldValue -Service $Service -Field $Field -Value $value
    return $value
}

if (-not (Get-Command aws -ErrorAction SilentlyContinue)) { throw 'AWS CLI is required.' }
if (-not (Get-Command terraform -ErrorAction SilentlyContinue)) { throw 'Terraform is required to read the handoff output.' }

$previousProfile = $env:AWS_PROFILE
$previousRegion = $env:AWS_REGION
$env:AWS_PROFILE = $AwsProfile
$env:AWS_REGION = $AwsRegion

$requiredFields = [ordered]@{
    identity    = @('db_password', 'jwt_public_pem', 'rds_ca_pem', 'server_keystore_b64', 'server_keystore_password', 'jwt_private_pem', 'ad_truststore_b64', 'ad_truststore_password', 'ad_bind_principal', 'ad_bind_password')
    patient     = @('db_password', 'jwt_public_pem', 'rds_ca_pem', 'server_keystore_b64', 'server_keystore_password')
    appointment = @('db_password', 'jwt_public_pem', 'rds_ca_pem', 'server_keystore_b64', 'server_keystore_password', 'identity_tls_truststore_b64', 'identity_tls_truststore_password')
    consultation = @('db_password', 'jwt_public_pem', 'rds_ca_pem', 'server_keystore_b64', 'server_keystore_password', 'appointment_tls_truststore_b64', 'grpc_certificate_pem', 'grpc_private_key_pem', 'consultation_grpc_ca_pem')
}
if ($PatientIdentityPrivateCa) {
    $requiredFields.patient += @('identity_tls_truststore_b64', 'identity_tls_truststore_password')
}
if (-not [string]::IsNullOrWhiteSpace($IdentityBootstrapPasswordFile)) {
    $requiredFields.identity += 'identity_bootstrap_password'
}

try {
    $accountId = Invoke-AwsJson -Arguments @('sts', 'get-caller-identity', '--query', 'Account', '--output', 'text', '--no-cli-pager')
    if ($accountId.Trim() -ne $ExpectedAccountId) { throw "AWS account mismatch. Expected $ExpectedAccountId." }

    $handoffJson = & terraform "-chdir=$TerraformDirectory" output -json handoff 2>$null
    if ($LASTEXITCODE -ne 0) { throw 'Unable to read Terraform handoff. No secret operation was attempted.' }
    $handoff = ($handoffJson -join "`n") | ConvertFrom-Json

    foreach ($service in $Services) {
        $secretArn = [string]$handoff.runtime_secret_arns.PSObject.Properties[$service].Value
        if ($secretArn -notmatch '^arn:aws:secretsmanager:[^:]+:[0-9]{12}:secret:.+$') {
            throw "Incomplete runtime secret ARN for $service. No secret operation was attempted."
        }

        $state = Get-SecretDocument -SecretArn $secretArn
        $document = $state.Document
        $changed = $false

        if ($service -eq 'identity' -and $RemoveIdentityBootstrapPassword) {
            $bootstrapProperty = Get-SecretField -Document $document -Field 'identity_bootstrap_password'
            if ($null -ne $bootstrapProperty) {
                $document.PSObject.Properties.Remove('identity_bootstrap_password')
                $changed = $true
            }
        }

        foreach ($field in $requiredFields[$service]) {
            $property = Get-SecretField -Document $document -Field $field
            if ($null -ne $property) {
                Assert-FieldValue -Service $service -Field $field -Value ([string]$property.Value)
                continue
            }

            if ($field -eq 'db_password') {
                throw "$service secret is missing db_password. Existing database passwords are never generated by this script."
            }

            if ($field -eq 'identity_bootstrap_password') {
                if ($service -ne 'identity') {
                    throw 'Identity bootstrap password can only be added to the identity secret.'
                }
                $value = [IO.File]::ReadAllText($IdentityBootstrapPasswordFile).TrimEnd("`r", "`n")
                if ($value.Length -lt 15 -or $value.Length -gt 128) {
                    throw 'Identity bootstrap password must contain 15 to 128 characters.'
                }
                $document | Add-Member -MemberType NoteProperty -Name $field -Value $value
                $changed = $true
                continue
            }

            $document | Add-Member -MemberType NoteProperty -Name $field -Value (Get-MaterialValue -Service $service -Field $field)
            $changed = $true
        }

        if (-not $changed) {
            Write-Output "${service}: all required runtime fields already exist; no write performed."
            continue
        }

        $temporarySecret = [IO.Path]::GetTempFileName()
        try {
            $secretJson = $document | ConvertTo-Json -Depth 30 -Compress
            [IO.File]::WriteAllText($temporarySecret, $secretJson, [Text.UTF8Encoding]::new($false))
            Protect-SecretFile -Path $temporarySecret
            $null = Invoke-AwsJson -Arguments @(
                'secretsmanager', 'put-secret-value', '--secret-id', $secretArn,
                '--secret-string', "file://$temporarySecret", '--query', 'ARN',
                '--output', 'text', '--no-cli-pager'
            )
            Write-Output "${service}: missing runtime fields initialized."
        } finally {
            Remove-Item -LiteralPath $temporarySecret -Force -ErrorAction SilentlyContinue
        }
    }
} finally {
    if ($null -eq $previousProfile) { Remove-Item Env:AWS_PROFILE -ErrorAction SilentlyContinue } else { $env:AWS_PROFILE = $previousProfile }
    if ($null -eq $previousRegion) { Remove-Item Env:AWS_REGION -ErrorAction SilentlyContinue } else { $env:AWS_REGION = $previousRegion }
}
