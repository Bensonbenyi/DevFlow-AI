# 创建本机 RabbitMQ 队列，凭据由部署者通过环境注入。
. "$PSScriptRoot/env.ps1"
if(!$env:DEVFLOW_RABBIT_PASSWORD){throw '请先设置 DEVFLOW_RABBIT_PASSWORD'}
Invoke-Checked docker compose --env-file .local/db.env up -d --wait rabbit
'{"queues":[{"name":"devflow.tasks","vhost":"/","durable":true,"auto_delete":false,"arguments":{}}]}' |
    docker compose --env-file .local/db.env exec -T rabbit rabbitmqctl import_definitions
if($LASTEXITCODE){throw '创建任务队列失败'}
