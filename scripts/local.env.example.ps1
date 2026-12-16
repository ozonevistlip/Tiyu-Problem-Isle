# Copy this file to local.env.ps1 and adjust the paths for this machine.

$ProjectJavaHome = "C:\Users\Lenovo\.jdks\corretto-17.0.8.1"
$ProjectMavenBin = "D:\D\tools\apache\apache-maven-3.8.6\bin"
$ProjectNodeBin = "C:\Program Files\nodejs" # Node 20+
# Optional. Use the same settings for worker and manual Chrome login.
# $env:ACGO_CHROME = "C:\Program Files\Google\Chrome\Application\chrome.exe"
# $env:ACGO_PROFILE = Join-Path $HOME ".cppkid-acgo"
# Public invitation name or ID, never a password.
# $env:ACGO_COLLECTOR_ACCOUNT = "Public collector ID"
# $env:ACGO_CHECK_TEAM_ID = "123456789"

# Optional: used by scripts/dev.ps1 to start and verify Redis.
$ProjectRedisStartScript = "D:\D\tools\dockerData\redis\start-redis.ps1"
$ProjectRedisCli = "D:\D\tools\dockerData\redis\bin\redis-cli.exe"
