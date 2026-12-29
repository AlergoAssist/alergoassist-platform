[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateScript({ Test-Path -LiteralPath $_ -PathType Container })]
    [string]$SourceDirectory,

    [Parameter(Mandatory = $true)]
    [ValidateScript({ Test-Path -LiteralPath $_ -PathType Container })]
    [string]$ActiveDirectoryDirectory,

    [Parameter(Mandatory = $true)]
    [ValidateScript({ Test-Path -LiteralPath $_ -PathType Leaf })]
    [string]$RdsCaPath,

    [Parameter(Mandatory = $true)]
    [ValidateScript({
        if (Test-Path -LiteralPath $_ -PathType Leaf) { return $false }
        $parent = Split-Path -Parent $_
        return [string]::IsNullOrWhiteSpace($parent) -or (Test-Path -LiteralPath $parent -PathType Container)
    })]
    [string]$OutputDirectory,

    [ValidatePattern('^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$')]
    [string]$DnsSuffix = 'alergoassist.internal',

    [ValidateSet('identity', 'patient', 'appointment', 'consultation')]
    [string[]]$Services = @('identity', 'patient', 'appointment'),

    [switch]$PromptForActiveDirectory
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Protect-File {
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
        if ($LASTEXITCODE -ne 0) { throw "Unable to protect $Path." }
    }
}

function Write-ProtectedText {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$Value
    )

    [IO.Directory]::CreateDirectory((Split-Path -Parent $Path)) | Out-Null
    [IO.File]::WriteAllText($Path, $Value, [Text.UTF8Encoding]::new($false))
    Protect-File -Path $Path
}

function Invoke-Native {
    param(
        [Parameter(Mandatory = $true)][string]$Command,
        [Parameter(Mandatory = $true)][string[]]$Arguments,
        [Parameter(Mandatory = $true)][string]$FailureMessage
    )

    if (-not (Get-Command $Command -ErrorAction SilentlyContinue)) { throw "$Command is required for this operation." }
    & $Command @Arguments 2>$null | Out-Null
    if ($LASTEXITCODE -ne 0) { throw $FailureMessage }
}

function Invoke-NativeWithInput {
    param(
        [Parameter(Mandatory = $true)][string]$Command,
        [Parameter(Mandatory = $true)][string[]]$Arguments,
        [Parameter(Mandatory = $true)][string]$InputText,
        [Parameter(Mandatory = $true)][string]$FailureMessage
    )

    if (-not (Get-Command $Command -ErrorAction SilentlyContinue)) { throw "$Command is required for this operation." }
    $InputText | & $Command @Arguments 2>$null | Out-Null
    if ($LASTEXITCODE -ne 0) { throw $FailureMessage }
}

function Get-OpenSslCommand {
    $command = Get-Command openssl -ErrorAction SilentlyContinue
    if ($null -ne $command) { return $command.Source }

    $candidates = @(
        (Join-Path ${env:ProgramFiles} 'Git\usr\bin\openssl.exe'),
        (Join-Path ${env:ProgramFiles} 'Git\mingw64\bin\openssl.exe'),
        (Join-Path ${env:ProgramFiles(x86)} 'Git\usr\bin\openssl.exe'),
        (Join-Path ${env:ProgramFiles(x86)} 'Git\mingw64\bin\openssl.exe')
    ) | Where-Object { $_ -and (Test-Path -LiteralPath $_ -PathType Leaf) }
    if ($candidates.Count -gt 0) { return $candidates[0] }
    throw 'OpenSSL is required. Add the existing Git for Windows OpenSSL executable to PATH or install it through the approved operator environment.'
}

function Test-KeytoolStore {
    param(
        [Parameter(Mandatory = $true)][string]$StorePath,
        [Parameter(Mandatory = $true)][string]$PasswordPath
    )

    $stdoutPath = [IO.Path]::GetTempFileName()
    $stderrPath = [IO.Path]::GetTempFileName()
    try {
        & keytool -list -keystore $StorePath -storetype PKCS12 '-storepass:file' $PasswordPath -noprompt 1>$stdoutPath 2>$stderrPath
        $exitCode = $LASTEXITCODE
        $diagnostic = ((Get-Content -LiteralPath $stdoutPath -Raw -ErrorAction SilentlyContinue) + (Get-Content -LiteralPath $stderrPath -Raw -ErrorAction SilentlyContinue))
        $category = if ($diagnostic -match 'password was incorrect|password|integrity|MAC|tampered') { 'password-or-integrity' } elseif ([string]::IsNullOrWhiteSpace($diagnostic)) { 'no-diagnostic' } else { 'keytool-error' }
        return [pscustomobject]@{ Success = ($exitCode -eq 0); ExitCode = $exitCode; Category = $category }
    } finally {
        Remove-Item -LiteralPath $stdoutPath, $stderrPath -Force -ErrorAction SilentlyContinue
    }
}

