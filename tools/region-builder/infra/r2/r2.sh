#!/bin/sh
# The Cloudflare R2 side of the region builder (tools/region-builder/infra/r2/README.md): the private bucket the monthly build publishes packs to, and checks of the two tokens that reach it. Run from the repository on the owner's machine. Every command is safe to run again; it skips what is already in place.
#
#   sh tools/region-builder/infra/r2/r2.sh [--bucket NAME] [--location-hint HINT] <command>
#
#   check     the admin API token verifies, the account is reachable and the token can read R2
#   bucket    create the bucket if missing (location hint, default apac), turn its public r2.dev URL off, abort incomplete multipart uploads after 1 day; print the S3 endpoint
#   status    the bucket's location, public access (r2.dev and custom domains), lifecycle rules, and the account's object count and size
#   keys      the builder's S3 keys write, read, list and delete a probe object, run in the builder image (build.sh --no-build check-r2)
#
#   Env: CLOUDFLARE_ACCOUNT_ID and CLOUDFLARE_API_TOKEN (check, bucket, status); R2_ACCOUNT_ID, R2_ACCESS_KEY_ID and R2_SECRET_ACCESS_KEY (keys); R2_BUCKET (default ridehud-packs)
#   Location hints: apac, eeur, enam, weur, wnam, oc
set -eu

bucket="${R2_BUCKET:-ridehud-packs}"
# riders are in India; a hint is honoured only when the bucket is first created
location_hint=apac
lifecycle_id=ridehud-abort-multipart-1d
api_root=https://api.cloudflare.com/client/v4
here="$(cd "$(dirname "$0")" && pwd)"
build_sh="$here/../../build.sh"
nl='
'

usage() {
    sed -n '/^#   /s/^#   //p' "$0" >&2
    exit 2
}
fail() {
    echo "r2: $*" >&2
    exit 1
}
say() { printf '\n== %s\n' "$*"; }

cmd=""
while [ "$#" -gt 0 ]; do
    case "$1" in
        --bucket | --location-hint)
            [ "$#" -ge 2 ] || {
                echo "r2: $1 needs a value" >&2
                exit 2
            }
            if [ "$1" = --bucket ]; then bucket="$2"; else location_hint="$2"; fi
            shift 2
            ;;
        -*) usage ;;
        *)
            [ -z "$cmd" ] || usage
            cmd="$1"
            shift
            ;;
    esac
done
[ -n "$cmd" ] || usage

# R2's naming rule; the name also goes into API paths, so nothing else may pass
case "$bucket" in
    "" | ? | ?? | -* | *- | *[!a-z0-9-]*) fail "bucket name '$bucket': 3 to 63 lowercase letters, digits and dashes, starting and ending with a letter or digit" ;;
esac
[ "${#bucket}" -le 63 ] || fail "bucket name '$bucket' is longer than 63 characters"
case "$location_hint" in
    apac | eeur | enam | weur | wnam | oc) ;;
    *) fail "location hint '$location_hint': one of apac, eeur, enam, weur, wnam, oc" ;;
esac

need_api() {
    command -v curl >/dev/null 2>&1 || fail "curl is not installed"
    command -v python3 >/dev/null 2>&1 || fail "python3 is not installed"
    [ -n "${CLOUDFLARE_ACCOUNT_ID:-}" ] || fail "set CLOUDFLARE_ACCOUNT_ID (README: Tokens)"
    [ -n "${CLOUDFLARE_API_TOKEN:-}" ] || fail "set CLOUDFLARE_API_TOKEN to the admin API token (README: Tokens)"
    case "$CLOUDFLARE_ACCOUNT_ID" in
        *[!0-9a-f]*) fail "CLOUDFLARE_ACCOUNT_ID is not a 32-character lowercase hex account ID" ;;
    esac
    [ "${#CLOUDFLARE_ACCOUNT_ID}" -eq 32 ] || fail "CLOUDFLARE_ACCOUNT_ID is not a 32-character lowercase hex account ID"
    # the token becomes a quoted curl config line, where a quote, backslash or newline could smuggle in options
    case "$CLOUDFLARE_API_TOKEN" in
        *'"'* | *\\* | *"$nl"*) fail "CLOUDFLARE_API_TOKEN holds a quote, backslash or newline; paste it again" ;;
    esac
}

