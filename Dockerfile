FROM sbtscala/scala-sbt:eclipse-temurin-11.0.15_1.7.1_2.13.8 as builder
WORKDIR /mnt
COPY build.sbt findbugs-exclude.xml ./
COPY project/ project/
COPY avldb/build.sbt avldb/build.sbt
COPY avldb/project/ avldb/project/
COPY ergo-core/build.sbt ergo-core/build.sbt
COPY ergo-core/project/ ergo-core/project/
COPY ergo-wallet/build.sbt ergo-wallet/build.sbt
COPY ergo-wallet/project/ ergo-wallet/project/
RUN sbt update
COPY . ./
RUN sbt assembly
RUN mv `find target/scala-*/stripped/ -name modulus-node-*.jar` ergo.jar

FROM eclipse-temurin:11-jre-jammy
RUN apt-get update && apt-get install -y curl jq && rm -rf /var/lib/apt/lists/*
RUN adduser --disabled-password --home /home/ergo --uid 9052 --gecos "ErgoPlatform" ergo && \
    install -m 0750 -o ergo -g ergo -d /home/ergo/.ergo
USER ergo
EXPOSE 9020 9021 9022 9052 9030 9053
WORKDIR /home/ergo
VOLUME ["/home/ergo/.ergo"]
ENV MAX_HEAP 3G
COPY --from=builder /mnt/ergo.jar /home/ergo/ergo.jar

# The zkFOL predicate verifier. Not built here: it lives in a separate repository
# and cloning a private one at image build time would put credentials in the
# build. Produce it first with `bin/build-verifier.sh /path/to/zkFOL`, which pins
# the compiler and prints the id and SHA-256 to publish alongside the image.
#
# A missing library is not fatal. `ErgoApp.installPredicateVerifier` falls back to
# the test-vector stub, and a node whose verifier does not match the id the chain
# names refuses every predicate spend rather than disagreeing quietly. So an image
# built without it starts, and says so at warn, and cannot validate predicates.
COPY native/libzkfol_zinc_plus.so /home/ergo/libzkfol_zinc_plus.so

ENV _JAVA_OPTIONS "-Xms${MAX_HEAP} -Xmx${MAX_HEAP} -Dzkfol.library=/home/ergo/libzkfol_zinc_plus.so"

ENTRYPOINT ["java", "-jar", "/home/ergo/ergo.jar"]