function Copy-IfMissing {
    param(
        [Parameter(Mandatory = $true)][string]$Target,
        [Parameter(Mandatory = $true)][string[]]$Candidates,
        [switch]$Protect
    )

    if (Test-Path -LiteralPath $Target -PathType Leaf) { return $Target }
    $source = $Candidates | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
    if ($null -eq $source) { return $null }
    [IO.Directory]::CreateDirectory((Split-Path -Parent $Target)) | Out-Null
    Copy-Item -LiteralPath $source -Destination $Target -Force
    if ($Protect) { Protect-File -Path $Target }
    return $Target
}

function Read-DpapiPassword {
    param([Parameter(Mandatory = $true)][string]$Path)

    $secure = Get-Content -LiteralPath $Path -Raw | ConvertTo-SecureString
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try {
        $value = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
        if ([string]::IsNullOrWhiteSpace($value)) { throw "The password file '$Path' is empty." }
        return $value
    }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
}

function Read-PasswordFile {
    param([Parameter(Mandatory = $true)][string]$Path)

    try { return Read-DpapiPassword -Path $Path }
    catch {
        $value = (Get-Content -LiteralPath $Path -Raw).TrimEnd("`r", "`n")
        if ([string]::IsNullOrWhiteSpace($value)) { throw "The password file '$Path' is empty." }
        return $value
    }
}

function Read-Password {
    param([Parameter(Mandatory = $true)][string]$Prompt)

    $secure = Read-Host -Prompt $Prompt -AsSecureString
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try {
        $value = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
        if ([string]::IsNullOrWhiteSpace($value)) { throw 'The password cannot be empty.' }
        return $value
    }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
}

function Get-OrCreatePassword {
    param(
        [Parameter(Mandatory = $true)][string]$DpapiPath,
        [Parameter(Mandatory = $true)][string]$Prompt
    )

    if (Test-Path -LiteralPath $DpapiPath -PathType Leaf) { return Read-DpapiPassword -Path $DpapiPath }
    $bytes = New-Object byte[] 32
    $generator = [Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $generator.GetBytes($bytes)
        return [Convert]::ToBase64String($bytes)
    } finally { $generator.Dispose() }
}

function Assert-CertificateKeyPair {
    param(
        [Parameter(Mandatory = $true)][string]$Certificate,
        [Parameter(Mandatory = $true)][string]$Key
    )

    if (-not (Test-Path -LiteralPath $Certificate -PathType Leaf)) { throw "Certificate is missing: $Certificate" }
    if (-not (Test-Path -LiteralPath $Key -PathType Leaf)) { throw "Private key is missing: $Key" }

    $openssl = Get-OpenSslCommand
    $certificatePublicKey = [IO.Path]::GetTempFileName()
    $privatePublicKey = [IO.Path]::GetTempFileName()
    try {
        & $openssl x509 -in $Certificate -pubkey -noout 1>$certificatePublicKey 2>$null
        if ($LASTEXITCODE -ne 0) { throw "Unable to read the certificate public key: $Certificate" }
        & $openssl pkey -in $Key -pubout 1>$privatePublicKey 2>$null
        if ($LASTEXITCODE -ne 0) { throw "Unable to read the private key: $Key" }
        $certificateKey = (Get-Content -LiteralPath $certificatePublicKey -Raw).Trim()
        $privateKey = (Get-Content -LiteralPath $privatePublicKey -Raw).Trim()
        if ($certificateKey -ne $privateKey) { throw "Certificate and private key do not correspond: $Certificate" }
    } finally {
        Remove-Item -LiteralPath $certificatePublicKey, $privatePublicKey -Force -ErrorAction SilentlyContinue
    }
}

