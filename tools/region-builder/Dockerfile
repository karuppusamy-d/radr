# RideHud region builder: one pinned image that turns an OSM extract into a RideHud regional pack.
# Build from tools/region-builder:  docker build -t ridehud-region-builder:dev .

ARG VALHALLA_IMAGE=ghcr.io/valhalla/valhalla:3.9.3@sha256:cf618ccafdead96829282acc81a70aa00947c2f28ddcf118f0194acf2fbc7e9d
ARG MAVEN_IMAGE=maven:3.9-eclipse-temurin-21@sha256:99e61abcff91a9b1333463bd8451fb18495d6eba9250ac66a338b518f8278320

FROM ${MAVEN_IMAGE} AS basemap
# Protomaps basemap tiles schema 4.15.2; bump the commit and the version label together.
ARG PROTOMAPS_COMMIT=42ffaaa4a85a41bfcb23e43cc0f5b492a5eca123
RUN apt-get update && apt-get install -y --no-install-recommends patch curl ca-certificates && rm -rf /var/lib/apt/lists/*
WORKDIR /src
RUN curl -fsSL "https://codeload.github.com/protomaps/basemaps/tar.gz/${PROTOMAPS_COMMIT}" | tar -xz --strip-components=1
COPY patches/*.patch /tmp/patches/
RUN for p in /tmp/patches/*.patch; do patch -p1 --forward < "$p" || exit 1; done
WORKDIR /src/tiles
RUN mvn -B -q dependency:go-offline
RUN mvn -B -q -DskipTests -Dspotless.check.skip=true -Dspotless.apply.skip=true package \
    && cp target/protomaps-basemap-HEAD-with-deps.jar /protomaps-basemap.jar

FROM ${VALHALLA_IMAGE}
ARG TARGETARCH
ARG PMTILES_VERSION=1.31.2
ARG PMTILES_SHA256_ARM64=f8bd47e7ea866863489cad588fbaf2f31f42e5821f7a03f009b3769f05801cb1
ARG PMTILES_SHA256_AMD64=3ed7dbf4ec2e6dfe5e25b6f70d1ffc932729f93c86db353bf514dd71010a312f
ARG PROTOMAPS_COMMIT=42ffaaa4a85a41bfcb23e43cc0f5b492a5eca123

# Protomaps' FontRegistry shapes labels through java.awt, which needs harfbuzz, freetype and at least one font.
RUN apt-get update && apt-get install -y --no-install-recommends \
      openjdk-21-jre-headless libharfbuzz0b libfreetype6 fontconfig fonts-dejavu-core \
      osmium-tool python3-pyosmium python3-shapely python3-jsonschema python3-pytest \
      rclone zstd sqlite3 jq curl ca-certificates openssh-client \
    && rm -rf /var/lib/apt/lists/*

RUN set -eu; \
    case "${TARGETARCH:-$(dpkg --print-architecture)}" in \
      arm64) asset=Linux_arm64; sum="${PMTILES_SHA256_ARM64}" ;; \
      amd64) asset=Linux_x86_64; sum="${PMTILES_SHA256_AMD64}" ;; \
      *) echo "unsupported arch" >&2; exit 1 ;; \
    esac; \
    curl -fsSL -o /tmp/pmtiles.tgz "https://github.com/protomaps/go-pmtiles/releases/download/v${PMTILES_VERSION}/go-pmtiles_${PMTILES_VERSION}_${asset}.tar.gz"; \
    echo "${sum}  /tmp/pmtiles.tgz" | sha256sum -c -; \
    tar -xzf /tmp/pmtiles.tgz -C /usr/local/bin pmtiles; rm /tmp/pmtiles.tgz; pmtiles version

COPY --from=basemap /protomaps-basemap.jar /opt/protomaps/protomaps-basemap.jar
COPY . /opt/region-builder

# Versions recorded in every manifest so a pack can be traced back to its toolchain.
ENV RIDEHUD_PROTOMAPS_JAR=/opt/protomaps/protomaps-basemap.jar \
    RIDEHUD_PROTOMAPS_COMMIT=${PROTOMAPS_COMMIT} \
    RIDEHUD_PROTOMAPS_TILES_VERSION=4.15.2 \
    RIDEHUD_PLANETILER_VERSION=0.10.2 \
    RIDEHUD_PMTILES_VERSION=${PMTILES_VERSION} \
    PYTHONPATH=/opt/region-builder \
    PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1

WORKDIR /data
ENTRYPOINT ["python3", "-m", "ridehud_region_builder"]
CMD ["--help"]
