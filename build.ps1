$gradleArgs = @($args)
$ErrorActionPreference = 'Stop'
$script:buildResult = 1

function Get-ToolOutput([string]$Executable, [string[]]$Arguments) {
    $previous = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        $output = ((& $Executable @Arguments 2>&1 | ForEach-Object { $_.ToString() }) -join [Environment]::NewLine).Trim()
        $code = $LASTEXITCODE
        return @{ Output = $output; ExitCode = $code }
    } finally {
        $ErrorActionPreference = $previous
    }
}

function Get-Checksum([string]$Url) {
    $response = Invoke-WebRequest -UseBasicParsing -Uri $Url
    $content = $response.Content
    if ($content -is [byte[]]) { $content = [Text.Encoding]::ASCII.GetString($content) }
    $checksum = ([string]$content).Trim()
    if ($checksum -notmatch '^[a-fA-F0-9]{64}$') { throw "Invalid Gradle SHA-256 response: $Url" }
    return $checksum
}

function Invoke-Build {
    $stage = 'bootstrap'
    try {
        Set-Location -LiteralPath $PSScriptRoot
        $root = (Get-Location).Path
        Write-Host "[AC] PowerShell $($PSVersionTable.PSVersion)"
        Write-Host "[AC] Workspace: $root"
        $stage = 'JDK 25 discovery'
        Write-Host "[AC] $stage"
        $dirs = @()
        if ($env:JAVA_HOME) { $dirs += $env:JAVA_HOME.Trim('"') }
        foreach ($base in @(
            "$env:ProgramFiles\Eclipse Adoptium", "$env:ProgramFiles\Java",
            "$env:ProgramFiles\Microsoft", "$env:ProgramFiles\Zulu",
            "$env:ProgramFiles\BellSoft", "$env:ProgramFiles\Amazon Corretto",
            "$env:LOCALAPPDATA\Programs\Eclipse Adoptium", "$env:USERPROFILE\.jdks",
            "$env:USERPROFILE\.gradle\jdks"
        )) {
            if (Test-Path -LiteralPath $base -PathType Container) {
                $dirs += @(Get-ChildItem -LiteralPath $base -Directory -ErrorAction SilentlyContinue | ForEach-Object FullName)
            }
        }
        $dirs += @(Get-Command javac.exe -All -ErrorAction SilentlyContinue | ForEach-Object {
            Split-Path -Parent (Split-Path -Parent $_.Source)
        })
        foreach ($base in @("$env:APPDATA\PrismLauncher\java", "$env:LOCALAPPDATA\PrismLauncher\java")) {
            if (Test-Path -LiteralPath $base -PathType Container) {
                $dirs += @(Get-ChildItem -LiteralPath $base -Filter javac.exe -File -Recurse -ErrorAction SilentlyContinue | ForEach-Object { Split-Path -Parent $_.DirectoryName })
            }
        }
        $jdk = $null
        foreach ($dir in $dirs | Where-Object { $_ } | Select-Object -Unique) {
            $exe = Join-Path $dir 'bin\javac.exe'
            $javaExe = Join-Path $dir 'bin\java.exe'
            if (!(Test-Path -LiteralPath $exe -PathType Leaf) -or !(Test-Path -LiteralPath $javaExe -PathType Leaf)) {
                Write-Host "[AC] Skipping incomplete JDK: $dir"
                continue
            }
            $probe = Get-ToolOutput $exe @('-version')
            Write-Host "[AC] JDK candidate: $dir | exit=$($probe.ExitCode) | $($probe.Output)"
            if ($probe.ExitCode -eq 0 -and $probe.Output -match '(?m)^javac 25(?:[.\s+-]|$)') {
                $javaProbe = Get-ToolOutput $javaExe @('-version')
                Write-Host "[AC] Java runtime: $($javaProbe.Output)"
                if ($javaProbe.ExitCode -eq 0 -and $javaProbe.Output -match '(?m)^(?:openjdk|java) version "25(?:[.\s+"-]|$)') {
                    $jdk = $dir
                    break
                }
            }
        }
        if (!$jdk) { throw 'JDK 25 not found. Set JAVA_HOME to a JDK 25 installation (not a JRE).' }
        $env:JAVA_HOME = $jdk
        $env:Path = "$jdk\bin;$env:Path"
        Write-Host "[AC] Selected JDK 25: $jdk"

        $stage = 'Gradle discovery'
        $version = '9.2.1'
        $distRoot = Join-Path $root '.gradle-dist'
        $gradle = Join-Path $distRoot "gradle-$version\bin\gradle.bat"
        $candidates = @($gradle)
        if ($env:GRADLE_HOME) { $candidates += (Join-Path ($env:GRADLE_HOME.Trim('"')) 'bin\gradle.bat') }
        $candidates += @(Get-Command gradle.bat -All -ErrorAction SilentlyContinue | ForEach-Object Source)
        $selectedGradle = $null
        foreach ($candidate in $candidates | Select-Object -Unique) {
            if (!(Test-Path -LiteralPath $candidate -PathType Leaf)) { continue }
            $probe = Get-ToolOutput $candidate @('--version', '--console=plain')
            Write-Host "[AC] Gradle candidate: $candidate | exit=$($probe.ExitCode)"
            Write-Host $probe.Output
            if ($probe.ExitCode -eq 0 -and $probe.Output -match '(?m)^Gradle 9\.2\.1\s*$') {
                $selectedGradle = $candidate
                break
            }
        }
        if (!$selectedGradle) {
            $stage = 'Gradle download and SHA-256 verification'
            New-Item -ItemType Directory -Force -Path $distRoot | Out-Null
            $url = "https://services.gradle.org/distributions/gradle-$version-bin.zip"
            $zip = Join-Path $distRoot "gradle-$version-bin.zip"
            $partial = "$zip.part"
            $ProgressPreference = 'SilentlyContinue'
            [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
            Write-Host "[AC] Fetching checksum: $url.sha256"
            $expected = Get-Checksum "$url.sha256"
            if (!(Test-Path -LiteralPath $zip -PathType Leaf) -or (Get-FileHash -Algorithm SHA256 -LiteralPath $zip).Hash -ne $expected) {
                Write-Host "[AC] Downloading Gradle $version from $url"
                Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $partial
                if ((Get-FileHash -Algorithm SHA256 -LiteralPath $partial).Hash -ne $expected) { throw 'Gradle SHA-256 validation failed.' }
                Move-Item -LiteralPath $partial -Destination $zip -Force
            }
            Write-Host "[AC] Gradle SHA-256 verified: $expected"
            $stage = 'Gradle extraction'
            Write-Host "[AC] Extracting Gradle $version"
            Expand-Archive -LiteralPath $zip -DestinationPath $distRoot -Force
            if (!(Test-Path -LiteralPath $gradle -PathType Leaf)) { throw "Gradle executable missing after extraction: $gradle" }
            $probe = Get-ToolOutput $gradle @('--version', '--console=plain')
            Write-Host $probe.Output
            if ($probe.ExitCode -ne 0 -or $probe.Output -notmatch '(?m)^Gradle 9\.2\.1\s*$') { throw 'Downloaded Gradle failed its version check.' }
            $selectedGradle = $gradle
        }
        $stage = 'Gradle clean build'
        Write-Host "[AC] Gradle: $selectedGradle"
        Write-Host "[AC] Running clean build --stacktrace"
        $previous = $ErrorActionPreference
        try {
            $ErrorActionPreference = 'Continue'
            & $selectedGradle --no-daemon --console=plain clean build --stacktrace @gradleArgs
            $result = $LASTEXITCODE
        } finally {
            $ErrorActionPreference = $previous
        }
        if ($result -ne 0) {
            Write-Host "[AC] Gradle failed with exit code $result"
            $script:buildResult = $result
            return
        }
        $stage = 'artifact verification'
        $properties = Get-Content -LiteralPath (Join-Path $root 'gradle.properties') -Raw | ConvertFrom-StringData
        $modVersion = $properties['mod_version']
        $minecraftVersion = $properties['minecraft_version']
        if (!$modVersion -or !$minecraftVersion) { throw 'Missing mod_version or minecraft_version in gradle.properties.' }
        $jar = Join-Path $root "build\libs\agricultural-connector-$modVersion-neoforge-$minecraftVersion.jar"
        if (!(Test-Path -LiteralPath $jar -PathType Leaf)) { throw "Expected JAR not found: $jar" }
        Write-Host "[AC] Build complete: $jar"
        Write-Host "[AC] SHA-256: $((Get-FileHash -Algorithm SHA256 -LiteralPath $jar).Hash)"
        $script:buildResult = 0
    } catch {
        Write-Host "[AC] FAILED during: $stage"
        Write-Host ($_ | Format-List * -Force | Out-String)
        if ($_.ScriptStackTrace) { Write-Host $_.ScriptStackTrace }
        $script:buildResult = 1
    }
}

$writer = $null
try {
    $logDirectory = Join-Path $PSScriptRoot 'logs'
    $logPath = Join-Path $logDirectory 'build.log'
    $previousLog = Join-Path $logDirectory 'build.previous.log'
    New-Item -ItemType Directory -Force -Path $logDirectory | Out-Null
    if (Test-Path -LiteralPath $logPath -PathType Leaf) {
        Copy-Item -LiteralPath $logPath -Destination $previousLog -Force
    }
    $stream = [System.IO.FileStream]::new($logPath, [System.IO.FileMode]::Create, [System.IO.FileAccess]::Write, [System.IO.FileShare]::Read)
    try {
        $writer = [System.IO.StreamWriter]::new($stream, [System.Text.UTF8Encoding]::new($false))
    } catch {
        $stream.Dispose()
        throw
    }
    $writer.AutoFlush = $true
    & {
        Write-Host "[AC] Build started: $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')"
        Invoke-Build
        Write-Host "[AC] Build finished: $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss') - exit code $script:buildResult"
    } *>&1 | ForEach-Object {
        $line = $_.ToString()
        $writer.WriteLine($line)
        [Console]::WriteLine($line)
    }
} catch {
    $script:buildResult = 1
    $message = "[AC] Build launcher failed: $($_.Exception.Message)"
    [Console]::Error.WriteLine($message)
    if ($null -ne $writer) {
        try { $writer.WriteLine($message) } catch { [Console]::Error.WriteLine($_.Exception.Message) }
    }
} finally {
    if ($null -ne $writer) { $writer.Dispose() }
}
exit $script:buildResult
