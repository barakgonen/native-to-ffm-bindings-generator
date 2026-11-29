#!/bin/bash
# Every test of the plugin, in order: the generators (golden.sh), the safe wrapper at run time (exceptions.sh), the
# Maven goal with what it generates at run time (samples.sh), and generated bindings beyond one jar on one class
# path (runtime.sh: two vendors, two versions, layouts, enums...). The last two need the plugin installed, and Maven.
#
#   JAVA=/path/to/jdk-25/bin/java JEXTRACT=/path/to/jextract src/test/all.sh
#
# MVN and MVN_OPTS as for samples.sh. Without Maven on the PATH (and no MVN), samples.sh is skipped, with a note.
HERE=$(cd "$(dirname "$0")" && pwd)
status=0
run() {
  echo "== $1"
  "$HERE/$1" || status=1
}
run golden.sh
run exceptions.sh
if [ -n "${MVN:-}" ] || command -v mvn > /dev/null; then
  run samples.sh
  run runtime.sh
else
  echo "== samples.sh, runtime.sh: skipped (no mvn on the PATH; set MVN)"
fi
[ $status = 0 ] && echo "all: passed" || echo "all: FAILED"
exit $status
