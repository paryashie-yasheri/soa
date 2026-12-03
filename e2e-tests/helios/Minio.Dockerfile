FROM golang:1.24.8-bookworm AS toolchain
# Both Helios and its Linux test stack use this pinned community release.
ENV MINIO_RELEASE=RELEASE.2025-10-15T17-29-55Z CGO_ENABLED=0

FROM toolchain AS linux-build
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    GOBIN=/out go install "github.com/minio/minio@${MINIO_RELEASE}"

FROM toolchain AS freebsd-build
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    GOOS=freebsd GOARCH=amd64 go install -ldflags="-s -w" "github.com/minio/minio@${MINIO_RELEASE}" \
    && install -Dm755 /go/bin/freebsd_amd64/minio /out/minio

FROM scratch AS freebsd
COPY --from=freebsd-build /out/minio /minio

FROM alpine:3.22 AS linux
COPY --from=linux-build /out/minio /usr/local/bin/minio
ENTRYPOINT ["minio"]
