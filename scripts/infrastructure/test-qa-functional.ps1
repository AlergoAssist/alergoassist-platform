[CmdletBinding()]
param(
    [string]$AwsProfile = 'alergoassist-shared',
    [string]$AwsRegion = 'us-east-1',
    [string]$BastionInstanceId = 'i-016792b0b3dfbf04a',
    [string]$BastionKeyPath = 'C:\Users\Asus\Downloads\alergoassist-bastion-key.pem',
    [string]$CaPath = 'C:\Users\Asus\AppData\Local\AlergoAssist\qa-runtime-material-staged2\certificates\qa-ca.pem',
    [string]$KnownHostsPath = [IO.Path]::Combine($env:USERPROFILE, '.ssh', 'known_hosts')
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$accountId = '763348635102'
$bastionUser = 'ec2-user'
$services = @(
    @{ Name = 'identity'; Host = 'identity.qa.alergoassist.internal'; RemotePort = 8081; LocalPort = 18081 },
    @{ Name = 'patient'; Host = 'patient.qa.alergoassist.internal'; RemotePort = 8082; LocalPort = 18082 },
    @{ Name = 'appointment'; Host = 'appointment.qa.alergoassist.internal'; RemotePort = 8083; LocalPort = 18083 }
)

$work = Join-Path ([IO.Path]::GetTempPath()) "alergoassist-qa-functional-$([guid]::NewGuid())"
$ssh = $null
$securePassword = $null
$password = $null
$accessToken = $null
$previousAwsProfile = $env:AWS_PROFILE
$previousAwsRegion = $env:AWS_REGION

function Invoke-AwsText {
    param([string[]]$Arguments)
    $result = & aws @Arguments 2>$null
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace(($result -join ''))) {
        throw 'AWS CLI read operation failed.'
    }
    return ($result -join "`n").Trim()
}
function Protect-Path {
    param([string]$Path)
    $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    & icacls.exe $Path /inheritance:r /grant:r "*${sid}:(F)" /c | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not restrict temporary file permissions.' }
}

function Get-SanitizedProcessError {
    param([string]$Path)

    $message = (Get-Content -LiteralPath $Path -Raw -ErrorAction SilentlyContinue)
    if ([string]::IsNullOrWhiteSpace($message)) { return 'no diagnostic output' }
    return (($message -replace '(?i)(password|token|secret|identity_bootstrap_password)\s*[=:].*', '$1=[REDACTED]') -replace '[\r\n]+', ' ').Trim()
}

function Invoke-SshChecked {
    param(
        [string[]]$Arguments,
        [string]$Operation
    )

    $errorFile = Join-Path $work "$([guid]::NewGuid()).ssh.stderr"
    New-Item -ItemType File -Path $errorFile -Force | Out-Null
    Protect-Path $errorFile
    try {
        & ssh.exe @Arguments 2>$errorFile | Out-Null
        $exitCode = $LASTEXITCODE
        if ($exitCode -ne 0) {
            throw "$Operation failed (exit $exitCode): $(Get-SanitizedProcessError $errorFile)"
        }
    } finally {
        Remove-Item -LiteralPath $errorFile -Force -ErrorAction SilentlyContinue
    }
}

