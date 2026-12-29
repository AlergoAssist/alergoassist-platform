[CmdletBinding()]
param(
    [ValidatePattern('^[A-Za-z0-9._-]+$')]
    [string]$AwsProfile = 'alergoassist-qa',

    [ValidatePattern('^[a-z0-9-]+$')]
    [string]$AwsRegion = 'us-east-1',

    [ValidatePattern('^[0-9]{12}$')]
    [string]$ExpectedAccountId = '072800617177',

    [string]$TerraformRoot = 'C:\Users\Asus\Documents\universidad\8. Distribuida\AlergoAssist\Proyecto\alergoassist-auditoria\infrastructure\terraform\environments\qa',
    [string]$TerraformVarsPath = 'C:\Users\Asus\Documents\universidad\8. Distribuida\AlergoAssist\Proyecto\alergoassist-auditoria\infrastructure\terraform\environments\qa\qa-runtime-ec2-active.tfvars',
    [string]$OutputDirectory = 'C:\Users\Asus\AppData\Local\AlergoAssist\qa-alb-certificates',
    [string]$CaCertificatePath = 'C:\Users\Asus\AppData\Local\AlergoAssist\qa-runtime-material-staged2\certificates\qa-ca.pem',
    [string]$CaKeyPath = 'C:\Users\Asus\AppData\Local\AlergoAssist\qa-runtime-block04\qa-ca-key.pem',
    [string]$CaPasswordDpapiPath = 'C:\Users\Asus\AppData\Local\AlergoAssist\qa-runtime-block04\ca-password.dpapi',
    [string]$PlanPath = 'C:\Users\Asus\AppData\Local\Temp\qa-runtime-ec2-alb-discovery.tfplan'
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$previousProfile = $env:AWS_PROFILE
$previousRegion = $env:AWS_REGION
$temporaryFiles = [System.Collections.Generic.List[string]]::new()
$caPassword = $null

function Assert-Path {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][ValidateSet('Leaf', 'Container')][string]$Type,
        [Parameter(Mandatory = $true)][string]$Description
    )

    if (-not (Test-Path -LiteralPath $Path -PathType $Type)) {
        throw "$Description no existe: $Path"
    }
}

function Protect-Directory {
    param([Parameter(Mandatory = $true)][string]$Path)

    $currentUserSid = [System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    $userGrant = "*$currentUserSid`:(OI)(CI)(F)"
    $systemGrant = '*S-1-5-18:(OI)(CI)(F)'

    & icacls.exe $Path /inheritance:r /grant:r $userGrant $systemGrant 2>$null | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw 'No se pudieron aplicar ACL restrictivas mediante SID.'
    }
}

function Invoke-AwsText {
    param(
        [Parameter(Mandatory = $true)][string[]]$Arguments,
        [Parameter(Mandatory = $true)][string]$Operation
    )

    $output = & aws @Arguments 2>$null | Out-String
    if ($LASTEXITCODE -ne 0) {
        throw "AWS falló durante $Operation. Revise permisos y conectividad sin exponer diagnósticos sensibles."
    }

    return $output.Trim()
}

