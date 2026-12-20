# 固定 Linux x64 发行包，校验完整性后只提取非交互入口。
. "$PSScriptRoot/env.ps1"
$folder='.local/p06'
New-Item -ItemType Directory -Force "$folder/image" | Out-Null
$file="$folder/codex.tgz"
if(!(Test-Path $file)){
  Invoke-Checked curl.exe -fsSL --retry 2 https://registry.npmjs.org/@openai/codex/-/codex-0.179.0-linux-x64.tgz -o $file
}
$expected='4+3scHuHLyLkwveuIEifTvBeNJq+P66Y1S/e/b6DhJ07egobs0yjfLqDt4eLgrKHqGjjZOZGPC7D6ExlGWBMqA=='
if((Get-FileHash $file -Algorithm SHA512).Hash -cne [Convert]::ToHexString([Convert]::FromBase64String($expected))){throw 'Invalid Codex archive'}
Invoke-Checked tar.exe -xf $file -C "$folder/image" --strip-components 4 package/vendor/x86_64-unknown-linux-musl/bin/codex
Copy-Item server/codex/Relay.java "$folder/image"
Invoke-Checked docker build --platform linux/amd64 -f server/Codex.Dockerfile -t devflow-codex:0.179.0 "$folder/image"
Invoke-Checked docker image inspect --format '{{.Id}}' devflow-codex:0.179.0
