#!/usr/bin/env bash
# Publish just-test-boot2 / just-test-boot3 to Maven Central.
#
# Do not trust central-publishing's zip: it packs maven-metadata-local.xml and
# _remote.repositories, and Sonatype rejects with "missing .pom".
# Build+sign with Maven, assemble a clean bundle by hand, upload via API.
#
# Skip a module whose pom and jar are already on repo1, so a retry can finish
# a version that only partly reached Central. Poll PUBLISHING for 60 minutes:
# the previous 15 minute budget (90 x 10s) timed out on v1.2.5 while boot2 was
# still PUBLISHING, and that artifact reached repo1 about 21 minutes after
# upload. The publish job timeout must cover two of these waits.
#
# SNAPSHOT coordinates are refused before credentials or Central are touched.
# The gate matches Maven ArtifactUtils.isSnapshot (any SNAPSHOT case, plus timestamp snapshots).
# Negative matrix (no upload):
#   bash scripts/reject-snapshot-version-matrix.sh
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
cd "${root}"
# shellcheck source=reject-snapshot-version.sh
source "${root}/scripts/reject-snapshot-version.sh"

auth_header=""
api="https://central.sonatype.com/api/v1/publisher"
repo1="https://repo1.maven.org/maven2"
mvn_cmd=(mvn --batch-mode --no-transfer-progress)
group_path="io/github/cyaquarius"
# 360 * 10s = 60 minutes of wall-clock waiting per deployment, measured from
# the start of the status loop. Permanent HTTP errors fail immediately.
# A run of transient HTTP errors fails after a few attempts instead of sleeping out the hour.
publish_wait_attempts=360
publish_wait_interval_seconds=10
publish_transient_http_limit=5

# Prints published, failed, retry, or fatal.
central_status_disposition() {
  local http_code="$1"
  local body="$2"
  if [[ "${http_code}" == "200" ]]; then
    if printf '%s' "${body}" | grep -Eq '"deploymentState"[[:space:]]*:[[:space:]]*"PUBLISHED"'; then
      printf 'published'
      return 0
    fi
    if printf '%s' "${body}" | grep -Eq '"deploymentState"[[:space:]]*:[[:space:]]*"FAILED"'; then
      printf 'failed'
      return 0
    fi
    printf 'retry'
    return 0
  fi
  case "${http_code}" in
    401|403|404)
      printf 'fatal'
      ;;
    408|429|500|502|503|504|000|"")
      printf 'retry'
      ;;
    *)
      printf 'fatal'
      ;;
  esac
}

ensure_central_credentials() {
  if [[ -n "${auth_header}" ]]; then
    return 0
  fi
  : "${CENTRAL_USERNAME:?CENTRAL_USERNAME is required}"
  : "${CENTRAL_PASSWORD:?CENTRAL_PASSWORD is required}"
  auth_header="Authorization: Bearer $(printf '%s:%s' "${CENTRAL_USERNAME}" "${CENTRAL_PASSWORD}" | base64 | tr -d '\n')"
}

require_repo_root_pom() {
  local staged_pom="$1"
  local repo_url="https://github.com/cyAquarius/just-test"
  local repo_git="scm:git:${repo_url}.git"
  if grep -Eq '/just-test-boot2|/just-test-boot3' "${staged_pom}"; then
    echo "Staged POM url/scm points at a module directory: ${staged_pom}" >&2
    exit 1
  fi
  if ! grep -Fq "<url>${repo_url}</url>" "${staged_pom}"; then
    echo "Staged POM url is not the repository root: ${staged_pom}" >&2
    exit 1
  fi
  if ! grep -Fq "<connection>${repo_git}</connection>" "${staged_pom}"; then
    echo "Staged POM scm connection is not the repository root: ${staged_pom}" >&2
    exit 1
  fi
  if ! grep -Fq "<developerConnection>${repo_git}</developerConnection>" "${staged_pom}"; then
    echo "Staged POM scm developerConnection is not the repository root: ${staged_pom}" >&2
    exit 1
  fi
  local url_count
  url_count="$(grep -Foc "<url>${repo_url}</url>" "${staged_pom}" || true)"
  if [[ "${url_count}" -lt 2 ]]; then
    echo "Staged POM is missing the repository root project url or scm url: ${staged_pom}" >&2
    exit 1
  fi
}