# api METHOD PATH [JSON]: the response body. printf is a shell builtin and curl reads the header from stdin (--config -), so the token is in no argv.
api() {
    if [ "$#" -ge 3 ]; then
        printf 'header = "Authorization: Bearer %s"\n' "$CLOUDFLARE_API_TOKEN" |
            curl -sS --max-time 60 -X "$1" -H 'Content-Type: application/json' --data-raw "$3" --config - "$api_root$2" || true
    else
        printf 'header = "Authorization: Bearer %s"\n' "$CLOUDFLARE_API_TOKEN" |
            curl -sS --max-time 60 -X "$1" --config - "$api_root$2" || true
    fi
}

# js OP [ARG] < response: reads Cloudflare's {"success", "errors", "result"} envelope
js() {
    python3 -c '
import json, sys

try:
    d = json.loads(sys.stdin.read())
except ValueError:
    d = None
if not isinstance(d, dict):
    d = {}
op = sys.argv[1]
result = d.get("result") if isinstance(d.get("result"), (dict, list)) else {}
errors = [e for e in d.get("errors") or [] if isinstance(e, dict)]


def size(n):
    n = float(n or 0)
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if n < 1000 or unit == "TB":
            return ("%d %s" if unit == "B" else "%.1f %s") % (n, unit)
        n /= 1000


def multipart_days(rule):
    cond = (rule.get("abortMultipartUploadsTransition") or {}).get("condition") or {}
    if cond.get("type") == "Age" and isinstance(cond.get("maxAge"), int):
        return cond["maxAge"] / 86400.0
    return None


if op == "ok":
    sys.exit(0 if d.get("success") is True else 1)
elif op == "code":
    sys.exit(0 if any(str(e.get("code")) == sys.argv[2] for e in errors) else 1)
elif op == "errors":
    if not d:
        print("no JSON from the Cloudflare API (network, proxy or a wrong URL)")
    else:
        print("; ".join("%s %s" % (e.get("code"), e.get("message")) for e in errors) or "success is not true, and no error given")
elif op == "get":
    value = d
    for part in sys.argv[2].split("."):
        value = value.get(part) if isinstance(value, dict) else None
    if isinstance(value, bool):
        print("true" if value else "false")
    elif isinstance(value, (dict, list)):
        print(json.dumps(value))
    elif value is not None:
        print(value)
elif op == "custom-domains":
    for dom in result.get("domains") or []:
        status = dom.get("status") or {}
        print("%s %s (ownership %s, ssl %s)" % (dom.get("domain"), "enabled" if dom.get("enabled") else "disabled", status.get("ownership", "?"), status.get("ssl", "?")))
elif op == "lifecycle-body":
    # PUT replaces every rule, so keep the others (the default 7-day multipart rule included) and add ours
    rules = [r for r in result.get("rules") or [] if isinstance(r, dict)]
    for r in rules:
        days = multipart_days(r)
        if r.get("enabled") and (r.get("conditions") or {}).get("prefix", "") == "" and days is not None and days <= 1:
            sys.exit(0)
    ours = {"id": sys.argv[2], "enabled": True, "conditions": {"prefix": ""}, "abortMultipartUploadsTransition": {"condition": {"type": "Age", "maxAge": 86400}}}
    print(json.dumps({"rules": [r for r in rules if r.get("id") != sys.argv[2]] + [ours]}, separators=(",", ":")))
elif op == "lifecycle-show":
    rules = result.get("rules") or []
    if not rules:
        print("no rules")
    for r in rules:
        parts = []
        days = multipart_days(r)
        if days is not None:
            parts.append("abort incomplete multipart uploads after %g day%s" % (days, "" if days == 1 else "s"))
        if r.get("deleteObjectsTransition"):
            parts.append("delete objects " + json.dumps(r["deleteObjectsTransition"].get("condition")))
        for t in r.get("storageClassTransitions") or []:
            parts.append("to %s %s" % (t.get("storageClass"), json.dumps(t.get("condition"))))
        prefix = (r.get("conditions") or {}).get("prefix", "")
        print("%s: %s, prefix %r: %s" % (r.get("id"), "enabled" if r.get("enabled") else "disabled", prefix, "; ".join(parts) or "no transitions"))
elif op == "metrics":
    for cls in ("standard", "infrequentAccess"):
        for state in ("published", "uploaded"):
            m = (result.get(cls) or {}).get(state) or {}
            if m:
                print("%s %s: %d objects, %s data, %s metadata" % (cls, state, int(m.get("objects") or 0), size(m.get("payloadSize")), size(m.get("metadataSize"))))
else:
    sys.exit("js: unknown op " + op)
' "$@"
}

