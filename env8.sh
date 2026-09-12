# Baseline build environment for Ergo (matches ergoplatform/ergo CI: adopt@1.8)
export JAVA_HOME=/usr/lib/jvm/java-8-openjdk-amd64
export PATH="$JAVA_HOME/bin:/opt/tools/sbt/bin:$PATH"
export SBT_OPTS="-Xmx4G -Xss64m -XX:MaxMetaspaceSize=1G"
