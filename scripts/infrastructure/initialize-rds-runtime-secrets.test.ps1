$ErrorActionPreference = 'Stop'

$global:handoff = @'
{
  "logical_database_contract": {
    "identity": { "database": "identity_db", "role": "identity_app" },
    "patient": { "database": "patient_db", "role": "patient_app" },
    "appointment": { "database": "appointment_db", "role": "appointment_app" },
    "consultation": { "database": "consultation_db", "role": "consultation_app" }
  },
  "runtime_secret_arns": {
    "identity": "arn:aws:secretsmanager:us-east-1:072800617177:secret:identity",
    "patient": "arn:aws:secretsmanager:us-east-1:072800617177:secret:patient",
    "appointment": "arn:aws:secretsmanager:us-east-1:072800617177:secret:appointment",
    "consultation": "arn:aws:secretsmanager:us-east-1:072800617177:secret:consultation"
  }
}
'@

$global:published = 0
function global:terraform {
    $global:LASTEXITCODE = 0
    return $global:handoff
}
function global:aws {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)

    $global:LASTEXITCODE = 0
    $text = $Arguments -join ' '
    if ($text -match 'sts get-caller-identity') { return '072800617177' }
    if ($text -match 'describe-secret') { return 'null' }
    if ($text -match 'put-secret-value') {
        $global:published++
        return 'arn:aws:secretsmanager:us-east-1:072800617177:secret:published'
    }
    throw "Unexpected mocked AWS operation: $text"
}

$mapPath = Join-Path $env:TEMP ('alergoassist-secret-null-test-' + [guid]::NewGuid().ToString('N') + '.json')
try {
    & (Join-Path $PSScriptRoot 'initialize-rds-runtime-secrets.ps1') `
        -TerraformDirectory $PSScriptRoot `
        -AwsProfile mocked `
        -ExpectedAccountId 072800617177 `
        -ServiceMapPath $mapPath

    if ($global:published -ne 4) {
        throw "Expected four initialized secrets, received $global:published."
    }

    Write-Output 'Null VersionIdsToStages contract test: PASS'
} finally {
    Remove-Item -LiteralPath $mapPath -Force -ErrorAction SilentlyContinue
    Remove-Item Function:terraform -ErrorAction SilentlyContinue
    Remove-Item Function:aws -ErrorAction SilentlyContinue
}