function Invoke-QaJson {
    param(
        [hashtable]$Service,
        [string]$Path,
        [string]$Token,
        [string]$Method = 'GET',
        [string]$JsonBody,
        [string]$ExpectedStatus = '200'
    )

    $bodyFile = Join-Path $work "$([guid]::NewGuid()).body"
    $statusFile = Join-Path $work "$([guid]::NewGuid()).status"
    $errorFile = Join-Path $work "$([guid]::NewGuid()).stderr"
    New-Item -ItemType File -Path $bodyFile, $statusFile, $errorFile -Force | Out-Null
    Protect-Path $bodyFile
    Protect-Path $statusFile
    Protect-Path $errorFile

    $config = Join-Path $work "$([guid]::NewGuid()).curlrc"
    $curlCaPath = $CaPath.Replace('\', '/')
    $curlBodyPath = $bodyFile.Replace('\', '/')
    $lines = @(
        'silent',
        'show-error',
        'fail-with-body',
        'ssl-revoke-best-effort',
        "cacert = `"$curlCaPath`"",
        "resolve = `"$($Service.Host):$($Service.LocalPort):127.0.0.1`"",
        "url = `"https://$($Service.Host):$($Service.LocalPort)$Path`"",
        "request = `"$Method`"",
        'header = "X-Identity-Client: native"',
        "output = `"$curlBodyPath`"",
        "write-out = `"%{http_code}`""
    )
    if ($Token) { $lines += "header = `"Authorization: Bearer $Token`"" }
    if ($Method -ne 'GET') {
            $lines += 'header = "Content-Type: application/json"'
            $lines += 'data-binary = @-'
        }
    Set-Content -LiteralPath $config -Value $lines -Encoding ascii
    Protect-Path $config
    try {
        if ($null -ne $JsonBody) {
            $JsonBody | & curl.exe --config $config 2>$errorFile | Set-Content -LiteralPath $statusFile -Encoding ascii -NoNewline
        } else {
            & curl.exe --config $config 2>$errorFile | Set-Content -LiteralPath $statusFile -Encoding ascii -NoNewline
        }
        $curlExit = $LASTEXITCODE
        $statusRaw = Get-Content -LiteralPath $statusFile -Raw -ErrorAction SilentlyContinue
        if ($null -eq $statusRaw) {
            throw "HTTPS request failed for $($Service.Name)$Path (curl exit $curlExit, no HTTP status)."
        }
        $status = $statusRaw.Trim()
        if ($curlExit -ne 0 -or $status -ne $ExpectedStatus) {
            throw "HTTPS request failed for $($Service.Name)$Path (curl exit $curlExit, HTTP $status, expected $ExpectedStatus)."
        }
        $bodyRaw = Get-Content -LiteralPath $bodyFile -Raw -ErrorAction SilentlyContinue
        if ($null -eq $bodyRaw -or [string]::IsNullOrWhiteSpace($bodyRaw)) {
            throw "HTTPS request failed for $($Service.Name)$Path (curl exit $curlExit, empty HTTP body)."
        }
        try {
            return ($bodyRaw | ConvertFrom-Json -ErrorAction Stop)
        } catch {
            throw "HTTPS request failed for $($Service.Name)$Path (curl exit $curlExit, invalid JSON body)."
        }
    } finally {
        Remove-Item -LiteralPath $config, $bodyFile, $statusFile, $errorFile -Force -ErrorAction SilentlyContinue
    }
}

function Read-SecretText {
    param([Parameter(Mandatory = $true)][string]$Prompt)

    $secure = Read-Host $Prompt -AsSecureString
    $buffer = [IntPtr]::Zero
    try {
        $buffer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
        return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($buffer)
    } finally {
        if ($buffer -ne [IntPtr]::Zero) { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($buffer) }
        $secure.Dispose()
    }
}

function Invoke-IdentityLogin {
    param([hashtable]$Identity, [string]$Username, [string]$Password)

    $body = @{ username = $Username; password = $Password } | ConvertTo-Json -Compress
    $response = Invoke-QaJson $Identity '/api/v1/auth/login' $null 'POST' $body
    $token = [string]$response.accessToken
    if ($token -notmatch '^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$') { throw 'Identity did not return a JWT.' }
    return $token
}

function Ensure-QaDoctor {
    param([hashtable]$Identity, [string]$AdminToken)

    $doctorUsername = Read-Host 'Doctor application username'
    $firstName = Read-Host 'Doctor first name'
    $lastName = Read-Host 'Doctor last name'
    $email = Read-Host 'Doctor email'
    $directoryAccount = Read-Host 'Doctor AD UPN or sAMAccountName'
    foreach ($value in @($doctorUsername, $firstName, $lastName, $email, $directoryAccount)) {
        if ([string]::IsNullOrWhiteSpace($value)) { throw 'All Doctor registration fields are required.' }
    }

    $encoded = [Uri]::EscapeDataString($doctorUsername)
    $existing = Invoke-QaJson $Identity "/api/v1/users?search=$encoded&page=0&size=20" $AdminToken
    $matches = @($existing.content | Where-Object { $_.username -eq $doctorUsername })
    if ($matches.Count -eq 0) {
        $body = @{
            firstName = $firstName
            lastName = $lastName
            email = $email
            username = $doctorUsername
            directoryAccount = $directoryAccount
            roles = @('DOCTOR')
        } | ConvertTo-Json -Compress
        [void](Invoke-QaJson $Identity '/api/v1/users/active-directory' $AdminToken 'POST' $body '201')
        return $doctorUsername
    }

    $user = $matches[0]
    if ($user.authProvider -ne 'ACTIVE_DIRECTORY' -or $user.status -ne 'ACTIVE' -or -not (@($user.roles) -contains 'DOCTOR')) {
        throw 'Existing Doctor user is not an active AD user with the DOCTOR role.'
    }
    return $doctorUsername
}

try {
    if (-not (Test-Path -LiteralPath $BastionKeyPath -PathType Leaf)) { throw 'Bastion PEM not found.' }
    if (-not (Test-Path -LiteralPath $CaPath -PathType Leaf)) { throw 'QA CA certificate not found.' }
    if (-not (Test-Path -LiteralPath $KnownHostsPath -PathType Leaf)) { throw 'Pinned SSH known_hosts file not found.' }
    New-Item -ItemType Directory -Path $work -Force | Out-Null
    Protect-Path $work

    $env:AWS_PROFILE = $AwsProfile
    $env:AWS_REGION = $AwsRegion
    $caller = Invoke-AwsText @('sts', 'get-caller-identity', '--query', 'Account', '--output', 'text')
    if ($caller -ne $accountId) { throw 'The configured AWS profile is not the Shared account.' }
    $bastionIp = Invoke-AwsText @('ec2', 'describe-instances', '--instance-ids', $BastionInstanceId,
        '--query', 'Reservations[0].Instances[0].PublicIpAddress', '--output', 'text')
    if ($bastionIp -notmatch '^(?:\d{1,3}\.){3}\d{1,3}$') { throw 'Bastion has no valid public IPv4 address.' }

    $dnsCommand = 'for host in identity.qa.alergoassist.internal patient.qa.alergoassist.internal appointment.qa.alergoassist.internal; do getent hosts "$host" >/dev/null || exit 1; done'
    $sshCommon = @(
        '-i', $BastionKeyPath,
        '-o', 'BatchMode=yes',
        '-o', 'StrictHostKeyChecking=yes',
        '-o', "UserKnownHostsFile=$KnownHostsPath",
        '-o', 'HostKeyAlias=alergoassist-bastion'
    )
    Invoke-SshChecked ($sshCommon + @("$bastionUser@$bastionIp", $dnsCommand)) 'Private service DNS resolution from Bastion'

    $tunnelError = Join-Path $work "$([guid]::NewGuid()).tunnel.stderr"
    New-Item -ItemType File -Path $tunnelError -Force | Out-Null
    Protect-Path $tunnelError
    $forwardArgs = $sshCommon + @('-N', '-o', 'ExitOnForwardFailure=yes')
    foreach ($service in $services) {
        $forwardArgs += '-L'
        $forwardArgs += "$($service.LocalPort):$($service.Host):$($service.RemotePort)"
    }
    $forwardArgs += "$bastionUser@$bastionIp"
    $ssh = Start-Process -FilePath ssh.exe -ArgumentList $forwardArgs -PassThru -WindowStyle Hidden -RedirectStandardError $tunnelError
    Start-Sleep -Seconds 3
    if ($ssh.HasExited) {
        $exitCode = $ssh.ExitCode
        throw "SSH tunnel failed to start (exit $exitCode): $(Get-SanitizedProcessError $tunnelError)"
    }

    $identity = $services[0]
    $adminUsername = Read-Host 'Administrator application username'
    $adminPassword = Read-SecretText 'Administrator password'
    try { $adminToken = Invoke-IdentityLogin $identity $adminUsername $adminPassword } finally { $adminPassword = $null }
    $doctorUsername = Ensure-QaDoctor $identity $adminToken
    $doctorPassword = Read-SecretText 'Doctor AD password'
    try { $accessToken = Invoke-IdentityLogin $identity $doctorUsername $doctorPassword } finally { $doctorPassword = $null }
    $profile = Invoke-QaJson $identity '/api/v1/auth/me' $accessToken
    if (-not $profile.roles -or @($profile.roles).Count -eq 0) { throw 'AD user has no application roles.' }

    $patient = $services[1]
    $appointment = $services[2]
    [void](Invoke-QaJson $patient '/api/v1/patients?page=0&size=20&sort=lastName,asc' $accessToken)
    [void](Invoke-QaJson $appointment '/api/v1/appointments?page=0&size=20&sort=startAt,asc' $accessToken)
    [void](Invoke-QaJson $appointment '/api/v1/appointments/patients?page=0&size=20&search=' $accessToken)
    Write-Output 'QA functional validation passed: AD, JWT, roles, Patient, Appointment and Appointment-to-Patient HTTPS communication.'
} finally {
    $accessToken = $null
    $password = $null
    if ($null -ne $securePassword) { $securePassword.Dispose() }
    if ($null -ne $ssh) { Stop-Process -Id $ssh.Id -Force -ErrorAction SilentlyContinue; $ssh.Dispose() }
    if (Test-Path -LiteralPath $work) { Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue }
    if ($null -eq $previousAwsProfile) { Remove-Item Env:AWS_PROFILE -ErrorAction SilentlyContinue } else { $env:AWS_PROFILE = $previousAwsProfile }
    if ($null -eq $previousAwsRegion) { Remove-Item Env:AWS_REGION -ErrorAction SilentlyContinue } else { $env:AWS_REGION = $previousAwsRegion }
}
# Fin de la prueba funcional.
#