function Assert-Certificate {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$ExpectedDnsName
    )

    try { $certificate = [Security.Cryptography.X509Certificates.X509Certificate2]::new($Path) }
    catch { throw "Certificate is unreadable: $Path" }
    $san = $certificate.Extensions | Where-Object { $_.Oid.Value -eq '2.5.29.17' }
    if ($null -eq $san -or $san.Format($false) -notmatch [regex]::Escape($ExpectedDnsName)) {
        throw "Certificate $Path does not contain the required DNS SAN $ExpectedDnsName."
    }
}

function Assert-CaCertificate {
    param([Parameter(Mandatory = $true)][string]$Path)

    try { $certificate = [Security.Cryptography.X509Certificates.X509Certificate2]::new($Path) }
    catch { throw "CA certificate is unreadable: $Path" }
    if ($certificate.Subject -ne $certificate.Issuer) { throw "CA certificate is not self-signed: $Path" }
}

function Ensure-ServerCertificate {
    param(
        [Parameter(Mandatory = $true)][string]$Service,
        [Parameter(Mandatory = $true)][string]$DnsName,
        [Parameter(Mandatory = $true)][string]$CaCertificate,
        [Parameter(Mandatory = $true)][string]$CaKey,
        [string]$CaPassword,
        [Parameter(Mandatory = $true)][string]$CertificateDirectory,
        [Parameter(Mandatory = $true)][string]$PrivateDirectory
    )

    $certificatePath = Join-Path $CertificateDirectory "$Service-cert.pem"
    $keyPath = Join-Path $PrivateDirectory "$Service-key.pem"
    $sourceCertificate = Join-Path $SourceDirectory "$Service-cert.pem"
    $sourceKey = Join-Path $SourceDirectory "$Service-key.pem"

    if (-not (Test-Path -LiteralPath $certificatePath -PathType Leaf)) {
        if (Test-Path -LiteralPath $sourceCertificate -PathType Leaf) {
            Copy-Item -LiteralPath $sourceCertificate -Destination $certificatePath
        }
    }
    if ((Test-Path -LiteralPath $certificatePath -PathType Leaf) -and -not (Test-Path -LiteralPath $keyPath -PathType Leaf)) {
        throw "Private key is missing for $Service; refusing to generate a replacement certificate."
    }
    if (-not (Test-Path -LiteralPath $keyPath -PathType Leaf) -and (Test-Path -LiteralPath $sourceKey -PathType Leaf)) {
        Copy-Item -LiteralPath $sourceKey -Destination $keyPath
        Protect-File -Path $keyPath
    }

    if (-not (Test-Path -LiteralPath $certificatePath -PathType Leaf)) {
        $csrPath = Join-Path $PrivateDirectory "$Service.csr"
        $extensionPath = Join-Path $PrivateDirectory "$Service.ext"
        [IO.File]::WriteAllText($extensionPath, "basicConstraints=critical,CA:FALSE`nkeyUsage=critical,digitalSignature,keyEncipherment`nextendedKeyUsage=serverAuth`nsubjectAltName=DNS:$DnsName`n", [Text.UTF8Encoding]::new($false))
        try {
            Invoke-Native -Command (Get-OpenSslCommand) -Arguments @('genpkey', '-algorithm', 'RSA', '-pkeyopt', 'rsa_keygen_bits:3072', '-out', $keyPath) -FailureMessage "Unable to generate $Service private key."
            Protect-File -Path $keyPath
            Invoke-Native -Command (Get-OpenSslCommand) -Arguments @('req', '-new', '-key', $keyPath, '-subj', "/CN=$DnsName", '-out', $csrPath) -FailureMessage "Unable to create $Service certificate request."
            $signArguments = @('x509', '-req', '-in', $csrPath, '-CA', $CaCertificate, '-CAkey', $CaKey, '-passin', 'stdin', '-CAcreateserial', '-days', '365', '-sha256', '-extfile', $extensionPath, '-out', $certificatePath)
            if ([string]::IsNullOrWhiteSpace($CaPassword)) {
                Invoke-Native -Command (Get-OpenSslCommand) -Arguments ($signArguments | Where-Object { $_ -notin @('-passin', 'stdin') }) -FailureMessage "Unable to sign $Service certificate."
            } else {
                Invoke-NativeWithInput -Command (Get-OpenSslCommand) -Arguments $signArguments -InputText $CaPassword -FailureMessage "Unable to sign $Service certificate."
            }
        } finally {
            Remove-Item -LiteralPath $csrPath, $extensionPath -Force -ErrorAction SilentlyContinue
        }
    }

    Assert-Certificate -Path $certificatePath -ExpectedDnsName $DnsName
    Assert-CertificateKeyPair -Certificate $certificatePath -Key $keyPath
    return [pscustomobject]@{ Certificate = $certificatePath; Key = $keyPath }
}

