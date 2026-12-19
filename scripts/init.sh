#!/bin/bash
# 创建独立迁移与运行角色以及业务库和测试库。
set -eu
psql -v ON_ERROR_STOP=1 -U postgres -v app="$APP_PASSWORD" -v mig="$MIG_PASSWORD" <<'SQL'
CREATE ROLE flow_migrate LOGIN PASSWORD :'mig';
CREATE ROLE flow_app LOGIN PASSWORD :'app';
CREATE DATABASE devflow OWNER flow_migrate;
CREATE DATABASE devflow_test OWNER flow_migrate;
SQL
