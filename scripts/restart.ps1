# 重新加载环境变量并启动本项目的后台 JAR。
. "$PSScriptRoot/env.ps1"
Invoke-Checked docker compose --env-file .local/db.env up -d --wait
$jar='server/target/devflow-1.0.0.jar'
if(!(Test-Path $jar)){throw 'Run scripts/setup.ps1 and scripts/verify.ps1 first.'}
$runtime=Join-Path $PWD '.local\devflow.jar'
if(Test-Path .local/app.pid){
  $previous=[int](Get-Content .local/app.pid)
  $app=Get-CimInstance Win32_Process -Filter "ProcessId=$previous"
  if($app -and $app.Name -eq 'java.exe' -and $app.CommandLine.Contains($runtime)){
    Stop-Process -Id $previous -ErrorAction Stop
    Wait-Process -Id $previous -Timeout 15 -ErrorAction SilentlyContinue
  }
}
Copy-Item $jar $runtime -Force
Remove-Item Env:DB_ADMIN,Env:DB_MIG -ErrorAction SilentlyContinue
$proc=Start-Process -FilePath (Get-Command java.exe).Source -WindowStyle Hidden -ArgumentList "-XX:ActiveProcessorCount=2 -Xms128m -Xmx512m -jar `"$runtime`"" -RedirectStandardOutput "$PWD\.local\app.log" -RedirectStandardError "$PWD\.local\app.err" -PassThru
$proc.Id | Set-Content .local/app.pid
foreach($i in 1..30){
  Start-Sleep -Seconds 1
  if($proc.HasExited){throw 'Startup failed. Check .local/app.log and .local/app.err'}
  try{
    $options=Invoke-RestMethod 'http://127.0.0.1:8080/api/v1/options' -TimeoutSec 2
    if($options.v -eq 1){Write-Output "http://127.0.0.1:8080/  GLM configured = $($options.configured)";return}
  }catch{}
}
throw 'App is not responding. Check .local/app.log'