function Export-Pkcs12Material {
    param(
        [Parameter(Mandatory = $true)][string]$Service,
        [Parameter(Mandatory = $true)][string]$Certificate,
        [Parameter(Mandatory = $true)][string]$Key,
        [Parameter(Mandatory = $true)][string]$CaCertificate,
        [Parameter(Mandatory = $true)][string]$ExistingP12,
        [Parameter(Mandatory = $true)][string]$ExistingPasswordFile,
        [Parameter(Mandatory = $true)][string]$PrivateDirectory,
        [Parameter(Mandatory = $true)][string]$MaterialDirectory
    )

    $p12Path = Join-Path $PrivateDirectory "$Service-server.p12"
    $passwordPath = Join-Path $PrivateDirectory "$Service-keystore-password.txt"
    Assert-CertificateKeyPair -Certificate $Certificate -Key $Key
    if (-not (Test-Path -LiteralPath $p12Path -PathType Leaf)) {
        if (Test-Path -LiteralPath $ExistingP12 -PathType Leaf) {
            Copy-Item -LiteralPath $ExistingP12 -Destination $p12Path
            if (Test-Path -LiteralPath $ExistingPasswordFile -PathType Leaf) {
                $password = Read-PasswordFile -Path $ExistingPasswordFile
            } else {
                $password = Read-Password -Prompt "Password for existing $Service PKCS#12 keystore"
            }
        } else {
            $password = Get-OrCreatePassword -DpapiPath $ExistingPasswordFile -Prompt "$Service keystore password"
            Write-ProtectedText -Path $passwordPath -Value $password
            Invoke-Native -Command (Get-OpenSslCommand) -Arguments @('pkcs12', '-export', '-out', $p12Path, '-inkey', $Key, '-in', $Certificate, '-certfile', $CaCertificate, '-name', $Service, '-passout', "file:$passwordPath") -FailureMessage "Unable to create $Service PKCS#12 keystore."
            Protect-File -Path $p12Path
        }
    } else {
        if (Test-Path -LiteralPath $passwordPath -PathType Leaf) {
            $password = Read-PasswordFile -Path $passwordPath
        } elseif (Test-Path -LiteralPath $ExistingPasswordFile -PathType Leaf) {
            $password = Read-PasswordFile -Path $ExistingPasswordFile
        } else {
            $password = Read-Password -Prompt "Password for existing $Service PKCS#12 keystore"
        }
    }

    $passwordPath = Join-Path $PrivateDirectory "$Service-keystore-password.txt"
    if (-not (Test-Path -LiteralPath $passwordPath -PathType Leaf)) { Write-ProtectedText -Path $passwordPath -Value $password }
    $validation = Test-KeytoolStore -StorePath $p12Path -PasswordPath $passwordPath
    if (-not $validation.Success -and (Test-Path -LiteralPath $Key -PathType Leaf)) {
        $rebuiltPath = "$p12Path.rebuilt"
        $rebuiltPasswordPath = "$passwordPath.rebuilt"
        try {
            $password = Get-OrCreatePassword -DpapiPath '' -Prompt "$Service keystore password"
            Write-ProtectedText -Path $rebuiltPasswordPath -Value $password
            Invoke-Native -Command (Get-OpenSslCommand) -Arguments @('pkcs12', '-export', '-out', $rebuiltPath, '-inkey', $Key, '-in', $Certificate, '-certfile', $CaCertificate, '-name', $Service, '-passout', "file:$rebuiltPasswordPath") -FailureMessage "Unable to rebuild $Service PKCS#12 keystore."
            Protect-File -Path $rebuiltPath
            $rebuiltValidation = Test-KeytoolStore -StorePath $rebuiltPath -PasswordPath $rebuiltPasswordPath
            if ($rebuiltValidation.Success) {
                Move-Item -LiteralPath $rebuiltPath -Destination $p12Path -Force
                Move-Item -LiteralPath $rebuiltPasswordPath -Destination $passwordPath -Force
                $validation = $rebuiltValidation
            } else {
                throw "Rebuilt $Service PKCS#12 keystore failed validation (exit code $($rebuiltValidation.ExitCode), category $($rebuiltValidation.Category))."
            }
        } finally {
            Remove-Item -LiteralPath $rebuiltPath, $rebuiltPasswordPath -Force -ErrorAction SilentlyContinue
        }
    }
    if (-not $validation.Success -and (Test-Path -LiteralPath $ExistingP12 -PathType Leaf)) {
        $password = Read-Password -Prompt "Enter the existing $Service PKCS#12 keystore password"
        Write-ProtectedText -Path $passwordPath -Value $password
        $validation = Test-KeytoolStore -StorePath $p12Path -PasswordPath $passwordPath
    }
    if (-not $validation.Success) {
        throw "$Service PKCS#12 keystore validation failed (exit code $($validation.ExitCode), category $($validation.Category))."
    }
    if ([string]::IsNullOrWhiteSpace($password)) { throw "$Service PKCS#12 password is empty." }
    $encoded = [Convert]::ToBase64String([IO.File]::ReadAllBytes($p12Path))
    Write-ProtectedText -Path (Join-Path (Join-Path $MaterialDirectory $Service) 'server_keystore_b64') -Value $encoded
    Write-ProtectedText -Path (Join-Path (Join-Path $MaterialDirectory $Service) 'server_keystore_password') -Value $password
}

