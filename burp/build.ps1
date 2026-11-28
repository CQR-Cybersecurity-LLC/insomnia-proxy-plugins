<#
  build.ps1 — Build insomnia-burp.jar with only a JDK (no Gradle/Maven needed).

  Downloads the Burp Montoya API jar (compile-only) from Maven Central, compiles
  every .java under src/main/java, and packages dist/insomnia-burp.jar.

  Usage:
      powershell -ExecutionPolicy Bypass -File build.ps1
      powershell -File build.ps1 -MontoyaVersion 2026.7
#>
param(
    [string]$MontoyaVersion = "2025.5"
)

$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $here

$libDir   = Join-Path $here "lib"
$buildDir = Join-Path $here "build\classes"
$distDir  = Join-Path $here "dist"
$srcDir   = Join-Path $here "src\main\java"
$jarName  = "insomnia-burp.jar"
$montoyaJar = Join-Path $libDir "montoya-api-$MontoyaVersion.jar"
$montoyaUrl = "https://repo1.maven.org/maven2/net/portswigger/burp/extensions/montoya-api/$MontoyaVersion/montoya-api-$MontoyaVersion.jar"

New-Item -ItemType Directory -Force -Path $libDir, $buildDir, $distDir | Out-Null

if (-not (Test-Path $montoyaJar)) {
    Write-Host "[*] Downloading Montoya API $MontoyaVersion ..."
    Invoke-WebRequest -Uri $montoyaUrl -OutFile $montoyaJar
} else {
    Write-Host "[*] Using cached $montoyaJar"
}

Write-Host "[*] Compiling sources ..."
$sources = Get-ChildItem -Recurse -Path $srcDir -Filter *.java | ForEach-Object { $_.FullName }
if (-not $sources) { throw "No .java sources found under $srcDir" }

# Clean previous classes
Remove-Item -Recurse -Force -Path (Join-Path $buildDir "*") -ErrorAction SilentlyContinue

& javac -encoding UTF-8 --release 17 -cp $montoyaJar -d $buildDir @sources
if ($LASTEXITCODE -ne 0) { throw "javac failed (exit $LASTEXITCODE)" }

# Copy non-code resources (META-INF/services service descriptor, etc.)
$resDir = Join-Path $srcDir "..\resources"
$resDir = [System.IO.Path]::GetFullPath($resDir)
if (Test-Path $resDir) {
    Write-Host "[*] Copying resources ..."
    Get-ChildItem -Recurse -File -Path $resDir | ForEach-Object {
        $rel = $_.FullName.Substring($resDir.Length).TrimStart('\','/')
        $dest = Join-Path $buildDir $rel
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $dest) | Out-Null
        Copy-Item -Force $_.FullName $dest
    }
}

Write-Host "[*] Packaging $jarName ..."
$manifest = Join-Path $here "build\MANIFEST.MF"
@"
Manifest-Version: 1.0
Implementation-Title: Insomnia MCP Burp Extension
Implementation-Version: 1.0.0

"@ | Set-Content -Encoding ASCII $manifest

$jarPath = Join-Path $distDir $jarName
& jar --create --file $jarPath --manifest $manifest -C $buildDir .
if ($LASTEXITCODE -ne 0) { throw "jar failed (exit $LASTEXITCODE)" }

Write-Host ""
Write-Host "[+] Built: $jarPath"
Write-Host "    Load in Burp -> Extensions -> Add -> Java -> select this jar."
