param([switch]$Build, [string]$PrivateConfig = '')
$ErrorActionPreference = 'Stop'
$researchRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
if ($PrivateConfig) {
    foreach ($line in Get-Content -LiteralPath $PrivateConfig) {
        if ($line -match '^\s*([A-Z][A-Z0-9_]*)\s*=(.*)$') {
            $configName = $Matches[1]
            $configValue = $Matches[2].Trim().Trim('"').Trim("'")
            [Environment]::SetEnvironmentVariable($configName, $configValue, 'Process')
        }
    }
}
$researchJdk = $env:JAVA_HOME
if ($researchJdk -and (Test-Path "$researchJdk/bin/java.exe")) { $env:JAVA_HOME = $researchJdk; $env:PATH = "$researchJdk/bin;$env:PATH" }
Push-Location "$researchRoot/ai-learning-backend"
try {
    if ($Build -or !(Test-Path target/Final_exam_question_bank-0.0.1-SNAPSHOT.jar)) {
        & mvn '-DskipTests' package
        if ($LASTEXITCODE -ne 0) { throw 'Backend build failed' }
    }
    & java -jar target/Final_exam_question_bank-0.0.1-SNAPSHOT.jar --spring.config.name=application-research
} finally { Pop-Location }
