# Download the pinned Maven distribution into .tools/ (git-ignored).
# Idempotent: skips when the expected version is already present.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$tools = Join-Path $root '.tools'
$version = '3.9.9'
$home = Join-Path $tools "apache-maven-$version"
if (Test-Path (Join-Path $home 'bin\mvn.cmd')) {
    Write-Output "Maven $version already present at $home"
    exit 0
}
New-Item -ItemType Directory -Force $tools | Out-Null
$zip = Join-Path $tools "apache-maven-$version-bin.zip"
$url = "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/$version/apache-maven-$version-bin.zip"
Write-Output "Downloading $url"
curl.exe -L --fail --silent --show-error -o $zip $url
if ($LASTEXITCODE -ne 0) { throw "download failed with exit $LASTEXITCODE" }
Expand-Archive -Path $zip -DestinationPath $tools -Force
Remove-Item $zip -Force
& (Join-Path $home 'bin\mvn.cmd') -v
