# Build environment for the Modulus node.
#
# Named for JDK 8, which is what ergoplatform/ergo CI declares (adopt@1.8) and
# what this project targets: build.sbt sets `-release 8`, so the class files are
# Java 8 whichever JDK does the building. JDK 8 is not installed everywhere, and
# `export` of a path that does not exist succeeds silently, which used to leave
# JAVA_HOME pointing at nothing and sbt unresolvable with no error said out
# loud. So take the first JDK that is actually there, and print which.

_modulus_jdk=""
for _candidate in \
  /usr/lib/jvm/java-8-openjdk-amd64 \
  /usr/lib/jvm/java-11-openjdk-amd64 \
  /usr/lib/jvm/java-17-openjdk-amd64 \
  /usr/lib/jvm/java-21-openjdk-amd64
do
  if [ -x "$_candidate/bin/java" ]; then _modulus_jdk="$_candidate"; break; fi
done

if [ -n "$_modulus_jdk" ]; then
  export JAVA_HOME="$_modulus_jdk"
  export PATH="$JAVA_HOME/bin:$PATH"
elif [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  : # one was set before this file was sourced, and it works; leave it alone
else
  echo "env8.sh: no JDK found under /usr/lib/jvm and JAVA_HOME is unset or broken." >&2
  echo "env8.sh: install JDK 8 or 11, or export JAVA_HOME yourself before sourcing." >&2
fi

# sbt lives in different places in different images. Only prepend one that is there.
for _sbtdir in /opt/tools/sbt/bin /opt/sbt/bin; do
  if [ -x "$_sbtdir/sbt" ]; then export PATH="$_sbtdir:$PATH"; break; fi
done

export SBT_OPTS="-Xmx4G -Xss64m -XX:MaxMetaspaceSize=1G"

echo "env8.sh: JAVA_HOME=${JAVA_HOME:-unset}, sbt=$(command -v sbt || echo 'NOT FOUND')" >&2

unset _modulus_jdk _candidate _sbtdir