# call METHOD PATH [JSON]: the response body, or exit with Cloudflare's error messages
# never pipe it straight into js: a pipeline's status is its last command's, which would hide the failure
call() {
    _resp="$(api "$@")"
    printf '%s' "$_resp" | js ok || fail "$1 ${2#"$acct"}: $(printf '%s' "$_resp" | js errors)"
    printf '%s' "$_resp"
}

acct="/accounts/${CLOUDFLARE_ACCOUNT_ID:-}"
path="$acct/r2/buckets/$bucket"

case "$cmd" in
    check)
        need_api
        say "API token"
        # an account token (cfat_) verifies only at the account endpoint and a user token (cfut_) only at /user
        kind=account
        resp="$(api GET "$acct/tokens/verify")"
        if ! printf '%s' "$resp" | js ok; then
            kind=user
            resp="$(api GET /user/tokens/verify)"
            printf '%s' "$resp" | js ok || fail "the token verifies neither as an account token nor as a user token: $(printf '%s' "$resp" | js errors)"
        fi
        token_status="$(printf '%s' "$resp" | js get result.status)"
        [ "$token_status" = active ] || fail "the $kind token is ${token_status:-of unknown status}, not active"
        expires="$(printf '%s' "$resp" | js get result.expires_on)"
        echo "$kind API token, active${expires:+, expires $expires}"

        say "account $CLOUDFLARE_ACCOUNT_ID"
        resp="$(api GET "$acct/r2/buckets?per_page=1")"
        if ! printf '%s' "$resp" | js ok; then
            if printf '%s' "$resp" | js code 10042; then
                fail "R2 is not enabled on this account: subscribe in the dashboard (R2 object storage, Overview), then run check again"
            fi
            fail "the token cannot list R2 buckets in this account: $(printf '%s' "$resp" | js errors)"
        fi
        echo "reachable; the token can read R2 (bucket needs Workers R2 Storage Edit as well)"

        say "bucket $bucket"
        resp="$(api GET "$path")"
        if printf '%s' "$resp" | js ok; then
            echo "exists, location $(printf '%s' "$resp" | js get result.location)"
        elif printf '%s' "$resp" | js code 10006; then
            echo "missing; next: sh tools/region-builder/infra/r2/r2.sh bucket"
        else
            fail "GET bucket $bucket: $(printf '%s' "$resp" | js errors)"
        fi
        ;;

    bucket)
        need_api
        say "bucket $bucket"
        resp="$(api GET "$path")"
        if printf '%s' "$resp" | js ok; then
            location="$(printf '%s' "$resp" | js get result.location | tr '[:upper:]' '[:lower:]')"
            echo "$bucket exists, location ${location:-unknown}"
            if [ -n "$location" ] && [ "$location" != "$location_hint" ]; then
                echo "r2: note: $bucket stays in $location; a location hint counts only when a bucket is created" >&2
            fi
        elif printf '%s' "$resp" | js code 10006; then
            resp="$(call POST "$acct/r2/buckets" "{\"name\":\"$bucket\",\"locationHint\":\"$location_hint\"}")"
            echo "created $bucket, location $(printf '%s' "$resp" | js get result.location)"
        else
            fail "GET bucket $bucket: $(printf '%s' "$resp" | js errors)"
        fi

        say "public r2.dev URL"
        # packs stay private: the app will get presigned URLs from a Worker, never a public bucket URL
        resp="$(call GET "$path/domains/managed")"
        if [ "$(printf '%s' "$resp" | js get result.enabled)" = true ]; then
            domain="$(printf '%s' "$resp" | js get result.domain)"
            call PUT "$path/domains/managed" '{"enabled":false}' >/dev/null
            echo "turned off https://$domain"
        else
            echo "already off"
        fi
        resp="$(call GET "$path/domains/custom")"
        domains="$(printf '%s' "$resp" | js custom-domains)"
        if [ -n "$domains" ]; then
            echo "r2: warning: custom domains are connected and left as they are; remove them in the dashboard unless they are meant:" >&2
            echo "$domains" >&2
        fi

        say "lifecycle: abort incomplete multipart uploads after 1 day"
        # the publisher uploads in 64 MB parts; a failed run's parts would otherwise sit in the bucket for Cloudflare's default 7 days
        resp="$(call GET "$path/lifecycle")"
        body="$(printf '%s' "$resp" | js lifecycle-body "$lifecycle_id")"
        if [ -n "$body" ]; then
            call PUT "$path/lifecycle" "$body" >/dev/null
            echo "rule $lifecycle_id set; other rules kept"
        else
            echo "a rule already aborts them within a day"
        fi

        say "S3 endpoint"
        echo "https://$CLOUDFLARE_ACCOUNT_ID.r2.cloudflarestorage.com"
        echo "next: create the builder's S3 token scoped to $bucket (README), then sh tools/region-builder/infra/r2/r2.sh keys"
        ;;

    status)
        need_api
        say "bucket $bucket"
        resp="$(api GET "$path")"
        if printf '%s' "$resp" | js code 10006; then
            fail "no bucket $bucket: run sh tools/region-builder/infra/r2/r2.sh bucket"
        fi
        printf '%s' "$resp" | js ok || fail "GET bucket $bucket: $(printf '%s' "$resp" | js errors)"
        for field in location jurisdiction storage_class creation_date; do
            echo "$field: $(printf '%s' "$resp" | js get "result.$field")"
        done

        say "public access"
        resp="$(call GET "$path/domains/managed")"
        if [ "$(printf '%s' "$resp" | js get result.enabled)" = true ]; then
            echo "r2.dev: ON at https://$(printf '%s' "$resp" | js get result.domain) (run r2.sh bucket to turn it off)"
        else
            echo "r2.dev: off"
        fi
        resp="$(call GET "$path/domains/custom")"
        domains="$(printf '%s' "$resp" | js custom-domains)"
        echo "custom domains: ${domains:-none}"

        say "lifecycle rules"
        resp="$(call GET "$path/lifecycle")"
        printf '%s' "$resp" | js lifecycle-show

        say "objects, all buckets of the account"
        # the REST API has account-level metrics only, and Cloudflare says they may lag; the dashboard has per-bucket numbers
        resp="$(api GET "$acct/r2/metrics")"
        if printf '%s' "$resp" | js ok; then
            printf '%s' "$resp" | js metrics
        else
            echo "not available: $(printf '%s' "$resp" | js errors)"
        fi
        ;;

    keys)
        R2_ACCOUNT_ID="${R2_ACCOUNT_ID:-${CLOUDFLARE_ACCOUNT_ID:-}}"
        [ -n "$R2_ACCOUNT_ID" ] || fail "set R2_ACCOUNT_ID (or CLOUDFLARE_ACCOUNT_ID)"
        [ -n "${R2_ACCESS_KEY_ID:-}" ] || fail "set R2_ACCESS_KEY_ID to the builder's S3 Access Key ID (README: Tokens)"
        [ -n "${R2_SECRET_ACCESS_KEY:-}" ] || fail "set R2_SECRET_ACCESS_KEY to the builder's S3 Secret Access Key (README: Tokens)"
        [ -f "$build_sh" ] || fail "no $build_sh"
        R2_BUCKET="$bucket"
        export R2_ACCOUNT_ID R2_ACCESS_KEY_ID R2_SECRET_ACCESS_KEY R2_BUCKET
        say "probe object in $bucket with the builder's S3 keys, in the builder image"
        # build.sh passes R2_* to docker by name (-e NAME), so the keys reach the container through the environment only
        exec bash "$build_sh" --no-build check-r2
        ;;

    *) usage ;;
esac