function Invoke-OpenSsl {
    param(
        [Parameter(Mandatory = $true)][string[]]$Arguments,
        [Parameter(Mandatory = $true)][string]$Operation,
        [System.Security.SecureString]$Passphrase
    )

    $startInfo = [System.Diagnostics.ProcessStartInfo]::new()
    $startInfo.FileName = $script:OpenSslPath
    $startInfo.UseShellExecute = $false
    $startInfo.CreateNoWindow = $true
    $startInfo.RedirectStandardInput = $true
    $startInfo.RedirectStandardOutput = $true
    $startInfo.RedirectStandardError = $true

    foreach ($argument in $Arguments) {
        [void]$startInfo.ArgumentList.Add($argument)
    }

    $process = [System.Diagnostics.Process]::new()
    $process.StartInfo = $startInfo
    $bstr = [IntPtr]::Zero

    try {
        if (-not $process.Start()) {
            throw "No se pudo iniciar OpenSSL durante $Operation."
        }

        if ($null -ne $Passphrase) {
            $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($Passphrase)
            $plainPassphrase = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
            $process.StandardInput.WriteLine($plainPassphrase)
        }

        $process.StandardInput.Close()
        $stdout = $process.StandardOutput.ReadToEnd()
        $stderr = $process.StandardError.ReadToEnd()
        $process.WaitForExit()

        if ($process.ExitCode -ne 0) {
            throw "OpenSSL falló durante $Operation con código $($process.ExitCode)."
        }

        return $stdout
    }
    finally {
        if ($bstr -ne [IntPtr]::Zero) {
            [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
        }

        $process.Dispose()
    }
}

function Assert-GeneratedFile {
    param([Parameter(Mandatory = $true)][string]$Path)

    Assert-Path -Path $Path -Type Leaf -Description 'Archivo generado'
    if ((Get-Item -LiteralPath $Path).Length -le 0) {
        throw "El archivo generado está vacío: $Path"
    }
}

function Find-OpenSsl {
    $command = Get-Command openssl -ErrorAction SilentlyContinue
    if ($null -ne $command) {
        return $command.Source
    }

    $candidates = @(
        'C:\Program Files\Git\usr\bin\openssl.exe',
        'C:\Program Files\Git\mingw64\bin\openssl.exe',
        'C:\Program Files (x86)\Git\usr\bin\openssl.exe',
        'C:\Program Files (x86)\Git\mingw64\bin\openssl.exe'
    )

    $path = $candidates | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
    if ($null -eq $path) {
        throw 'No se encontró OpenSSL en PATH ni en las rutas aprobadas de Git for Windows.'
    }

    return $path
}

function Assert-CertificateMaterial {
    param(
        [Parameter(Mandatory = $true)][hashtable]$Service,
        [Parameter(Mandatory = $true)][string]$CaCertificate
    )

    $certPublic = (Invoke-OpenSsl -Operation "clave pública de $($Service.Name)" -Arguments @(
        'x509', '-in', $Service.CertificatePath, '-pubkey', '-noout'
    )) -replace '\s', ''

    $keyPublic = (Invoke-OpenSsl -Operation "clave privada de $($Service.Name)" -Arguments @(
        'pkey', '-in', $Service.KeyPath, '-pubout'
    )) -replace '\s', ''

    if ($certPublic -ne $keyPublic) {
        throw "El certificado y la clave de $($Service.Name) no corresponden."
    }

    $san = Invoke-OpenSsl -Operation "SAN de $($Service.Name)" -Arguments @(
        'x509', '-in', $Service.CertificatePath, '-noout', '-ext', 'subjectAltName'
    )

    if ($san -notmatch [regex]::Escape("DNS:$($Service.DnsName)")) {
        throw "El certificado de $($Service.Name) no contiene el SAN requerido."
    }

    Invoke-OpenSsl -Operation "cadena de confianza de $($Service.Name)" -Arguments @(
        'verify', '-CAfile', $CaCertificate, $Service.CertificatePath
    ) | Out-Null

    Invoke-OpenSsl -Operation "clave de $($Service.Name)" -Arguments @(
        'pkey', '-in', $Service.KeyPath, '-check', '-noout'
    ) | Out-Null
}

function Get-CertificateFingerprint {
    param([Parameter(Mandatory = $true)][string]$CertificatePath)

    $derPath = [IO.Path]::GetTempFileName()
    $script:temporaryFiles.Add($derPath)
    Invoke-OpenSsl -Operation "huella de $CertificatePath" -Arguments @(
        'x509', '-in', $CertificatePath, '-outform', 'DER', '-out', $derPath
    ) | Out-Null
    Assert-GeneratedFile -Path $derPath
    return (Get-FileHash -LiteralPath $derPath -Algorithm SHA256).Hash
}

function Convert-AwsCertificateDate {
    param([Parameter(Mandatory = $true)][object]$Value)

    $text = [string]$Value
    $formats = @(
        'MM/dd/yyyy HH:mm:ss',
        'M/d/yyyy H:mm:ss',
        'yyyy-MM-ddTHH:mm:ssK',
        'yyyy-MM-ddTHH:mm:ss.fffK',
        'yyyy-MM-dd HH:mm:ss'
    )
    $styles = [Globalization.DateTimeStyles]::AssumeUniversal -bor [Globalization.DateTimeStyles]::AdjustToUniversal
    [DateTimeOffset]$parsed = [DateTimeOffset]::MinValue

    if ([DateTimeOffset]::TryParseExact($text, $formats, [Globalization.CultureInfo]::InvariantCulture, $styles, [ref]$parsed)) {
        return $parsed.ToUniversalTime()
    }

    if ([DateTimeOffset]::TryParse($text, [Globalization.CultureInfo]::InvariantCulture, $styles, [ref]$parsed)) {
        return $parsed.ToUniversalTime()
    }

    throw "La fecha NotAfter de ACM no tiene un formato reconocido: $text"
}

function Ensure-AlbCertificate {
    param(
        [Parameter(Mandatory = $true)][hashtable]$Service,
        [Parameter(Mandatory = $true)][string]$CaCertificate,
        [Parameter(Mandatory = $true)][string]$CaKey,
        [Parameter(Mandatory = $true)][System.Security.SecureString]$CaPassword,
        [Parameter(Mandatory = $true)][string]$Directory
    )

    $csrPath = Join-Path $Directory "$($Service.Name)-alb.csr"
    $extensionPath = Join-Path $Directory "$($Service.Name)-alb-ext.cnf"
    $serialPath = Join-Path $Directory "qa-ca-$($Service.Name).srl"
    $script:temporaryFiles.Add($csrPath)
    $script:temporaryFiles.Add($extensionPath)
    $script:temporaryFiles.Add($serialPath)

    $keyExists = Test-Path -LiteralPath $Service.KeyPath -PathType Leaf
    $certExists = Test-Path -LiteralPath $Service.CertificatePath -PathType Leaf

    if ($keyExists -xor $certExists) {
        throw "Material parcial detectado para $($Service.Name); no se sobrescribirá."
    }

    if (-not $keyExists) {
        Invoke-OpenSsl -Operation "clave ALB de $($Service.Name)" -Arguments @(
            'genpkey', '-algorithm', 'RSA', '-pkeyopt', 'rsa_keygen_bits:2048', '-out', $Service.KeyPath
        ) | Out-Null

        Assert-GeneratedFile -Path $Service.KeyPath

        @"
basicConstraints=critical,CA:FALSE
keyUsage=critical,digitalSignature,keyEncipherment
extendedKeyUsage=serverAuth
subjectAltName=DNS:$($Service.DnsName)
"@ | Set-Content -LiteralPath $extensionPath -Encoding ascii

        Invoke-OpenSsl -Operation "CSR ALB de $($Service.Name)" -Arguments @(
            'req', '-new', '-key', $Service.KeyPath, '-out', $csrPath, '-subj', "/CN=$($Service.DnsName)"
        ) | Out-Null

        Assert-GeneratedFile -Path $csrPath

        Invoke-OpenSsl -Operation "firma ALB de $($Service.Name)" -Arguments @(
            'x509', '-req', '-in', $csrPath, '-CA', $CaCertificate, '-CAkey', $CaKey,
            '-passin', 'stdin', '-CAcreateserial', '-CAserial', $serialPath,
            '-out', $Service.CertificatePath, '-days', '825', '-sha256', '-extfile', $extensionPath
        ) -Passphrase $CaPassword | Out-Null

        Assert-GeneratedFile -Path $Service.CertificatePath
    }

    Assert-CertificateMaterial -Service $Service -CaCertificate $CaCertificate
}

try {
    if (-not $IsWindows) {
        throw 'Este script requiere Windows para usar SID e ACL mediante icacls.'
    }

    Assert-Path -Path $TerraformRoot -Type Container -Description 'Root Terraform QA'
    Assert-Path -Path $TerraformVarsPath -Type Leaf -Description 'tfvars QA activo'
    Assert-Path -Path $CaCertificatePath -Type Leaf -Description 'Certificado CA QA'
    Assert-Path -Path $CaKeyPath -Type Leaf -Description 'Clave CA QA'
    Assert-Path -Path $CaPasswordDpapiPath -Type Leaf -Description 'Archivo DPAPI de la CA QA'

    $script:OpenSslPath = Find-OpenSsl
    New-Item -ItemType Directory -Path $OutputDirectory -Force | Out-Null
    Protect-Directory -Path $OutputDirectory

    $env:AWS_PROFILE = $AwsProfile
    $env:AWS_REGION = $AwsRegion

    $identity = Invoke-AwsText -Operation 'validación de cuenta QA' -Arguments @(
        'sts', 'get-caller-identity', '--profile', $AwsProfile, '--region', $AwsRegion, '--output', 'json'
    ) | ConvertFrom-Json

    if ($identity.Account -ne $ExpectedAccountId) {
        throw 'La identidad AWS no corresponde a la cuenta QA autorizada.'
    }

    $caPassword = Get-Content -LiteralPath $CaPasswordDpapiPath -Raw | ConvertTo-SecureString

    $legacyCertificates = Get-ChildItem -LiteralPath $OutputDirectory -Filter '*-alb-cert.pem' -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -ne 'qa-alb-wildcard-cert.pem' }
    if (@($legacyCertificates).Count -gt 0) {
        Write-Warning 'Se encontraron certificados ALB anteriores; se conservarán y no se reutilizarán automáticamente.'
    }

    $wildcardService = @{
        Name            = 'wildcard'
        DnsName         = '*.qa.alergoassist.internal'
        KeyPath         = Join-Path $OutputDirectory 'qa-alb-wildcard-key.pem'
        CertificatePath = Join-Path $OutputDirectory 'qa-alb-wildcard-cert.pem'
    }

    Ensure-AlbCertificate -Service $wildcardService -CaCertificate $CaCertificatePath -CaKey $CaKeyPath -CaPassword $caPassword -Directory $OutputDirectory

    $chainPath = Join-Path $OutputDirectory 'qa-ca-chain.pem'
    Copy-Item -LiteralPath $CaCertificatePath -Destination $chainPath -Force
    Assert-GeneratedFile -Path $chainPath
    Protect-Directory -Path $OutputDirectory

    $existingArn = Invoke-AwsText -Operation 'búsqueda ACM del certificado wildcard' -Arguments @(
        'acm', 'list-certificates', '--profile', $AwsProfile, '--region', $AwsRegion,
        '--certificate-statuses', 'ISSUED', '--query', "CertificateSummaryList[?DomainName=='$($wildcardService.DnsName)'].CertificateArn | [0]", '--output', 'text'
    )

    if ([string]::IsNullOrWhiteSpace($existingArn) -or $existingArn -eq 'None') {
        $existingArn = Invoke-AwsText -Operation 'importación ACM del certificado wildcard' -Arguments @(
            'acm', 'import-certificate', '--profile', $AwsProfile, '--region', $AwsRegion,
            '--certificate', "fileb://$($wildcardService.CertificatePath)",
            '--private-key', "fileb://$($wildcardService.KeyPath)",
            '--certificate-chain', "fileb://$chainPath",
            '--query', 'CertificateArn', '--output', 'text'
        )
    }

    $metadata = Invoke-AwsText -Operation 'metadatos ACM del certificado wildcard' -Arguments @(
        'acm', 'describe-certificate', '--profile', $AwsProfile, '--region', $AwsRegion,
        '--certificate-arn', $existingArn,
        '--query', 'Certificate.[Status,NotAfter,SubjectAlternativeNames]', '--output', 'json'
    ) | ConvertFrom-Json

    if ($metadata[0] -ne 'ISSUED' -or (Convert-AwsCertificateDate -Value $metadata[1]) -le [DateTimeOffset]::UtcNow) {
        throw 'El certificado ACM wildcard no está vigente.'
    }

    if (-not @($metadata[2]).Contains($wildcardService.DnsName)) {
        throw 'El certificado ACM wildcard no contiene el SAN esperado.'
    }

    $acmCertificatePath = Join-Path $OutputDirectory 'qa-alb-wildcard-acm.pem'
    $temporaryFiles.Add($acmCertificatePath)
    $acmCertificate = Invoke-AwsText -Operation 'lectura del certificado ACM wildcard' -Arguments @(
        'acm', 'get-certificate', '--profile', $AwsProfile, '--region', $AwsRegion,
        '--certificate-arn', $existingArn, '--query', 'Certificate', '--output', 'json'
    ) | ConvertFrom-Json

    if ([string]::IsNullOrWhiteSpace($acmCertificate)) {
        throw 'ACM no devolvió el certificado wildcard.'
    }

    [System.IO.File]::WriteAllText($acmCertificatePath, $acmCertificate, [System.Text.UTF8Encoding]::new($false))
    if ((Get-CertificateFingerprint -CertificatePath $wildcardService.CertificatePath) -ne (Get-CertificateFingerprint -CertificatePath $acmCertificatePath)) {
        throw 'El certificado ACM wildcard no corresponde al material local esperado.'
    }

    $certificateArns = [ordered]@{
        identity    = $existingArn
        patient     = $existingArn
        appointment = $existingArn
        consultation = $existingArn
    }

    $tfvarsContent = [System.IO.File]::ReadAllText($TerraformVarsPath)
    $loadBalancerBlock = @"
# BEGIN ALERGOASSIST INTERNAL ALB DISCOVERY
  load_balancer = {
    internal_alb_discovery = {
      certificate_arns = {
        identity    = "$($certificateArns.identity)"
        patient     = "$($certificateArns.patient)"
        appointment = "$($certificateArns.appointment)"
        consultation = "$($certificateArns.consultation)"
      }
    }
  }
# END ALERGOASSIST INTERNAL ALB DISCOVERY
"@

    $managedBlockPattern = '(?ms)# BEGIN ALERGOASSIST INTERNAL ALB DISCOVERY.*?# END ALERGOASSIST INTERNAL ALB DISCOVERY'
    if ([regex]::IsMatch($tfvarsContent, $managedBlockPattern)) {
        $updatedTfvars = [regex]::Replace($tfvarsContent, $managedBlockPattern, $loadBalancerBlock.Trim())
    }
    elseif ($tfvarsContent -match 'internal_alb_discovery') {
        $hasAllCurrentArns = @($certificateArns.Values | Where-Object { $tfvarsContent.Contains($_) }).Count -eq 4
        if (-not $hasAllCurrentArns) {
            throw 'El tfvars contiene internal_alb_discovery no administrado por este script y con ARN diferente.'
        }

        $updatedTfvars = $tfvarsContent
    }
    else {
        $closingPattern = '(?m)\r?\n}\s*$'
        if ([regex]::Matches($tfvarsContent, $closingPattern).Count -ne 1) {
            throw 'No se pudo localizar de forma segura el cierre del bloque deployment.'
        }

        $updatedTfvars = [regex]::Replace($tfvarsContent, $closingPattern, "`r`n$loadBalancerBlock`r`n}")
    }

    [System.IO.File]::WriteAllText($TerraformVarsPath, $updatedTfvars, [System.Text.UTF8Encoding]::new($false))

    Push-Location $TerraformRoot
    try {
        & terraform plan "-var-file=$TerraformVarsPath" "-out=$PlanPath" -detailed-exitcode -no-color
        $planExitCode = $LASTEXITCODE
    }
    finally {
        Pop-Location
    }

    if ($planExitCode -notin @(0, 2)) {
        throw "Terraform plan falló con código $planExitCode."
    }

    & icacls.exe $PlanPath /inheritance:r /grant:r "*$([System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value):(F)" '*S-1-5-18:(F)' 2>$null | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw 'No se pudieron proteger las ACL del plan Terraform.'
    }

    Push-Location $TerraformRoot
    try {
        $plan = & terraform show -json $PlanPath | ConvertFrom-Json
        if ($LASTEXITCODE -ne 0) {
            throw 'No se pudo leer el plan Terraform.'
        }
    }
    finally {
        Pop-Location
    }

    $persistentChanges = $plan.resource_changes | Where-Object {
        ($_.change.actions -contains 'delete') -and
        ($_.address -match 'network|database|peering|secretsmanager_secret|aws_ecs_cluster|app_cluster|autoscaling|aws_nat_gateway|aws_eip|aws_vpc_endpoint')
    }

    if (@($persistentChanges).Count -gt 0) {
        $addresses = @($persistentChanges | ForEach-Object { $_.address }) -join ', '
        throw "El plan intenta destruir o reemplazar recursos persistentes: $addresses"
    }

    Write-Host "Cuenta QA confirmada: $ExpectedAccountId"
    Write-Host "Certificados ALB y ACM verificados para los tres servicios."
    Write-Host "Configuración actualizada: $TerraformVarsPath"
    Write-Host "Plan generado: $PlanPath"
    Write-Host 'No se detectaron eliminaciones de recursos persistentes.'
}
finally {
    if ($null -ne $caPassword) {
        $caPassword.Dispose()
    }

    foreach ($temporaryFile in $temporaryFiles) {
        if (Test-Path -LiteralPath $temporaryFile) {
            Remove-Item -LiteralPath $temporaryFile -Force -ErrorAction SilentlyContinue
        }
    }

    if ($null -eq $previousProfile) { Remove-Item Env:AWS_PROFILE -ErrorAction SilentlyContinue } else { $env:AWS_PROFILE = $previousProfile }
    if ($null -eq $previousRegion) { Remove-Item Env:AWS_REGION -ErrorAction SilentlyContinue } else { $env:AWS_REGION = $previousRegion }
}