write_checksums() {
  local file="$1"
  md5sum "$file" | awk '{print $1}' > "${file}.md5"
  sha1sum "$file" | awk '{print $1}' > "${file}.sha1"
  sha256sum "$file" | awk '{print $1}' > "${file}.sha256"
  sha512sum "$file" | awk '{print $1}' > "${file}.sha512"
}

require_archive_entry() {
  local archive="$1"
  local entry="$2"
  if [[ "$(unzip -Z1 "${archive}" "${entry}")" != "${entry}" ]]; then
    echo "Staged archive ${archive} is missing ${entry}" >&2
    exit 1
  fi
}

http_code() {
  local url="$1"
  local code
  # return, do not exit: this runs inside a command substitution.
  if ! code="$(curl -sS -o /dev/null -w '%{http_code}' --head --location --retry 3 --retry-delay 2 --max-time 60 "${url}")"; then
    echo "Failed to query ${url}" >&2
    return 1
  fi
  printf '%s' "${code}"
}

# Both the pom and the jar must already be on Central. A 200/404 split is not
# treated as published; anything other than 200 or 404 aborts before upload.
central_release_present() {
  local module="$1"
  local version="$2"
  local base="${module}-${version}"
  local pom_url="${repo1}/${group_path}/${module}/${version}/${base}.pom"
  local jar_url="${repo1}/${group_path}/${module}/${version}/${base}.jar"
  local pom_code jar_code
  if ! pom_code="$(http_code "${pom_url}")"; then
    exit 1
  fi
  if ! jar_code="$(http_code "${jar_url}")"; then
    exit 1
  fi
  echo "repo1 ${module} ${version}: pom=${pom_code} jar=${jar_code}"
  if [[ "${pom_code}" != "200" && "${pom_code}" != "404" ]]; then
    echo "Unexpected HTTP ${pom_code} for ${pom_url}" >&2
    exit 1
  fi
  if [[ "${jar_code}" != "200" && "${jar_code}" != "404" ]]; then
    echo "Unexpected HTTP ${jar_code} for ${jar_url}" >&2
    exit 1
  fi
  [[ "${pom_code}" == "200" && "${jar_code}" == "200" ]]
}

