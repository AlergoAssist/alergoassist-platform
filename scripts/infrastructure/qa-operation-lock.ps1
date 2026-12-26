[CmdletBinding()]
param(
    [ValidateSet('Acquire', 'Verify', 'Release', 'Inspect', 'Recover')]
    [string]$Action,
    [Parameter(Mandatory)] [string]$Bucket,
    [Parameter(Mandatory)] [string]$Key,
    [string]$Token,
    [string]$Operation,
    [string]$Origin,
    [string]$RunId,
    [string]$VersionId,
    [string]$ETag,
    [string]$RecoveryToken,
    [string]$RecoveryVersionId,
    [string]$RecoveryETag
)

$ErrorActionPreference = 'Stop'

function Invoke-S3Api {
    param([string[]]$Arguments)
    $result = & aws s3api @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) {
        $message = ($result | ForEach-Object { $_.ToString() } | Select-Object -Last 1)
        throw "S3 lock operation failed: $message"
    }
    $result
}

function Get-LockDocument {
    param([string]$ExpectedVersion)
    $temporary = Join-Path ([System.IO.Path]::GetTempPath()) ('alergoassist-lock-' + [guid]::NewGuid().ToString('N') + '.json')
    try {
        $args = @('get-object', '--bucket', $Bucket, '--key', $Key)
        if ($ExpectedVersion) { $args += @('--version-id', $ExpectedVersion) }
        $args += $temporary
        $metadata = Invoke-S3Api $args | ConvertFrom-Json
        $document = Get-Content -LiteralPath $temporary -Raw | ConvertFrom-Json
        [pscustomobject]@{ Document = $document; Metadata = $metadata }
    } finally {
        Remove-Item -LiteralPath $temporary -Force -ErrorAction SilentlyContinue
    }
}

function Get-CurrentMetadata {
    $raw = Invoke-S3Api @('head-object', '--bucket', $Bucket, '--key', $Key, '--output', 'json')
    $raw | ConvertFrom-Json
}

if ([string]::IsNullOrWhiteSpace($Bucket) -or [string]::IsNullOrWhiteSpace($Key)) {
    throw 'Bucket and key are required.'
}

switch ($Action) {
    'Acquire' {
        if ($Token -notmatch '^[a-f0-9-]{36}$') { throw 'Acquire requires a GUID token.' }
        if ([string]::IsNullOrWhiteSpace($Operation) -or [string]::IsNullOrWhiteSpace($Origin)) { throw 'Acquire requires operation and origin.' }
        $temporary = Join-Path ([System.IO.Path]::GetTempPath()) ('alergoassist-lock-' + $Token + '.json')
        try {
            [ordered]@{
                token = $Token
                operation = $Operation
                origin = $Origin
                run_id = $RunId
                acquired_at_utc = [DateTime]::UtcNow.ToString('o', [Globalization.CultureInfo]::InvariantCulture)
            } | ConvertTo-Json -Compress | Set-Content -LiteralPath $temporary -Encoding utf8NoBOM
            $metadata = Invoke-S3Api @('put-object', '--bucket', $Bucket, '--key', $Key, '--body', $temporary, '--if-none-match', '*', '--content-type', 'application/json', '--output', 'json') | ConvertFrom-Json
            [ordered]@{ token = $Token; version_id = $metadata.VersionId; etag = $metadata.ETag; operation = $Operation; origin = $Origin; run_id = $RunId } | ConvertTo-Json -Compress
        } finally {
            Remove-Item -LiteralPath $temporary -Force -ErrorAction SilentlyContinue
        }
    }
    'Verify' {
        if ($Token -notmatch '^[a-f0-9-]{36}$' -or [string]::IsNullOrWhiteSpace($VersionId) -or [string]::IsNullOrWhiteSpace($ETag)) { throw 'Verify requires token, version ID and ETag.' }
        $metadata = Get-CurrentMetadata
        if ($metadata.VersionId -ne $VersionId -or $metadata.ETag -ne $ETag) { throw 'The QA operation lock is not owned by this operation.' }
        $lock = Get-LockDocument $VersionId
        if ($lock.Document.token -ne $Token) { throw 'The QA operation lock token does not match.' }
        'verified'
    }
    'Release' {
        if ($Token -notmatch '^[a-f0-9-]{36}$' -or [string]::IsNullOrWhiteSpace($VersionId) -or [string]::IsNullOrWhiteSpace($ETag)) { throw 'Release requires token, version ID and ETag.' }
        $metadata = Get-CurrentMetadata
        if ($metadata.VersionId -ne $VersionId -or $metadata.ETag -ne $ETag) { throw 'Refusing to release a lock version no longer current.' }
        $lock = Get-LockDocument $VersionId
        if ($lock.Document.token -ne $Token) { throw 'Refusing to release a lock owned by another operation.' }
        Invoke-S3Api @('delete-object', '--bucket', $Bucket, '--key', $Key, '--version-id', $VersionId, '--if-match', $ETag, '--output', 'json') | Out-Null
        'released'
    }
    'Inspect' {
        $metadata = Get-CurrentMetadata
        $lock = Get-LockDocument $metadata.VersionId
        [ordered]@{ token = $lock.Document.token; operation = $lock.Document.operation; origin = $lock.Document.origin; run_id = $lock.Document.run_id; acquired_at_utc = $lock.Document.acquired_at_utc; version_id = $metadata.VersionId; etag = $metadata.ETag } | ConvertTo-Json -Compress
    }
    'Recover' {
        if ($RecoveryToken -notmatch '^[a-f0-9-]{36}$' -or [string]::IsNullOrWhiteSpace($RecoveryVersionId) -or [string]::IsNullOrWhiteSpace($RecoveryETag)) { throw 'Recovery requires the exact token, version ID and ETag from Inspect.' }
        $metadata = Get-CurrentMetadata
        if ($metadata.VersionId -ne $RecoveryVersionId -or $metadata.ETag -ne $RecoveryETag) { throw 'The inspected lock changed; refusing recovery.' }
        $lock = Get-LockDocument $RecoveryVersionId
        if ($lock.Document.token -ne $RecoveryToken) { throw 'The inspected lock token does not match.' }
        Invoke-S3Api @('delete-object', '--bucket', $Bucket, '--key', $Key, '--version-id', $RecoveryVersionId, '--if-match', $RecoveryETag, '--output', 'json') | Out-Null
        'recovered'
    }
}
