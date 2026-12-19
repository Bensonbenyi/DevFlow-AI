# 依次验证前端、实库集成测试和 Maven 依赖树。
. "$PSScriptRoot/env.ps1"
Push-Location web
try {
  Invoke-Checked npm.cmd ci
  Invoke-Checked npm.cmd run typecheck
  Invoke-Checked npm.cmd test
  Invoke-Checked npm.cmd run build
} finally { Pop-Location }
Invoke-Checked .\mvnw.cmd -B -ntp -f server/pom.xml clean verify dependency:tree '-DoutputType=json' '-DoutputFile=target/tree.json'
Invoke-Checked node docs/baseline/check-tree.mjs I01 server/target/tree.json
