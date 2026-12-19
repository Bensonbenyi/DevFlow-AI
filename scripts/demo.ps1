# 从固定的 A/B 快照初始化示例仓库，保留已有修改。
$repo='.local/greeting-demo'
if(!(Test-Path $repo)){
  Invoke-Checked git -c core.autocrlf=false clone -b main docs/samples/i01/greeting.bundle $repo
  Invoke-Checked git -C $repo branch version-b B
  Invoke-Checked git -C $repo remote remove origin
  Invoke-Checked git -C $repo config core.autocrlf false
}
