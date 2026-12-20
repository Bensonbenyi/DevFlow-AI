# 依次验证前端、实库集成测试和 Maven 依赖树。
. "$PSScriptRoot/env.ps1"
Push-Location web
try {
  Invoke-Checked npm.cmd ci
  Invoke-Checked npm.cmd run typecheck
  Invoke-Checked npm.cmd test
  Invoke-Checked npm.cmd run build
} finally { Pop-Location }
# 复用已有 Chrome 测试环境，独立验证外部开关和重做表单。
if($env:I05_BROWSER -eq '1'){Invoke-Checked node scripts/verify-agents.mjs}
& "$PSScriptRoot/build-worker.ps1"
& "$PSScriptRoot/verify-migration.ps1" -Full
Invoke-Checked node docs/baseline/check-tree.mjs X01 server/target/tree.json
