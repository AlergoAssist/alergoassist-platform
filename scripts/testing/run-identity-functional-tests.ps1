
[CmdletBinding()]
param(
    [ValidateSet('Local', 'LiveAD')]
    [string]$Mode = 'Local',

    [string]$BaseUrl = 'http://localhost:8081',

    [ValidatePattern('^[a-z0-9][a-z0-9._-]{0,99}$')]
    [string]$AdminUsername = 'validation-admin',

    [ValidatePattern('^[a-z0-9][a-z0-9._-]{0,99}$')]
    [string]$AdAppUsername = 'clinic-doctor',

    [ValidatePattern('^[A-Za-z0-9][A-Za-z0-9._@-]{0,253}$')]
    [string]$AdDirectoryAccount = 'ad.doctor@ad.alergoassist.test',

    [string]$ReportDirectory,

    [switch]$ConfirmDisposable,

    [switch]$NonInteractive
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

function Read-IdentityTestPassword {
    param([string]$VariableName, [string]$Prompt)

    $value = [Environment]::GetEnvironmentVariable($VariableName, 'Process')
    if (-not [string]::IsNullOrWhiteSpace($value)) {
        return $value
    }
    if ($NonInteractive) {
        throw "Set $VariableName through the CI secret configuration."
    }

    $secure = Read-Host -Prompt $Prompt -AsSecureString
    $buffer = [IntPtr]::Zero
    try {
        $buffer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
        $value = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($buffer)
        if ([string]::IsNullOrWhiteSpace($value)) {
            throw 'A non-empty password is required.'
        }
        return $value
    } finally {
        if ($buffer -ne [IntPtr]::Zero) {
            [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($buffer)
        }
        $secure.Dispose()
    }
}

$adminPassword = $null
$directoryPassword = $null
$payload = $null
$runner = $null
$exitCode = 1
try {
    if (-not $ConfirmDisposable) {
        throw 'Use -ConfirmDisposable only after verifying the service is attached to a disposable database.'
    }
    if ($BaseUrl -cnotmatch '^https?://(?:localhost|127\.0\.0\.1|\[::1\])(?::[0-9]+)?$') {
        throw 'The target must be a loopback origin such as http://localhost:8081.'
    }

    $node = (Get-Command node -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1)
    if ($null -eq $node) {
        throw 'Node.js 22 or later is required.'
    }
    $repository = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
    $entry = Join-Path $repository 'tests/functional/identity/run-newman.cjs'
    if (-not $ReportDirectory) {
        $ReportDirectory = Join-Path $repository 'test-results/identity'
    }
    $ReportDirectory = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($ReportDirectory)

    & $node.Source $entry --check $BaseUrl
    if ($LASTEXITCODE -ne 0) {
        throw 'Dependency or health preflight failed.'
    }

    $adminPassword = Read-IdentityTestPassword 'IDENTITY_TEST_ADMIN_PASSWORD' 'Local validation administrator password'
    if ($Mode -eq 'LiveAD') {
        $directoryPassword = Read-IdentityTestPassword 'IDENTITY_TEST_AD_PASSWORD' 'Directory test account password'
    }
    $payload = @{
        mode = $Mode
        baseUrl = $BaseUrl
        adminUsername = $AdminUsername
        adminPassword = $adminPassword
        adAppUsername = $AdAppUsername
        adDirectoryAccount = $AdDirectoryAccount
        adPassword = $directoryPassword
        confirmDisposable = $true
        reportDirectory = $ReportDirectory
    } | ConvertTo-Json -Compress

    $start = New-Object Diagnostics.ProcessStartInfo
    $start.FileName = $node.Source
    $start.Arguments = '"' + $entry + '"'
    $start.UseShellExecute = $false
    $start.RedirectStandardInput = $true
    $start.WorkingDirectory = $repository
    $start.EnvironmentVariables.Remove('IDENTITY_TEST_ADMIN_PASSWORD')
    $start.EnvironmentVariables.Remove('IDENTITY_TEST_AD_PASSWORD')
    $runner = [Diagnostics.Process]::Start($start)
    $bytes = [Text.Encoding]::UTF8.GetBytes($payload)
    try {
        $runner.StandardInput.BaseStream.Write($bytes, 0, $bytes.Length)
    } finally {
        [Array]::Clear($bytes, 0, $bytes.Length)
        $runner.StandardInput.Close()
    }
    $payload = $null
    $adminPassword = $null
    $directoryPassword = $null
    $runner.WaitForExit()
    $exitCode = $runner.ExitCode
} catch {
    # Print only our own preflight messages. Process and serialization errors may include invocation details.
    $message = $_.Exception.Message
    if ($message -match '^(Use -ConfirmDisposable|The target must be|Node\.js 22|Dependency or health|Set IDENTITY_TEST_(ADMIN|AD)_PASSWORD|A non-empty password)') {
        [Console]::Error.WriteLine($message)
    } else {
        [Console]::Error.WriteLine('Identity functional test execution failed.')
    }
} finally {
    $payload = $null
    $adminPassword = $null
    $directoryPassword = $null
    if ($null -ne $runner) {
        $runner.Dispose()
    }
}

exit $exitCode
