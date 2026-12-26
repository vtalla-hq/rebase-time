#!/usr/bin/env bash
# Runs in Linux with Docker and Java 21:
#   chaos.sh build            package the services and the harness into ~/rebase-chaos
#   chaos.sh run   [options]  kill runs, see README.md
#   chaos.sh bench [options]  speed without kills
# Takes /tmp/heavy.lock itself while containers are up, so do not wrap it in that lock.
set -euo pipefail
repo=$(cd "$(dirname "$0")/.." && pwd)
work=${CHAOS_WORK:-$HOME/rebase-chaos}

if [ "${1:-}" = build ]; then
  mkdir -p "$work/src" "$work/jars"
  # A copy, because building on a Windows drive is slow and other builds may use target/.
  rsync -a --delete --exclude target --exclude node_modules --exclude /.git --exclude /data \
    --exclude /console --exclude /infra "$repo/" "$work/src/"
  modules=scheduler,seed,chaos
  if [ -f "$repo/migrator/src/main/resources/application.yml" ] && [ -z "${CHAOS_NO_MIGRATOR:-}" ]; then
    modules=$modules,migrator
  fi
  cd "$work/src"
  MAVEN_OPTS=${MAVEN_OPTS:--Xmx512m} sh ./mvnw -B -ntp -q -pl "$modules" -am package -DskipTests
  for m in ${modules//,/ }; do cp "$m"/target/"$m"-*-exec.jar "$work/jars/$m.jar"; done
  commit=$(git -C "$repo" rev-parse --short HEAD)
  if [ -n "$(git -C "$repo" status --porcelain -- rules scheduler migrator seed chaos pom.xml)" ]; then
    commit="$commit plus uncommitted changes"
  fi
  echo "$commit" > "$work/jars/commit.txt"
  ls -l "$work/jars"
  exit
fi

export CHAOS_COMMAND="bash chaos/chaos.sh $*"
CHAOS_COMMIT=$(cat "$work/jars/commit.txt")
export CHAOS_COMMIT
cd "$repo"
exec flock /tmp/heavy.lock java -Xmx384m -jar "$work/jars/chaos.jar" "$@" --jars "$work/jars"
