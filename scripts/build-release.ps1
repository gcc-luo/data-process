param([switch]$WithTests)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$frontend = Join-Path $root 'frontend'
$backend = Join-Path $root 'backend'
$releaseRoot = Join-Path $root 'release'

foreach ($cmd in @('node', 'npm', 'mvn', 'java')) {
  if (-not (Get-Command $cmd -ErrorAction SilentlyContinue)) { throw "缺少命令: $cmd，请先安装 JDK 17、Maven 和 Node.js" }
}

Write-Host '[1/4] 构建前端 ...'
Push-Location $frontend
try {
  npm ci
  if ($LASTEXITCODE -ne 0) {
    Write-Host 'npm ci 失败（依赖可能被占用），改用 npm install ...'
    npm install --no-audit --no-fund --no-package-lock
    if ($LASTEXITCODE -ne 0) { throw '前端依赖安装失败' }
  }
  npm run build
  if ($LASTEXITCODE -ne 0) { throw '前端构建失败' }
} finally { Pop-Location }

Write-Host '[2/4] 打包后端（前端页面会内置到 jar）...'
$mvnArgs = @('-f', (Join-Path $backend 'pom.xml'))
if (-not $WithTests) { $mvnArgs += '-DskipTests' }
$mvnArgs += 'package'
& mvn @mvnArgs
if ($LASTEXITCODE -ne 0) { throw '后端打包失败' }

Write-Host '[3/4] 组装发布目录 ...'
$jar = Get-ChildItem (Join-Path $backend 'target') -Filter 'data-governance-*.jar' | Where-Object { $_.Name -notlike '*.original' } | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $jar) { throw '未找到 data-governance-*.jar' }
$version = $jar.BaseName -replace '^data-governance-', ''
$out = Join-Path $releaseRoot ("data-governance-$version")
if (Test-Path $out) { [IO.Directory]::Delete($out, $true) }
foreach ($dir in @('', 'config', 'drivers', 'logs')) { New-Item -ItemType Directory -Force -Path (Join-Path $out $dir) | Out-Null }
Copy-Item $jar.FullName (Join-Path $out 'app.jar')

$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$bytes = New-Object byte[] 32
$rng.GetBytes($bytes)
$key = [Convert]::ToBase64String($bytes)
$template = Get-Content (Join-Path $PSScriptRoot 'templates/application.properties') -Raw
$config = $template.Replace('__CREDENTIAL_KEY__', $key)
[IO.File]::WriteAllText((Join-Path $out 'config/application.properties'), $config, (New-Object System.Text.UTF8Encoding($false)))
Copy-Item (Join-Path $PSScriptRoot 'templates/start.ps1') $out
Copy-Item (Join-Path $PSScriptRoot 'templates/start.sh') $out
Copy-Item (Join-Path $PSScriptRoot 'templates/部署说明.txt') $out

Write-Host '[4/4] 生成 zip ...'
$zip = Join-Path $releaseRoot ("data-governance-$version.zip")
if (Test-Path $zip) { [IO.File]::Delete($zip) }
Compress-Archive -Path $out -DestinationPath $zip -Force
Write-Host "完成目录: $out"
Write-Host "发布压缩包: $zip"
Write-Host '安装步骤见 docs/delivery/08-部署运维说明书.md 第 6 章，或包内 部署说明.txt'
