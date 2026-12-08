Set-Location $PSScriptRoot
$config = Join-Path $PSScriptRoot 'config/application.properties'
if (-not (Test-Path $config)) { Write-Host '缺少 config/application.properties，请参考 部署说明.txt'; exit 1 }
if (Select-String -Path $config -Pattern 'CHANGE_ME' -Quiet) { Write-Host '请先修改 config/application.properties 中的数据库地址和账号密码'; exit 1 }
Write-Host '正在启动数据治理平台，关闭窗口或 Ctrl+C 停止。'
java -jar app.jar