function Export-TruststoreMaterial {
    param(
        [Parameter(Mandatory = $true)][string]$Name,
        [Parameter(Mandatory = $true)][string]$Certificate,
        [Parameter(Mandatory = $true)][string]$ExistingP12,
        [Parameter(Mandatory = $true)][string]$ExistingPasswordFile,
        [Parameter(Mandatory = $true)][string]$PrivateDirectory,
        [Parameter(Mandatory = $true)][string]$MaterialPath,
        [Parameter(Mandatory = $true)][string]$Alias
    )

    $p12Path = Join-Path $PrivateDirectory "$Name-truststore.p12"
    $passwordPath = Join-Path $PrivateDirectory "$Name-truststore-password.txt"
    if (-not (Test-Path -LiteralPath $p12Path -PathType Leaf)) {
        if (Test-Path -LiteralPath $ExistingP12 -PathType Leaf) {
            Copy-Item -LiteralPath $ExistingP12 -Destination $p12Path
            if (Test-Path -LiteralPath $ExistingPasswordFile -PathType Leaf) { $password = Read-PasswordFile -Path $ExistingPasswordFile } else { $password = Read-Password -Prompt "Password for existing $Name truststore" }
        } else {
            $password = Get-OrCreatePassword -DpapiPath $ExistingPasswordFile -Prompt "$Name truststore password"
            Write-ProtectedText -Path $passwordPath -Value $password
            Invoke-Native -Command 'keytool' -Arguments @('-importcert', '-noprompt', '-alias', $Alias, '-file', $Certificate, '-keystore', $p12Path, '-storetype', 'PKCS12', '-storepass:file', $passwordPath) -FailureMessage "Unable to create $Name truststore."
            Protect-File -Path $p12Path
        }
    } else {
        if (Test-Path -LiteralPath $passwordPath -PathType Leaf) {
            $password = Read-PasswordFile -Path $passwordPath
        } elseif (Test-Path -LiteralPath $ExistingPasswordFile -PathType Leaf) {
            $password = Read-PasswordFile -Path $ExistingPasswordFile
        } else {
            $password = Read-Password -Prompt "Password for existing $Name truststore"
        }
    }
    if (-not (Test-Path -LiteralPath $passwordPath -PathType Leaf)) { Write-ProtectedText -Path $passwordPath -Value $password }
    $validation = Test-KeytoolStore -StorePath $p12Path -PasswordPath $passwordPath
    if (-not $validation.Success -and (Test-Path -LiteralPath $ExistingP12 -PathType Leaf)) {
        $password = Read-Password -Prompt "Enter the existing $Name truststore password"
        Write-ProtectedText -Path $passwordPath -Value $password
        $validation = Test-KeytoolStore -StorePath $p12Path -PasswordPath $passwordPath
    }
    if (-not $validation.Success) {
        throw "$Name truststore validation failed (exit code $($validation.ExitCode), category $($validation.Category))."
    }
    Write-ProtectedText -Path $MaterialPath -Value ([Convert]::ToBase64String([IO.File]::ReadAllBytes($p12Path)))
    Write-ProtectedText -Path ($MaterialPath -replace '_b64$', '_password') -Value $password
}

$repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$resolvedOutput = [IO.Path]::GetFullPath($OutputDirectory)
if ($resolvedOutput.StartsWith([IO.Path]::GetFullPath($repoRoot), [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Private cryptographic material must be outside the repository.'
}

foreach ($command in @('keytool')) {
    if (-not (Get-Command $command -ErrorAction SilentlyContinue)) { throw "$command is required." }
}

$certificates = Join-Path $resolvedOutput 'certificates'
$private = Join-Path $resolvedOutput 'private'
$material = Join-Path $resolvedOutput 'material'
$sharedMaterial = Join-Path $material 'shared'
foreach ($directory in @($certificates, $private, $sharedMaterial) + @($Services | ForEach-Object { Join-Path $material $_ })) {
    [IO.Directory]::CreateDirectory($directory) | Out-Null
}

$caCertificate = Copy-IfMissing -Target (Join-Path $certificates 'qa-ca.pem') -Candidates @((Join-Path $SourceDirectory 'qa-ca.pem'))
$caKey = Copy-IfMissing -Target (Join-Path $private 'qa-ca-key.pem') -Candidates @((Join-Path $SourceDirectory 'qa-ca-key.pem')) -Protect
$caPassword = $null
$caPasswordFile = Join-Path $SourceDirectory 'ca-password.dpapi'
if (Test-Path -LiteralPath $caPasswordFile -PathType Leaf) { $caPassword = Read-PasswordFile -Path $caPasswordFile }
if ($null -eq $caCertificate -and $null -eq $caKey) {
    $caCertificate = Join-Path $certificates 'qa-ca.pem'
    $caKey = Join-Path $private 'qa-ca-key.pem'
    Invoke-Native -Command (Get-OpenSslCommand) -Arguments @('genpkey', '-algorithm', 'RSA', '-pkeyopt', 'rsa_keygen_bits:3072', '-out', $caKey) -FailureMessage 'Unable to generate the QA CA private key.'
    Protect-File -Path $caKey
    Invoke-Native -Command (Get-OpenSslCommand) -Arguments @('req', '-x509', '-new', '-key', $caKey, '-sha256', '-days', '1825', '-subj', '/CN=AlergoAssist QA Internal CA', '-out', $caCertificate) -FailureMessage 'Unable to generate the QA CA certificate.'
} elseif ($null -eq $caCertificate -or $null -eq $caKey) {
    throw 'The QA CA certificate and private key are incomplete. Stop instead of replacing either artifact.'
}
Assert-CaCertificate -Path $caCertificate

$jwtPublic = Copy-IfMissing -Target (Join-Path $sharedMaterial 'jwt_public_pem') -Candidates @((Join-Path $SourceDirectory 'qa-jwt-public.pem')) -Protect
if ($Services -contains 'identity') {
    $jwtPrivate = Copy-IfMissing -Target (Join-Path $private 'jwt-private.pem') -Candidates @((Join-Path $SourceDirectory 'qa-jwt-private.pem')) -Protect
    if ($null -eq $jwtPrivate -and $null -eq $jwtPublic) {
        $jwtPrivate = Join-Path $private 'jwt-private.pem'
        $jwtPublic = Join-Path $sharedMaterial 'jwt_public_pem'
        Invoke-Native -Command (Get-OpenSslCommand) -Arguments @('genpkey', '-algorithm', 'RSA', '-pkeyopt', 'rsa_keygen_bits:3072', '-out', $jwtPrivate) -FailureMessage 'Unable to generate the Identity JWT private key.'
        Protect-File -Path $jwtPrivate
        Invoke-Native -Command (Get-OpenSslCommand) -Arguments @('pkey', '-in', $jwtPrivate, '-pubout', '-out', $jwtPublic) -FailureMessage 'Unable to derive the Identity JWT public key.'
        Protect-File -Path $jwtPublic
    } elseif ($null -eq $jwtPrivate -or $null -eq $jwtPublic) {
        throw 'The QA JWT key pair is incomplete. Stop instead of rotating either key.'
    }
    Write-ProtectedText -Path (Join-Path (Join-Path $material 'identity') 'jwt_private_pem') -Value ([IO.File]::ReadAllText($jwtPrivate))
} elseif ($null -eq $jwtPublic) {
    throw 'The existing QA JWT public key is required for a service-only material preparation.'
}

$rdsCa = Join-Path $sharedMaterial 'rds_ca_pem'
if (-not (Test-Path -LiteralPath $rdsCa -PathType Leaf)) { Copy-Item -LiteralPath $RdsCaPath -Destination $rdsCa }
Protect-File -Path $rdsCa

$serviceCertificates = @{}
foreach ($service in $Services) {
    $hostname = "$service.qa.$DnsSuffix"
    $serviceCertificates[$service] = Ensure-ServerCertificate -Service $service -DnsName $hostname -CaCertificate $caCertificate -CaKey $caKey -CaPassword $caPassword -CertificateDirectory $certificates -PrivateDirectory $private
    Export-Pkcs12Material -Service $service -Certificate $serviceCertificates[$service].Certificate -Key $serviceCertificates[$service].Key -CaCertificate $caCertificate -ExistingP12 (Join-Path $SourceDirectory "$service-server.p12") -ExistingPasswordFile (Join-Path $SourceDirectory "$service-keystore-password.dpapi") -PrivateDirectory $private -MaterialDirectory $material
}

foreach ($trustTarget in @(
    if ($Services -contains 'appointment') { [pscustomobject]@{ Service = 'appointment'; Field = 'identity_tls_truststore_b64'; Name = 'appointment-identity' } }
    if ($Services -contains 'consultation') { [pscustomobject]@{ Service = 'consultation'; Field = 'appointment_tls_truststore_b64'; Name = 'consultation-appointment' } }
)) {
    $trustMaterial = Join-Path (Join-Path $material $trustTarget.Service) $trustTarget.Field
    Export-TruststoreMaterial -Name $trustTarget.Name -Certificate $caCertificate -ExistingP12 (Join-Path $SourceDirectory 'patient-identity-trust.p12') -ExistingPasswordFile (Join-Path $SourceDirectory 'patient-keystore-password.dpapi') -PrivateDirectory $private -MaterialPath $trustMaterial -Alias 'alergoassist-qa-ca'
}

if ($Services -contains 'consultation') {
    $consultationCertificate = $serviceCertificates.consultation
    Write-ProtectedText -Path (Join-Path (Join-Path $material 'consultation') 'grpc_certificate_pem') -Value ([IO.File]::ReadAllText($consultationCertificate.Certificate))
    Write-ProtectedText -Path (Join-Path (Join-Path $material 'consultation') 'grpc_private_key_pem') -Value ([IO.File]::ReadAllText($consultationCertificate.Key))
    Write-ProtectedText -Path (Join-Path (Join-Path $material 'consultation') 'consultation_grpc_ca_pem') -Value ([IO.File]::ReadAllText($caCertificate))
}

$adP12 = Join-Path $ActiveDirectoryDirectory 'alergoassist-ad-truststore.p12'
$adPasswordFile = Join-Path $ActiveDirectoryDirectory 'truststore-password.txt'
if ($Services -contains 'identity') {
    if (-not (Test-Path -LiteralPath $adP12 -PathType Leaf)) { throw 'An existing Active Directory truststore is required.' }
    $adTrustMaterial = Join-Path (Join-Path $material 'identity') 'ad_truststore_b64'
    Export-TruststoreMaterial -Name 'active-directory' -Certificate (Join-Path $ActiveDirectoryDirectory 'alergoassist-ldaps.cer') -ExistingP12 $adP12 -ExistingPasswordFile $adPasswordFile -PrivateDirectory $private -MaterialPath $adTrustMaterial -Alias 'alergoassist-ad'
}

if ($PromptForActiveDirectory -and $Services -contains 'identity') {
    $principal = Read-Host -Prompt 'Active Directory bind principal'
    $password = Read-Password -Prompt 'Active Directory bind password'
    Write-ProtectedText -Path (Join-Path (Join-Path $material 'identity') 'ad_bind_principal') -Value $principal
    Write-ProtectedText -Path (Join-Path (Join-Path $material 'identity') 'ad_bind_password') -Value $password
} else {
    Write-Output 'AD bind principal/password not generated. Re-run with -PromptForActiveDirectory when the operator is ready.'
}

Write-Output "QA cryptographic material prepared under $resolvedOutput without displaying secret values."
