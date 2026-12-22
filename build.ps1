$ErrorActionPreference = "Stop"

# Convenience wrapper for Windows PowerShell users. Maven is the canonical build tool.
# Runs clean verify: compile + JUnit tests + shaded fat jar in target/.
& (Join-Path $PSScriptRoot "mvnw.cmd") -B clean verify
if ($LASTEXITCODE -ne 0) {
    throw "Maven build failed with exit code $LASTEXITCODE"
}
