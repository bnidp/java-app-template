# java-app-template

A template repository for a Java 25 service with Spring Boot and virtual threads on the bnidp platform:
JSON logs, `/healthz`, `/readyz`, Prometheus metrics on a port of their own, one example route, a non-root image
without a shell for linux/amd64 and linux/arm64, Helm values for the platform chart and thin CI callers.

It is built and tested against LearnKube's
[Kubernetes production readiness checklist](https://learnkube.com/production-best-practices) of 40 items:
[what the template does, what the platform does and what is left to you](https://github.com/bnidp/platform/blob/main/docs/production-readiness.md).

## What is in it

| Path | What |
|---|---|
| `src/main/java/service/` | The service. `Settings`: every setting is a required environment variable. `Routes`: `/healthz`, `/readyz`, `/v1/hello`. `Observe`: limits, metrics, log line and request ID around all of them. `Problems`: the answer to every error. `Deadline`, `LimitedBody`: a request may take so long and be so large. `Main`: start and shutdown. |
| `src/main/resources/application.yaml` | What is the same everywhere. The Actuator has nothing but `/metrics`, on `METRICS_PORT` only. |
| `Containerfile` | Multi-stage: Temurin JDK, then a linked Java runtime and a cache of loaded classes on `gcr.io/distroless/base-debian13:nonroot`, both pinned by digest, user 65532. |
| `*.lockfile`, `gradle/verification-metadata.xml` | Every version and every checksum, the plugins of the build included. |
| `deploy/values.yaml`, `values-{preview,staging,prod}.yaml` | Values of `charts/app`. No image tag, host or platform label: the platform provides them. |
| `mise.toml` | Tools and the tasks `dev`, `test`, `lint`, `fmt`, `image`, `conformance`. |
| `.github/workflows/` | `ci`, `preview`, `release` call the reusable workflows of `bnidp/.github`; `release-please` makes release PRs and starts `release`. |

Every setting `<NAME>` can come from a file that `<NAME>_FILE` names. Use that for secrets.

## Development

```sh
mise install && lefthook install
mise run dev          # PORT 8080, metrics on 9090
mise run test
mise run lint         # spotless, javac, Error Prone, NullAway, osv-scanner, licences, toolchain match
mise run fmt
mise run lock         # after a change of the dependencies, of a plugin or of Gradle
mise run image        # linux/arm64 image <directory>:dev
mise run conformance  # the image, run as the platform runs it; needs docker
```

## A new app

Nothing in here has to be renamed. The platform creates the repository from this template when an app
enters its [catalog](https://github.com/bnidp/platform/blob/main/docs/onboarding.md): it sets the settings,
the label `preview` and `.github/CODEOWNERS`, which this template therefore does not have. The name of the
app is the name of the repository. The Java package is called `service` in every app; rename it if you like.

Replace this README with your own. When `/v1/hello` goes, give the task `conformance` in `mise.toml` another
request of the app.

## A database

`database: {postgres: {}}` in `deploy/values.yaml` makes one. What the code needs is a diff in
[docs/database.md](docs/database.md): `git apply docs/database.md`.

## Traces

Every request but the probes has a span, and its lines in the log have the `trace_id`. The platform says where spans go
(`OTEL_EXPORTER_OTLP_ENDPOINT`); without that, as on a laptop, there are none. `Traces.java` makes them.
When the app calls another one, hand the trace on, as
[a demo app](https://github.com/bnidp/demo-apps/blob/main/apps/orders/src/main/java/service/Traces.java) does. It also has spans for queries.
[Traces on the platform](https://github.com/bnidp/platform/blob/main/docs/contracts.md#traces).

## Resources

The request is the limit. It fits this template, not your app: measure, then set it. The heap may take half of it
(`MaxRAMPercentage` in the `Containerfile`); classes, compiled code, stacks and buffers need about 100 MiB
whatever the heap is, so give the heap more when you raise the limit. When the heap is full the JVM exits and is
restarted. There is no CPU limit, so the JVM takes all CPUs of the node for its own.

The app starts in about one second, and in 45 when it gets a tenth of a CPU, which is what it requests. The
platform waits two minutes; an app that needs longer sets `healthChecks.startup.failureThreshold`.

A request that takes too long is interrupted: code that computes without ever waiting has to ask
`Thread.isInterrupted()`.

## The image

| Runtime | Compressed, MB | Known vulnerabilities, critical / high |
|---|---|---|
| linked runtime, distroless base, with the cache (this) | 81 | 0 / 3 |
| the same without the cache: starts in 2.1 s instead of 1.4 s | 66 | 0 / 3 |
| `gcr.io/distroless/java25-debian13` | 93 | 0 / 21 |

Known vulnerabilities are those of Debian's packages, none with a fix yet; the scanner sees the JVM too.

The runtime has the modules of Java SE and a few of the JDK, listed in the `Containerfile`. A cache that does not
fit is ignored with a warning, and the start is slower. GraalVM native images start faster and need less memory, but
every library has to support them and a build takes minutes: apply `org.graalvm.buildtools.native` when an app needs
that. Not tried here.

The licences of the libraries are in their jars. Three have no text of their own: jspecify and snakeyaml have the
Apache License 2.0 (`LICENSE`), logback the EPL 2.0, whose text is in `jakarta.annotation-api`.

## Delivery

- **Pull request**: `ci.yaml` runs `app-ci` (lint, tests, a render of `deploy/`, conformance) and
  `lint-workflows`. With the label `preview` (branches of this repository only), `preview.yaml` builds and
  signs `ghcr.io/bnidp/<app>:pr-<n>-<head sha>`.
- **main**: release-please opens a release PR. Merging it creates the tag `v<version>` and starts
  `release.yaml`.
- **Tag `v*`**: `app-release` builds both platforms, scans, signs and attests the image and only
  then publishes the tag. Kargo discovers the tag and promotes it; nothing here writes to `gitops`.

Commits follow [Conventional Commits](https://www.conventionalcommits.org/).
