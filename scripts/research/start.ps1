param([switch]$Build, [string]$PrivateConfig = '', [string]$SharedModelConfig = '')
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
if ($SharedModelConfig) {
    $researchShared = @{}
    foreach ($line in Get-Content -LiteralPath $SharedModelConfig) {
        if ($line -match '^\s*([A-Z][A-Z0-9_]*)\s*=(.*)$') {
            $researchShared[$Matches[1]] = $Matches[2].Trim().Trim('"').Trim("'")
        }
    }
    $researchRoleVariables = @{
        AI_EMBEDDING_BASE_URL = @('AI_EMBEDDING_BASE_URL', 'RAG_EMBEDDING_BASE_URL')
        AI_EMBEDDING_API_KEY = @('AI_EMBEDDING_API_KEY', 'RAG_EMBEDDING_API_KEY', 'RAG_EMBEDDING_APIKEY')
        AI_OCR_BASE_URL = @('AI_OCR_BASE_URL', 'OCR_BASE_URL')
        AI_OCR_API_KEY = @('AI_OCR_API_KEY', 'OCR_API_KEY', 'OCR_APIKEY')
    }
    foreach ($researchTarget in $researchRoleVariables.Keys) {
        foreach ($researchSource in $researchRoleVariables[$researchTarget]) {
            if ($researchShared.ContainsKey($researchSource) -and $researchShared[$researchSource]) {
                [Environment]::SetEnvironmentVariable($researchTarget, $researchShared[$researchSource], 'Process')
                break
            }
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