upload_and_wait() {
  local zip="$1"
  local name="$2"
  local response deployment_id state

  response="$(curl -sS --fail --connect-timeout 15 --max-time 300 -X POST \
    -H @- \
    -F "bundle=@${zip};type=application/octet-stream" \
    "${api}/upload?name=${name}&publishingType=AUTOMATIC" <<< "${auth_header}")"
  echo "Central upload response: ${response}"

  deployment_id="$(printf '%s' "${response}" | tr -d '\r' | tr -d '"' | tr -d '\n')"
  if [[ ! "${deployment_id}" =~ ^[0-9a-fA-F-]{36}$ ]]; then
    deployment_id="$(printf '%s' "${response}" | sed -n 's/.*"deploymentId"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p')"
  fi
  if [[ -z "${deployment_id}" || ! "${deployment_id}" =~ ^[0-9a-fA-F-]{36}$ ]]; then
    echo "Failed to parse deployment id from: ${response}" >&2
    exit 1
  fi
  echo "Deployment id: ${deployment_id}"
  local wait_limit=$((publish_wait_attempts * publish_wait_interval_seconds))
  local wait_started="${SECONDS}"
  local transient=0
  local attempt=0
  echo "Waiting up to ${wait_limit}s for PUBLISHED"

  while (( SECONDS - wait_started < wait_limit )); do
    attempt=$((attempt + 1))
    local status_body
    status_body="$(mktemp)"
    # Retry transport blips. HTTP status is classified below; repo1 remains the
    # skip signal because it lags PUBLISHED.
    local http_code
    http_code="$(curl -sS -o "${status_body}" -w '%{http_code}' \
      --retry 3 \
      --retry-delay 2 \
      --retry-connrefused \
      --connect-timeout 15 \
      --max-time 60 \
      -X POST \
      -H @- \
      "${api}/status?id=${deployment_id}" <<< "${auth_header}" || printf '000')"
    state="$(cat "${status_body}" 2>/dev/null || true)"
    rm -f "${status_body}"
    local disposition
    disposition="$(central_status_disposition "${http_code}" "${state}")"
    echo "status[${attempt}] HTTP ${http_code}: ${state}"
    case "${disposition}" in
      published)
        echo "Published ${name}"
        return 0
        ;;
      failed)
        echo "Central deployment failed: ${state}" >&2
        exit 1
        ;;
      fatal)
        echo "Central status rejected HTTP ${http_code}: ${state}" >&2
        exit 1
        ;;
      retry)
        if [[ "${http_code}" != "200" ]]; then
          transient=$((transient + 1))
          if (( transient >= publish_transient_http_limit )); then
            echo "Central status failed after ${transient} consecutive transient HTTP errors (last ${http_code})" >&2
            exit 1
          fi
        else
          transient=0
        fi
        ;;
      *)
        echo "Unexpected Central status disposition '${disposition}' for HTTP ${http_code}" >&2
        exit 1
        ;;
    esac
    local remaining=$((wait_limit - (SECONDS - wait_started)))
    if (( remaining <= 0 )); then
      break
    fi
    if (( remaining < publish_wait_interval_seconds )); then
      sleep "${remaining}"
    else
      sleep "${publish_wait_interval_seconds}"
    fi
  done
  local elapsed=$((SECONDS - wait_started))
  echo "Timed out after ${elapsed}s (limit ${wait_limit}s) waiting for PUBLISHED: ${state}" >&2
  exit 1
}

if [[ "${BASH_SOURCE[0]}" != "$0" ]]; then
  return 0
fi

smoke_repo="$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/just-test-central.XXXXXX")"
trap 'rm -rf "${smoke_repo}"' EXIT
bundles=()
deployment_names=()

