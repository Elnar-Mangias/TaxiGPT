param(
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$envFile = Join-Path $PSScriptRoot '.env'
$allowedNames = @('TAXIGPT_DEMO_CLIENT_LOGIN', 'TAXIGPT_DEMO_CLIENT_PASSWORD')
$loaded = @{}

if (-not (Test-Path -LiteralPath $envFile -PathType Leaf)) {
    throw 'Root .env file was not found.'
}

$lineNumber = 0
foreach ($line in [System.IO.File]::ReadAllLines($envFile)) {
    $lineNumber++
    $trimmed = $line.Trim()
    if ($trimmed.Length -eq 0 -or $trimmed.StartsWith('#')) {
        continue
    }

    $separator = $line.IndexOf('=')
    if ($separator -lt 1) {
        throw "Invalid .env entry at line $lineNumber. Expected NAME=VALUE."
    }

    $name = $line.Substring(0, $separator).Trim()
    $value = $line.Substring($separator + 1).Trim()
    if ($value.Length -ge 2 -and (($value.StartsWith('"') -and $value.EndsWith('"')) -or ($value.StartsWith("'") -and $value.EndsWith("'")))) {
        $value = $value.Substring(1, $value.Length - 2)
    }

    if ($allowedNames -notcontains $name) {
        throw "Unsupported .env variable at line $lineNumber."
    }
    if ($loaded.ContainsKey($name)) {
        throw "Duplicate .env variable at line $lineNumber."
    }

    $loaded[$name] = $value
    [System.Environment]::SetEnvironmentVariable($name, $value, 'Process')
}

foreach ($name in $allowedNames) {
    if (-not $loaded.ContainsKey($name) -or [string]::IsNullOrWhiteSpace($loaded[$name])) {
        throw "Required .env variable is missing: $name."
    }
}

if ($DryRun) {
    Write-Output 'DEMO environment loaded; password hidden. Spring Boot launch skipped.'
    exit 0
}

$mavenWrapper = Join-Path $PSScriptRoot 'mvnw.cmd'
if (-not (Test-Path -LiteralPath $mavenWrapper -PathType Leaf)) {
    throw 'mvnw.cmd was not found in the project root.'
}

Write-Output 'Starting Spring Boot; DEMO credentials are hidden.'
& $mavenWrapper spring-boot:run
exit $LASTEXITCODE
