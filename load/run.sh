#!/usr/bin/env bash
# Runs one load test scenario against a gateway that is already running.
#
#   ./gradlew bootRun                     # for steady and spike
#   ./gradlew bootRun --args='--acquiring-bank.base-url=http://localhost:8081'   # for slow-bank
#   load/run.sh steady|spike|slow-bank
#   RATE=100 load/run.sh slow-bank        # slow-bank past the point where threads run out
#
# Needs only Docker: the bank simulator, the slow-bank proxy and k6 all run in containers.
set -euo pipefail

K6_IMAGE="grafana/k6:0.54.0"
SCENARIO="${1:-}"
case "$SCENARIO" in
  steady|spike|slow-bank) ;;
  *) echo "usage: $0 steady|spike|slow-bank" >&2; exit 2 ;;
esac

cd "$(dirname "$0")/.."

docker compose up -d --wait bank_simulator >/dev/null
if [ "$SCENARIO" = "slow-bank" ]; then
  docker compose -f load/docker-compose.yml up -d >/dev/null
else
  docker compose -f load/docker-compose.yml down >/dev/null 2>&1 || true
fi

if ! curl -fs localhost:8091/actuator/health/readiness >/dev/null; then
  echo "The gateway is not running: start it with ./gradlew bootRun (see the top of $0)." >&2
  exit 1
fi

# A real payment through the gateway tells us which bank it is talking to: only the slow-bank
# proxy takes 2s or more.
probe_seconds=$(curl -s -o /dev/null -w '%{time_total}' -H 'Content-Type: application/json' \
  -d "{\"card_number\":\"4000000000000001\",\"expiry_month\":4,\"expiry_year\":$(( $(date -u +%Y) + 1 )),\"currency\":\"GBP\",\"amount\":100,\"cvv\":\"123\"}" \
  localhost:8090/payments)
slow=$(awk -v s="$probe_seconds" 'BEGIN { print (s >= 1.5) ? "yes" : "no" }')
if [ "$SCENARIO" = "slow-bank" ] && [ "$slow" = "no" ]; then
  echo "The gateway is not using the slow bank. Restart it with:" >&2
  echo "  ./gradlew bootRun --args='--acquiring-bank.base-url=http://localhost:8081'" >&2
  exit 1
fi
if [ "$SCENARIO" != "slow-bank" ] && [ "$slow" = "yes" ]; then
  echo "The gateway is using the slow bank. Restart it with plain ./gradlew bootRun." >&2
  exit 1
fi

mkdir -p load/results
docker run --rm -i \
  --add-host=host.docker.internal:host-gateway \
  -v "$PWD/load:/load" \
  -e SCENARIO="$SCENARIO" \
  -e RATE="${RATE:-}" \
  -e BASE_URL=http://host.docker.internal:8090 \
  "$K6_IMAGE" run --summary-export="/load/results/$SCENARIO${RATE:+-$RATE}.json" /load/payments.js
