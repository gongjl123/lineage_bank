[CmdletBinding()]
param(
    [switch]$CheckOnly,
    [switch]$Background,
    [ValidateRange(1024, 65535)][int]$Port = 8770
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$connectionFile = Join-Path $projectRoot 'var/gaussdb-test/connection.json'
$startupFile = Join-Path $projectRoot 'var/gaussdb-test/local-start.json'
$jarPath = Join-Path $projectRoot 'val-start/target/val-start-1.0.0-SNAPSHOT.jar'
$javaPath = 'C:\Program Files\Java\jdk-17\bin\java.exe'

foreach ($requiredFile in @($connectionFile, $startupFile, $javaPath)) {
    if (-not (Test-Path -LiteralPath $requiredFile -PathType Leaf)) {
        throw "Required local file is missing: $requiredFile"
    }
}
$connectionConfig = Get-Content -LiteralPath $connectionFile -Raw -Encoding UTF8 | ConvertFrom-Json
$startupConfig = Get-Content -LiteralPath $startupFile -Raw -Encoding UTF8 | ConvertFrom-Json
$queryMode = if ($startupConfig.query_mode) { [string]$startupConfig.query_mode } else { 'snapshot' }
if ($queryMode -notin @('snapshot', 'on-demand')) {
    throw 'The local query mode must be snapshot or on-demand.'
}
if ($startupConfig.artifact_path) {
    $jarPath = [IO.Path]::GetFullPath((Join-Path $projectRoot $startupConfig.artifact_path))
    if (-not $jarPath.StartsWith(([IO.Path]::GetFullPath($projectRoot) + [IO.Path]::DirectorySeparatorChar), [StringComparison]::OrdinalIgnoreCase) -or
        [IO.Path]::GetExtension($jarPath) -ne '.jar') {
        throw 'The selected local application jar must stay within this project.'
    }
}
if (-not (Test-Path -LiteralPath $jarPath -PathType Leaf)) {
    throw "Local application jar is missing: $jarPath"
}
if ($startupConfig.artifact_sha256 -and
    (Get-FileHash -LiteralPath $jarPath -Algorithm SHA256).Hash -ne $startupConfig.artifact_sha256) {
    throw 'The local application jar does not match its verified checksum.'
}
if ($connectionConfig.schema -ne 'lineage_java_test' -or
    $connectionConfig.jdbc_url -notmatch '^jdbc:postgresql://' -or
    [string]::IsNullOrWhiteSpace($connectionConfig.username) -or
    [string]::IsNullOrWhiteSpace($connectionConfig.password)) {
    throw 'The private Java test database configuration is incomplete or targets an unexpected schema.'
}
if ($CheckOnly) {
    Write-Output "Local startup configuration checked: backend=gaussdb, schema=lineage_java_test, prefix=lineage_, heap=2g, mode=$queryMode, staged-files=gaussdb."
    Write-Output 'Credentials are read from the existing private connection file; they are not printed or copied.'
    return
}
if (Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue) {
    throw "Port $Port is occupied. Stop the current local Java application before starting this configuration."
}

$launchEnvironment = @{
    LINEAGE_PORT = [string]$Port
    LINEAGE_DB_BACKEND = 'gaussdb'
    LINEAGE_DB_URL = [string]$connectionConfig.jdbc_url
    LINEAGE_DB_SCHEMA = 'lineage_java_test'
    LINEAGE_DB_TABLE_PREFIX = 'lineage_'
    LINEAGE_DB_USERNAME = [string]$connectionConfig.username
    LINEAGE_DB_PASSWORD = [string]$connectionConfig.password
    LINEAGE_INITIALIZE_SCHEMA = 'false'
    LINEAGE_QUERY_MODE = $queryMode
}
$previousEnvironment = @{}
try {
    foreach ($name in $launchEnvironment.Keys) {
        $previousEnvironment[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
        [Environment]::SetEnvironmentVariable($name, $launchEnvironment[$name], 'Process')
    }
    Push-Location -LiteralPath $projectRoot
    try {
        Write-Output "Starting local GaussDB application at http://127.0.0.1:$Port/ (existing Java schema)."
        if ($Background) {
            $logDirectory = Join-Path $projectRoot ('var/local-java-service-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
            New-Item -ItemType Directory -Path $logDirectory -ErrorAction Stop | Out-Null
            $javaArguments = @('-Xms256m', '-Xmx2g', '-jar', ('"' + $jarPath + '"'), '--server.address=127.0.0.1')
            $application = Start-Process -FilePath $javaPath -ArgumentList $javaArguments -WorkingDirectory $projectRoot `
                -WindowStyle Hidden -RedirectStandardOutput (Join-Path $logDirectory 'server.log') `
                -RedirectStandardError (Join-Path $logDirectory 'server-error.log') -PassThru
            $processRecord = @{
                pid = $application.Id
                started_at = (Get-Date).ToString('o')
                url = "http://127.0.0.1:$Port/"
                artifact_path = $jarPath
                query_mode = $queryMode
                publication_engine = $publicationEngine
                heap_max_mib = 2048
                artifact_sha256 = (Get-FileHash -LiteralPath $jarPath -Algorithm SHA256).Hash.ToLowerInvariant()
                log_directory = $logDirectory
            }
            $processRecord | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $logDirectory 'process.json') -Encoding UTF8
            $processRecord | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $projectRoot 'var/local-java-service-latest.json') -Encoding UTF8
            Write-Output "Background Java process launched: PID=$($application.Id). Logs: $logDirectory"
            return
        }
        & $javaPath -Xms256m -Xmx2g -jar $jarPath --server.address=127.0.0.1
        if ($LASTEXITCODE -ne 0) {
            throw "Local Java application exited with code $LASTEXITCODE."
        }
    } finally {
        Pop-Location
    }
} finally {
    foreach ($name in $previousEnvironment.Keys) {
        [Environment]::SetEnvironmentVariable($name, $previousEnvironment[$name], 'Process')
    }
}
