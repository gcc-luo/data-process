#!/usr/bin/env sh
set -e
cd "$(dirname "$0")"
if [ ! -f config/application.properties ]; then
  echo "缺少 config/application.properties，请参考 部署说明.txt"
  exit 1
fi
if grep -q "CHANGE_ME" config/application.properties; then
  echo "请先修改 config/application.properties 中的数据库地址和账号密码"
  exit 1
fi
echo "正在启动数据治理平台，Ctrl+C 停止。"
exec java $JAVA_OPTS -jar app.jar