for module in just-test-boot2 just-test-boot3; do
  version="$(mvn --quiet -pl "${module}" help:evaluate -Dexpression=project.version -DforceStdout)"
  if [[ ! "${version}" =~ ^[0-9A-Za-z][0-9A-Za-z._+-]*$ ]]; then
    echo "Failed to resolve version for ${module}: ${version}" >&2
    exit 1
  fi
  reject_snapshot_version "${version}" "${module}"
  ensure_central_credentials
  if central_release_present "${module}" "${version}"; then
    echo "::notice::Skip ${module} ${version}: pom and jar already on Maven Central"
    continue
  fi

  echo "::notice::Central publish ${module}"

  "${mvn_cmd[@]}" \
    -Pdual-jdk-release,central-publish \
    -pl "${module}" \
    -DskipTests \
    -Djust-test.central.split.executor=true \
    -Dgpg.passphraseEnvName=MAVEN_GPG_PASSPHRASE \
    clean verify

  base="${module}-${version}"
  target="${module}/target"
  pom_src="${module}/.flattened-pom.xml"

  for required in \
      "${pom_src}" \
      "${target}/${base}.jar" \
      "${target}/${base}-sources.jar" \
      "${target}/${base}-javadoc.jar" \
      "${target}/${base}.jar.asc" \
      "${target}/${base}.pom.asc" \
      "${target}/${base}-sources.jar.asc" \
      "${target}/${base}-javadoc.jar.asc"
  do
    if [[ ! -f "${required}" ]]; then
      echo "Missing required artifact: ${required}" >&2
      ls -la "${target}" >&2 || true
      exit 1
    fi
  done

  stage_root="${target}/central-staging-clean"
  stage_dir="${stage_root}/${group_path}/${module}/${version}"
  rm -rf "${stage_root}"
  mkdir -p "${stage_dir}"

  cp "${pom_src}" "${stage_dir}/${base}.pom"
  cp "${target}/${base}.jar" "${stage_dir}/"
  cp "${target}/${base}-sources.jar" "${stage_dir}/"
  cp "${target}/${base}-javadoc.jar" "${stage_dir}/"
  cp "${target}/${base}.jar.asc" "${stage_dir}/"
  cp "${target}/${base}.pom.asc" "${stage_dir}/"
  cp "${target}/${base}-sources.jar.asc" "${stage_dir}/"
  cp "${target}/${base}-javadoc.jar.asc" "${stage_dir}/"

  staged_pom="${root}/${stage_dir}/${base}.pom"
  staged_jar="${root}/${stage_dir}/${base}.jar"
  if grep -Eq '<parent[[:space:]>]|just-test-core' "${staged_pom}"; then
    echo "Staged POM retains a parent or core dependency: ${staged_pom}" >&2
    exit 1
  fi
  require_repo_root_pom "${staged_pom}"
  require_archive_entry "${staged_jar}" com/just/test/context/CaseContext.class
  require_archive_entry "${stage_dir}/${base}-sources.jar" com/just/test/context/CaseContext.java
  require_archive_entry "${stage_dir}/${base}-javadoc.jar" com/just/test/context/CaseContext.html
  "${mvn_cmd[@]}" -f "${staged_pom}" -Dmaven.repo.local="${smoke_repo}" \
    org.apache.maven.plugins:maven-install-plugin:3.1.4:install-file \
    -Dfile="${staged_jar}" -DpomFile="${staged_pom}"
  case "${module}" in
    just-test-boot2) smoke_jdk="${JAVA_HOME_8_X64:?JDK 8 is required}";;
    just-test-boot3) smoke_jdk="${JAVA_HOME_17_X64:?JDK 17 is required}";;
  esac
  JAVA_HOME="${smoke_jdk}" PATH="${smoke_jdk}/bin:${PATH}" \
    "${mvn_cmd[@]}" -f "smoke-tests/${module#just-test-}/pom.xml" \
    -Dmaven.repo.local="${smoke_repo}" -Djust-test.version="${version}" clean test
  if [[ "${module}" == "just-test-boot3" ]]; then
    JAVA_HOME="${smoke_jdk}" PATH="${smoke_jdk}/bin:${PATH}" \
      "${mvn_cmd[@]}" -f "smoke-tests/boot4/pom.xml" \
      -Dmaven.repo.local="${smoke_repo}" -Djust-test.version="${version}" clean test
  fi

  for f in \
      "${stage_dir}/${base}.pom" \
      "${stage_dir}/${base}.jar" \
      "${stage_dir}/${base}-sources.jar" \
      "${stage_dir}/${base}-javadoc.jar"
  do
    write_checksums "$f"
  done

  out_dir="${target}/central-publishing"
  mkdir -p "${out_dir}"
  zip_path="${out_dir}/central-bundle.zip"
  rm -f "${zip_path}"
  ( cd "${stage_root}" && zip -r -X "${root}/${zip_path}" . )

  echo "Clean bundle:"
  unzip -l "${zip_path}"
  if unzip -l "${zip_path}" | grep -Eq 'maven-metadata|_remote\.repositories'; then
    echo "Bundle contains local-repo metadata" >&2
    exit 1
  fi
  if ! unzip -l "${zip_path}" | grep -Eq "${base}\\.pom$"; then
    echo "Bundle missing pom" >&2
    exit 1
  fi

  bundles+=("${zip_path}")
  deployment_names+=("${module}-${version}")
done

for index in "${!bundles[@]}"; do
  upload_and_wait "${bundles[index]}" "${deployment_names[index]}"
done
