#!/bin/sh
set -e
# The Supervisor proxies the WebSocket API at http://supervisor/core/api/websocket.
export HA_URL="${HA_URL:-http://supervisor/core}"
export HA_TOKEN="${HA_TOKEN:-$SUPERVISOR_TOKEN}"
exec java -jar /app/app.jar
