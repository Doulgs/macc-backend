#!/bin/sh
set -eu

if [ -z "${JWT_PRIVATE_KEY:-}" ]; then
    JWT_PRIVATE_KEY="$(cat /run/secrets/JWT_PRIVATE_KEY)"
fi
if [ -z "${JWT_PUBLIC_KEY:-}" ]; then
    JWT_PUBLIC_KEY="$(cat /run/secrets/JWT_PUBLIC_KEY)"
fi
export JWT_PRIVATE_KEY JWT_PUBLIC_KEY

exec su-exec almach java -XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError -jar /app/app.jar
