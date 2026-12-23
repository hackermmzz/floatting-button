param(
    [Parameter(Mandatory = $true)][string]$JdkHome,
    [Parameter(Mandatory = $true)][string]$SdkRoot
)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root

$androidJar = Join-Path $SdkRoot "platforms\android-36\android.jar"
$buildTools = Join-Path $SdkRoot "build-tools\36.0.0"
$javac = Join-Path $JdkHome "bin\javac.exe"
$jar = Join-Path $JdkHome "bin\jar.exe"
$keytool = Join-Path $JdkHome "bin\keytool.exe"
$webkitVersion = "1.12.1"
$webkitSha256 = "18A0A51AD129E0C8563F031D46C8A7E61169F56AE84E562A0D75686941262111"
$dependencyCache = Join-Path ([Environment]::GetFolderPath("LocalApplicationData")) "FloatingButton\build-deps"
$webkitName = "webkit-$webkitVersion.aar"
$webkitArchive = Join-Path $dependencyCache $webkitName
$webkitJar = Join-Path $root "build\webkit-$webkitVersion.jar"

foreach ($path in @(
        $androidJar,
        $javac,
        $jar,
        $keytool,
        (Join-Path $buildTools "aapt2.exe"),
        (Join-Path $buildTools "d8.bat"),
        (Join-Path $buildTools "zipalign.exe"),
        (Join-Path $buildTools "apksigner.bat")
    )) {
    if (-not (Test-Path $path)) { throw "missing $path" }
}

if (-not (Test-Path -LiteralPath $webkitArchive -PathType Leaf) -or
        (Get-FileHash -LiteralPath $webkitArchive -Algorithm SHA256).Hash -ne $webkitSha256) {
    New-Item -ItemType Directory -Force -Path $dependencyCache | Out-Null
    $download = Join-Path $dependencyCache "$webkitName.$([Guid]::NewGuid().ToString('N')).download"
    try {
        $webkitUrl = "https://dl.google.com/dl/android/maven2/androidx/webkit/webkit/$webkitVersion/$webkitName"
        Invoke-WebRequest -Uri $webkitUrl -OutFile $download -UseBasicParsing
        if ((Get-FileHash -LiteralPath $download -Algorithm SHA256).Hash -ne $webkitSha256) {
            throw "AndroidX WebKit $webkitVersion checksum mismatch"
        }
        Move-Item -LiteralPath $download -Destination $webkitArchive -Force
    } finally {
        if (Test-Path -LiteralPath $download -PathType Leaf) {
            Remove-Item -LiteralPath $download
        }
    }
}

$oldPath = $env:Path
$oldJava = $env:JAVA_HOME
try {
    $env:JAVA_HOME = $JdkHome
    $env:Path = (Join-Path $JdkHome "bin") + ";" + $oldPath

    if (Test-Path build) { Remove-Item -Recurse -Force build }
    New-Item -ItemType Directory -Force -Path build, build\dex, build\gen, dist | Out-Null

    # The origin-scoped messaging APIs don't need a manifest merge, resources, or runtime dependencies.
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [System.IO.Compression.ZipFile]::OpenRead($webkitArchive)
    try {
        [System.IO.Compression.ZipFileExtensions]::ExtractToFile($archive.GetEntry("classes.jar"), $webkitJar)
        $license = $archive.GetEntry("META-INF/androidx/webkit/webkit/LICENSE.txt")
        $licensePath = Join-Path $root "build\$($license.FullName)"
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $licensePath) | Out-Null
        [System.IO.Compression.ZipFileExtensions]::ExtractToFile($license, $licensePath)
    } finally {
        $archive.Dispose()
    }

    & (Join-Path $buildTools "aapt2.exe") compile --dir res -o build\compiled.zip
    if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }
    & (Join-Path $buildTools "aapt2.exe") link -o build\base.apk --manifest AndroidManifest.xml -I $androidJar --java build\gen build\compiled.zip
    if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

    $appSources = @(Get-ChildItem src -Recurse -Filter *.java | ForEach-Object FullName)
    $generatedSources = @(Get-ChildItem build\gen -Recurse -Filter *.java | ForEach-Object FullName)
    & $javac --release 11 -encoding UTF-8 -classpath "$androidJar;$webkitJar" -d build\classes @($appSources + $generatedSources)
    if ($LASTEXITCODE -ne 0) { throw "javac failed" }

    $classes = @(Get-ChildItem build\classes -Recurse -Filter *.class | ForEach-Object FullName)
    & (Join-Path $buildTools "d8.bat") --min-api 26 --lib $androidJar --output build\dex @classes $webkitJar
    if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

    Copy-Item build\base.apk build\unsigned.apk
    Push-Location build
    & $jar uf unsigned.apk -C dex classes.dex -C .. assets -C . META-INF
    if ($LASTEXITCODE -ne 0) { throw "jar package failed" }
    Pop-Location

    & (Join-Path $buildTools "zipalign.exe") -p -f 4 build\unsigned.apk build\aligned.apk
    if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

    $keystore = Join-Path $root "debug.keystore"
    if (-not (Test-Path -LiteralPath $keystore -PathType Leaf)) {
        throw "missing signing keystore $keystore"
    }

    $apk = Join-Path $root "dist\floating-button.apk"
    & (Join-Path $buildTools "apksigner.bat") sign --ks $keystore --ks-pass pass:android --key-pass pass:android --out $apk build\aligned.apk
    if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }
    & (Join-Path $buildTools "apksigner.bat") verify --verbose $apk
    if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }
    Write-Output "APK $apk"
} finally {
    $env:Path = $oldPath
    if ($null -eq $oldJava) {
        Remove-Item Env:JAVA_HOME -ErrorAction SilentlyContinue
    } else {
        $env:JAVA_HOME = $oldJava
    }
}
