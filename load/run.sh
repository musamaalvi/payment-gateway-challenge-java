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
fi

if ! curl -fs localhost:8091/actuator/health/readiness >/dev/null; then
  echo "The gateway is not running: start it with ./gradlew bootRun (see the top of $0)." >&2
  exit 1
fi

expiry_year=$(( $(date -u +%Y) + 1 ))

# The simulator's container can be up before Mountebank is listening, so wait until it answers.
for _ in $(seq 1 30); do
  code=$(curl -s -o /dev/null -w '%{http_code}' -H 'Content-Type: application/json' \
    -d "{\"card_number\":\"4000000000000001\",\"expiry_date\":\"04/$expiry_year\",\"currency\":\"GBP\",\"amount\":1,\"cvv\":\"123\"}" \
    localhost:8080/payments || true)
  [ "$code" = "200" ] && break
  sleep 1
done
if [ "$code" != "200" ]; then
  echo "The bank simulator on :8080 is not answering (last status: $code)." >&2
  exit 1
fi

# A real payment through the gateway tells us which bank it is talking to: only the slow-bank
# proxy takes 2s or more. Only a 201 counts, since a fast 502 says nothing about the bank's speed.
probe() {
  curl -s -o /dev/null -w '%{http_code} %{time_total}\n' -H 'Content-Type: application/json' \
    -d "{\"card_number\":\"4000000000000001\",\"expiry_month\":4,\"expiry_year\":$expiry_year,\"currency\":\"GBP\",\"amount\":100,\"cvv\":\"123\"}" \
    localhost:8090/payments
}
read -r probe_status probe_seconds < <(probe)
if [ "$probe_status" != "201" ]; then
  echo "A probe payment through the gateway returned HTTP $probe_status, expected 201." >&2
  echo "Check the gateway log: it may not be able to reach its bank." >&2
  exit 1
fi
slow=$(awk -v s="$probe_seconds" 'BEGIN { print (s >= 1.5) ? "yes" : "no" }')
gateway_pid=$(lsof -tiTCP:8090 -sTCP:LISTEN 2>/dev/null | head -1)
if [ "$SCENARIO" = "slow-bank" ] && [ "$slow" = "no" ]; then
  echo "The gateway on :8090 (pid ${gateway_pid:-unknown}) answered a probe payment in" \
    "${probe_seconds}s, so it is not using the slow bank (2-8s). Stop it and restart with:" >&2
  echo "  ./gradlew bootRun --args='--acquiring-bank.base-url=http://localhost:8081'" >&2
  exit 1
fi
if [ "$SCENARIO" != "slow-bank" ] && [ "$slow" = "yes" ]; then
  echo "The gateway on :8090 (pid ${gateway_pid:-unknown}) took ${probe_seconds}s for a probe" \
    "payment, so it is using the slow bank. Stop it and restart with plain ./gradlew bootRun." >&2
  exit 1
fi
echo "Gateway pid ${gateway_pid:-unknown}: probe payment took ${probe_seconds}s."

mkdir -p load/results
docker run --rm -i \
  --add-host=host.docker.internal:host-gateway \
  -v "$PWD/load:/load" \
  -e SCENARIO="$SCENARIO" \
  -e RATE="${RATE:-}" \
  -e BASE_URL=http://host.docker.internal:8090 \
  "$K6_IMAGE" run --summary-export="/load/results/$SCENARIO${RATE:+-$RATE}.json" /load/payments.js
