function ConvertTo-PgPassField {
    param([Parameter(Mandatory = $true)][string]$Value)

    if ($Value.IndexOf([char]0) -ge 0 -or $Value -match '[\r\n]') {
        throw 'A PostgreSQL credential field contains unsupported control characters.'
    }

    return $Value.Replace('\', '\\').Replace(':', '\:')
}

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
            throw 'Unable to restrict permissions on the temporary PostgreSQL credential file.'
        }
    }
}

function New-PostgresPasswordFile {
    param(
        [Parameter(Mandatory = $true)][string]$Username,
        [Parameter(Mandatory = $true)][string]$Password
    )

    $path = Join-Path ([System.IO.Path]::GetTempPath()) ("alergoassist-pgpass-{0}.tmp" -f ([guid]::NewGuid()))
    try {
        $line = "*:*:*:$(ConvertTo-PgPassField -Value $Username):$(ConvertTo-PgPassField -Value $Password)"
        [System.IO.File]::WriteAllText($path, "$line`n", [System.Text.UTF8Encoding]::new($false))
        Protect-SecretFile -Path $path
        return $path
    } catch {
        Remove-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue
        throw
    }
}
